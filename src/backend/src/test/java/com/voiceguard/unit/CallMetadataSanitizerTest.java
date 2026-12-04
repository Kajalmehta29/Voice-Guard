package com.voiceguard.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.ApiException;
import com.voiceguard.ingestion.CallMetadataSanitizer;
import com.voiceguard.policy.redaction.RegexPiiRedactor;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CallMetadataSanitizerTest {

    private final CallMetadataSanitizer sanitizer =
            new CallMetadataSanitizer(new RegexPiiRedactor(), new ObjectMapper());

    @Test
    void redactsPiiInsidePermittedMetadataFieldsAndFiltersForAuditor() {
        Map<String, Object> raw = Map.of(
                "region", "IN-WEST +91 9876543210",
                "campaign", "EMI user.demo@example.com PAN ABCDE1234F",
                "callDisposition", "Account number 123456789012 callback",
                "tags", List.of("vip", "otp 982311")
        );

        var validated = sanitizer.validateAndSanitize(raw);
        Map<String, Object> stored = validated.redactedForStorage();

        assertThat(stored.get("region")).isEqualTo("IN-WEST [REDACTED_PHONE]");
        assertThat(stored.get("campaign")).isEqualTo("EMI [REDACTED_EMAIL] PAN [REDACTED_PAN]");
        assertThat(stored.get("callDisposition")).isEqualTo("Account number [REDACTED_ACCOUNT] callback");
        assertThat(stored.get("tags")).isEqualTo(List.of("vip", "otp [REDACTED_OTP]"));

        // AUDITOR sees only AUDITOR_SAFE_KEYS (redacted)
        Map<String, Object> auditorView = sanitizer.filterForViewer(stored, false);
        assertThat(auditorView).containsOnlyKeys("region");
        assertThat(auditorView.get("region")).isEqualTo("IN-WEST [REDACTED_PHONE]");

        // REVIEWER/ADMIN sees permitted operational fields (still redacted)
        Map<String, Object> reviewerView = sanitizer.filterForViewer(stored, true);
        assertThat(reviewerView).containsKeys("region", "campaign", "callDisposition", "tags");
    }

    @Test
    void rejectsDisallowedSensitiveKeysWithoutEchoingValue() {
        String secretPhone = "+91 9988776655";
        assertThatThrownBy(() -> sanitizer.validateAndSanitize(Map.of("customerPhone", secretPhone)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                    assertThat(apiEx.getErrorCode()).isEqualTo("INVALID_METADATA_FIELD");
                    assertThat(apiEx.getMessage()).doesNotContain(secretPhone);
                });
    }

    @Test
    void rejectsNestedMetadataObjectsAndOverlongValues() {
        assertThatThrownBy(() -> sanitizer.validateAndSanitize(Map.of("region", Map.of("nested", "bad"))))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getErrorCode()).isEqualTo("INVALID_METADATA_DEPTH"));

        assertThatThrownBy(() -> sanitizer.validateAndSanitize(Map.of("campaign", "x".repeat(129))))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getErrorCode()).isEqualTo("METADATA_VALUE_TOO_LONG"));
    }

    @Test
    void rejectsTooManyTagsOrNonStringTags() {
        List<String> elevenTags = List.of("t1", "t2", "t3", "t4", "t5", "t6", "t7", "t8", "t9", "t10", "t11");
        assertThatThrownBy(() -> sanitizer.validateAndSanitize(Map.of("tags", elevenTags)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getErrorCode()).isEqualTo("METADATA_TOO_MANY_TAGS"));

        assertThatThrownBy(() -> sanitizer.validateAndSanitize(Map.of("tags", List.of(Map.of("k", "v")))))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getErrorCode()).isEqualTo("INVALID_METADATA_DEPTH"));
    }
}

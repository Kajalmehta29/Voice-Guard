package com.voiceguard.unit;

import com.voiceguard.policy.redaction.RegexPiiRedactor;
import com.voiceguard.worker.SafeFailureReasonSanitizer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SafeFailureReasonSanitizerTest {

    private final SafeFailureReasonSanitizer sanitizer = new SafeFailureReasonSanitizer(new RegexPiiRedactor());

    @Test
    void mapsKnownAndUnknownErrorCodesToSafeDescriptionsWithoutFreeformText() {
        assertThat(sanitizer.toSafeDescription("PROVIDER_TIMEOUT", "TRANSIENT_FAILURE_EXHAUSTED"))
                .isEqualTo("External evaluation provider timed out before completing");

        String custom = sanitizer.toSafeDescription("custom-err 9876543210!", "TRANSIENT_FAILURE_EXHAUSTED");
        assertThat(custom)
                .startsWith("Transient processing failure exhausted maximum retry attempts")
                .doesNotContain("!");

        assertThat(sanitizer.sanitizeErrorCode("bad code / with spaces", "FALLBACK"))
                .isEqualTo("BAD_CODE_WITH_SPACES");
    }

    @Test
    void redactsAnyPiiDefensivelyOnDisplay() {
        String redacted = sanitizer.redactForDisplay("Error for +91 9876543210 account number 123456789012 OTP 654321");
        assertThat(redacted)
                .doesNotContain("9876543210", "123456789012", "654321")
                .contains("[REDACTED_PHONE]", "[REDACTED_ACCOUNT]", "[REDACTED_OTP]");
    }
}

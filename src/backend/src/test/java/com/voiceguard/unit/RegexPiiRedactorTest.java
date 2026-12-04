package com.voiceguard.unit;

import com.voiceguard.policy.redaction.RegexPiiRedactor;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RegexPiiRedactorTest {

    private final RegexPiiRedactor redactor = new RegexPiiRedactor();

    @Test
    void redactsBfsiPiiWhilePreservingPolicyTriggerKeywords() {
        String raw = "Please verify PAN ABCDE1234F, Aadhaar 2345 6789 0123, email user.demo@example.com, "
                + "phone +91 9876543210, IFSC HDFC0001234, account number 123456789012, "
                + "share your OTP 482910 and CVV 739 and MPIN 5512.";

        String redacted = redactor.redact(raw);

        assertThat(redacted)
                .doesNotContain("ABCDE1234F", "2345 6789 0123", "user.demo@example.com",
                        "9876543210", "HDFC0001234", "123456789012", "482910", "739", "5512")
                .contains("[REDACTED_PAN]", "[REDACTED_AADHAAR]", "[REDACTED_EMAIL]",
                        "[REDACTED_PHONE]", "[REDACTED_IFSC]", "[REDACTED_ACCOUNT]",
                        "OTP [REDACTED_OTP]", "CVV [REDACTED_CVV]", "MPIN [REDACTED_PIN]");
    }

    @Test
    void redactsLuhnValidCardNumbersWithoutTouchingBenignLoanFigures() {
        String raw = "Your card 4532 0151 1283 0366 is linked to your Rs 5,00,000 loan at 11.75% APR for 36 months.";

        String redacted = redactor.redact(raw);

        assertThat(redacted)
                .doesNotContain("4532 0151 1283 0366")
                .contains("[REDACTED_CARD]", "Rs 5,00,000", "11.75% APR", "36 months");
    }
}

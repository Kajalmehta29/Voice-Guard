package com.voiceguard.policy.redaction;

import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic regex + Luhn-based PII redactor tailored for BFSI voice transcripts.
 *
 * <p>Documented limitations of regex-based PII detection:
 * <ul>
 *   <li>Cannot reliably detect spoken-out digits (e.g., "nine eight seven six") or ASR-split tokens.</li>
 *   <li>Cannot reliably detect unstructured personal names, home addresses, or regional identifiers.</li>
 *   <li>May over-redact long non-PII numeric identifiers that match account/phone shapes.</li>
 * </ul>
 * Development and evaluation datasets use strictly synthetic data; production deployments should
 * augment this stage with a dedicated NER/DLP service.
 */
@Component
public class RegexPiiRedactor implements PiiRedactor {

    private static final Pattern EMAIL = Pattern.compile(
            "\\b[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}\\b"
    );
    private static final Pattern PAN = Pattern.compile("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b");
    private static final Pattern IFSC = Pattern.compile("\\b[A-Z]{4}0[A-Z0-9]{6}\\b");
    private static final Pattern CARD_CANDIDATE = Pattern.compile("\\b(?:\\d[\\s\\-]?){13,19}\\b");
    private static final Pattern AADHAAR = Pattern.compile(
            "\\b[2-9][0-9]{3}[\\s\\-]?[0-9]{4}[\\s\\-]?[0-9]{4}\\b"
    );
    private static final Pattern ACCOUNT_NUMBER = Pattern.compile(
            "(?i)\\b(account\\s*(?:no\\.?|number)?|a/c\\s*(?:no\\.?)?)(\\s*(?:is|:|#)?\\s*)(\\d{9,18})\\b"
    );
    private static final Pattern OTP_VALUE = Pattern.compile(
            "(?i)\\b(otp|one[\\s\\-]?time[\\s\\-]?password)(\\s*(?:is|:|code|number)?\\s*)(\\d{4,8})\\b"
    );
    private static final Pattern CVV_VALUE = Pattern.compile(
            "(?i)\\b(cvv|cvc)(\\s*(?:is|:|number|code)?\\s*)(\\d{3,4})\\b"
    );
    private static final Pattern PIN_VALUE = Pattern.compile(
            "(?i)\\b(m?pin|passcode)(\\s*(?:is|:|number)?\\s*)(\\d{4,6})\\b"
    );
    private static final Pattern INDIAN_PHONE = Pattern.compile(
            "(?<!\\d)(?:\\+91[\\s\\-]?)?[6-9]\\d{9}\\b"
    );
    private static final Pattern FORMATTED_PHONE = Pattern.compile(
            "\\b(?:\\+\\d{1,3}[\\s\\-]?)?\\d{3}[\\-.\\s]\\d{3}[\\-.\\s]\\d{4}\\b"
    );

    @Override
    public String redact(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return rawText;
        }
        String result = EMAIL.matcher(rawText).replaceAll("[REDACTED_EMAIL]");
        result = PAN.matcher(result).replaceAll("[REDACTED_PAN]");
        result = IFSC.matcher(result).replaceAll("[REDACTED_IFSC]");
        result = redactLuhnCards(result);
        result = ACCOUNT_NUMBER.matcher(result).replaceAll("$1$2[REDACTED_ACCOUNT]");
        result = AADHAAR.matcher(result).replaceAll("[REDACTED_AADHAAR]");
        result = OTP_VALUE.matcher(result).replaceAll("$1$2[REDACTED_OTP]");
        result = CVV_VALUE.matcher(result).replaceAll("$1$2[REDACTED_CVV]");
        result = PIN_VALUE.matcher(result).replaceAll("$1$2[REDACTED_PIN]");
        result = INDIAN_PHONE.matcher(result).replaceAll("[REDACTED_PHONE]");
        result = FORMATTED_PHONE.matcher(result).replaceAll("[REDACTED_PHONE]");
        return result;
    }

    private String redactLuhnCards(String input) {
        Matcher matcher = CARD_CANDIDATE.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String matched = matcher.group();
            String digitsOnly = matched.replaceAll("[^0-9]", "");
            if (digitsOnly.length() >= 13 && digitsOnly.length() <= 19 && passesLuhn(digitsOnly)) {
                matcher.appendReplacement(sb, "[REDACTED_CARD]");
            } else {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(matched));
            }
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private boolean passesLuhn(String digits) {
        int sum = 0;
        boolean doubleDigit = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (doubleDigit) {
                n *= 2;
                if (n > 9) {
                    n -= 9;
                }
            }
            sum += n;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }
}

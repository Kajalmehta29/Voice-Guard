package com.voiceguard.common;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

import java.util.regex.Pattern;

/**
 * Defense-in-depth Logback converter that scrubs accidental credentials or BFSI PII patterns
 * from formatted log messages before they hit stdout/appenders.
 */
public class RedactingMessageConverter extends MessageConverter {

    private static final Pattern BEARER_TOKEN = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._\\-]{16,}");
    private static final Pattern API_KEY = Pattern.compile("(?i)(vg_[A-Za-z0-9_\\-]{8,}|X-API-Key\\s*[:=]\\s*\\S+)");
    private static final Pattern EMAIL = Pattern.compile("\\b[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern PAN = Pattern.compile("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b");
    private static final Pattern AADHAAR = Pattern.compile("\\b[2-9][0-9]{3}[\\s-]?[0-9]{4}[\\s-]?[0-9]{4}\\b");
    private static final Pattern CARD = Pattern.compile("\\b(?:\\d[ -]*?){13,19}\\b");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(?:\\+91[\\s\\-]?)?[6-9]\\d{9}\\b");
    private static final Pattern ACCOUNT = Pattern.compile("(?i)\\b(account\\s*(?:no\\.?|number)?|a/c\\s*(?:no\\.?)?)(\\s*(?:is|:|#)?\\s*)(\\d{9,18})\\b");
    private static final Pattern OTP_CVV_PIN = Pattern.compile("(?i)\\b(otp|cvv|cvc|m?pin|passcode)(\\s*(?:is|:|code|number)?\\s*)(\\d{3,8})\\b");

    @Override
    public String convert(ILoggingEvent event) {
        String message = super.convert(event);
        if (message == null || message.isEmpty()) {
            return message;
        }
        String sanitized = BEARER_TOKEN.matcher(message).replaceAll("Bearer [REDACTED_TOKEN]");
        sanitized = API_KEY.matcher(sanitized).replaceAll("[REDACTED_API_KEY]");
        sanitized = EMAIL.matcher(sanitized).replaceAll("[REDACTED_EMAIL]");
        sanitized = PAN.matcher(sanitized).replaceAll("[REDACTED_PAN]");
        sanitized = ACCOUNT.matcher(sanitized).replaceAll("$1$2[REDACTED_ACCOUNT]");
        sanitized = AADHAAR.matcher(sanitized).replaceAll("[REDACTED_AADHAAR]");
        sanitized = CARD.matcher(sanitized).replaceAll("[REDACTED_CARD]");
        sanitized = OTP_CVV_PIN.matcher(sanitized).replaceAll("$1$2[REDACTED_SECRET]");
        sanitized = PHONE.matcher(sanitized).replaceAll("[REDACTED_PHONE]");
        return sanitized;
    }
}

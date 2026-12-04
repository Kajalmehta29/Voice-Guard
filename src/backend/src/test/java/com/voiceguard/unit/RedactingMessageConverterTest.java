package com.voiceguard.unit;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.voiceguard.common.RedactingMessageConverter;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

class RedactingMessageConverterTest {

    @Test
    void scrubsTokensApiKeysAndBfsiPiiFromLogMessages() {
        RedactingMessageConverter converter = new RedactingMessageConverter();
        Logger logger = (Logger) LoggerFactory.getLogger(RedactingMessageConverterTest.class);
        LoggingEvent event = new LoggingEvent(
                Logger.FQCN,
                logger,
                Level.INFO,
                "Header Bearer eyJhbGciOiJIUzI1NiJ9.abcdef123456 key vg_secret_key_999 PAN ABCDE1234F Aadhaar 2345 6789 0123",
                null,
                null
        );

        String output = converter.convert(event);

        assertThat(output)
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9", "vg_secret_key_999", "ABCDE1234F", "2345 6789 0123")
                .contains("Bearer [REDACTED_TOKEN]", "[REDACTED_API_KEY]", "[REDACTED_PAN]", "[REDACTED_AADHAAR]");
    }
}

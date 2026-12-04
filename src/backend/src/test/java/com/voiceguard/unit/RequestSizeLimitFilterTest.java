package com.voiceguard.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.RequestSizeLimitFilter;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class RequestSizeLimitFilterTest {

    @Test
    void rejectsChunkedStreamWithoutContentLengthWhenBytesExceedLimit() throws Exception {
        RequestSizeLimitFilter filter = new RequestSizeLimitFilter(128, 256, 64, new ObjectMapper());

        byte[] body = ("{\"text\":\"" + "a".repeat(200) + "\"}").getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/calls") {
            @Override
            public long getContentLengthLong() {
                return -1L; // Simulate Transfer-Encoding: chunked (no Content-Length header)
            }

            @Override
            public int getContentLength() {
                return -1;
            }
        };
        request.setContent(body);
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain chain = (req, res) -> req.getInputStream().readAllBytes();
        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("PAYLOAD_TOO_LARGE");
    }
}

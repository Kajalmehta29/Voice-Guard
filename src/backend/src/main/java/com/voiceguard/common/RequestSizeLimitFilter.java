package com.voiceguard.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Enforces strict aggregate HTTP request body byte ceilings before JSON deserialization.
 * Guards both Content-Length fast-path and chunked/streaming reads via a bounded ServletInputStream.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestSizeLimitFilter extends OncePerRequestFilter {

    private final long maxSingleCallBytes;
    private final long maxBulkCallBytes;
    private final long maxDefaultBytes;
    private final ObjectMapper objectMapper;

    public RequestSizeLimitFilter(
            @Value("${voiceguard.ingestion.max-single-request-bytes:524288}") long maxSingleCallBytes,
            @Value("${voiceguard.ingestion.max-bulk-request-bytes:4194304}") long maxBulkCallBytes,
            @Value("${voiceguard.ingestion.max-default-request-bytes:65536}") long maxDefaultBytes,
            ObjectMapper objectMapper
    ) {
        this.maxSingleCallBytes = maxSingleCallBytes;
        this.maxBulkCallBytes = maxBulkCallBytes;
        this.maxDefaultBytes = maxDefaultBytes;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        long limit = resolveLimit(request.getRequestURI());
        long declaredLength = request.getContentLengthLong();
        if (declaredLength > limit) {
            writePayloadTooLarge(response, limit);
            return;
        }

        BoundedRequestWrapper wrapped = new BoundedRequestWrapper(request, limit);
        try {
            filterChain.doFilter(wrapped, response);
        } catch (PayloadTooLargeException ex) {
            if (!response.isCommitted()) {
                writePayloadTooLarge(response, ex.getLimitBytes());
            }
        } catch (ServletException ex) {
            if (hasCause(ex, PayloadTooLargeException.class) && !response.isCommitted()) {
                writePayloadTooLarge(response, limit);
            } else {
                throw ex;
            }
        }
    }

    private long resolveLimit(String uri) {
        if (uri == null) {
            return maxDefaultBytes;
        }
        if (uri.startsWith("/api/v1/calls/bulk")) {
            return maxBulkCallBytes;
        }
        if (uri.startsWith("/api/v1/calls")) {
            return maxSingleCallBytes;
        }
        return maxDefaultBytes;
    }

    private void writePayloadTooLarge(HttpServletResponse response, long limitBytes) throws IOException {
        response.resetBuffer();
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        ProblemDetail problem = GlobalExceptionHandler.buildProblem(
                HttpStatus.PAYLOAD_TOO_LARGE,
                "PAYLOAD_TOO_LARGE",
                "Request body exceeds maximum allowed size of " + limitBytes + " bytes",
                null
        );
        objectMapper.writeValue(response.getOutputStream(), problem);
    }

    private boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        Throwable current = throwable;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    public static class PayloadTooLargeException extends IOException {
        private final long limitBytes;

        public PayloadTooLargeException(long limitBytes) {
            super("Request body exceeds maximum allowed size of " + limitBytes + " bytes");
            this.limitBytes = limitBytes;
        }

        public long getLimitBytes() {
            return limitBytes;
        }
    }

    private static class BoundedRequestWrapper extends HttpServletRequestWrapper {
        private final long maxBytes;
        private ServletInputStream boundedStream;

        BoundedRequestWrapper(HttpServletRequest request, long maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (boundedStream == null) {
                boundedStream = new BoundedServletInputStream(super.getInputStream(), maxBytes);
            }
            return boundedStream;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }

    private static class BoundedServletInputStream extends ServletInputStream {
        private final ServletInputStream delegate;
        private final long maxBytes;
        private long bytesRead = 0;

        BoundedServletInputStream(ServletInputStream delegate, long maxBytes) {
            this.delegate = delegate;
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            if (b != -1) {
                increment(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = delegate.read(b, off, len);
            if (n > 0) {
                increment(n);
            }
            return n;
        }

        private void increment(int count) throws PayloadTooLargeException {
            bytesRead += count;
            if (bytesRead > maxBytes) {
                throw new PayloadTooLargeException(maxBytes);
            }
        }

        @Override
        public boolean isFinished() {
            return delegate.isFinished();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            delegate.setReadListener(readListener);
        }
    }
}

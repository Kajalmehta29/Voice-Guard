package com.voiceguard.policy.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;

/**
 * Google Gemini REST adapter implementing {@link LlmEvaluatorPort} with strict timeouts,
 * JSON response MIME type enforcement, and structured retryable error mapping.
 */
public class GeminiLlmAdapter implements LlmEvaluatorPort {

    public static final String PROVIDER = "gemini";

    private final LlmEvaluationProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public GeminiLlmAdapter(LlmEvaluationProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        int timeout = (int) Math.min(Integer.MAX_VALUE, Math.max(1000L, properties.getTimeoutMs()));
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        this.restClient = RestClient.builder()
                .baseUrl(properties.getGemini().getBaseUrl())
                .requestFactory(factory)
                .build();
    }

    @Override
    public String providerName() {
        return PROVIDER;
    }

    @Override
    public String modelId() {
        return properties.getGemini().getModel();
    }

    @Override
    public LlmEvaluationResponse evaluate(LlmEvaluationRequest request) {
        String apiKey = properties.getGemini().getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new LlmProviderException("PROVIDER_CONFIG_MISSING", false, false, "GEMINI_API_KEY is not configured");
        }

        long startNanos = System.nanoTime();
        Map<String, Object> body = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", request.prompt().systemPrompt()))),
                "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", request.prompt().userPrompt())))),
                "generationConfig", Map.of(
                        "temperature", 0.0,
                        "responseMimeType", "application/json"
                )
        );

        try {
            String responseStr = restClient.post()
                    .uri("/v1beta/models/{model}:generateContent", modelId())
                    .header("x-goog-api-key", apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(responseStr);
            JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
            if (textNode.isMissingNode() || textNode.asText().isBlank()) {
                throw new LlmProviderException("MALFORMED_AI_OUTPUT", false, false, "Gemini response did not contain JSON text content");
            }
            int latencyMs = (int) Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
            return new LlmEvaluationResponse(PROVIDER, modelId(), textNode.asText(), latencyMs);
        } catch (LlmProviderException ex) {
            throw ex;
        } catch (HttpStatusCodeException httpEx) {
            int code = httpEx.getStatusCode().value();
            if (code == 429) {
                throw new LlmProviderException("PROVIDER_RATE_LIMITED", true, false, "Gemini rate limited (429)", httpEx);
            }
            boolean retryable = code >= 500 || code == 408;
            throw new LlmProviderException(
                    retryable ? "PROVIDER_UNAVAILABLE" : "PROVIDER_CLIENT_ERROR",
                    retryable,
                    code == 408,
                    "Gemini HTTP error " + code,
                    httpEx
            );
        } catch (ResourceAccessException ioEx) {
            boolean isTimeout = hasCause(ioEx, SocketTimeoutException.class);
            throw new LlmProviderException(
                    isTimeout ? "PROVIDER_TIMEOUT" : "PROVIDER_UNAVAILABLE",
                    true,
                    isTimeout,
                    "Gemini network/timeout error",
                    ioEx
            );
        } catch (Exception ex) {
            throw new LlmProviderException("PROVIDER_UNAVAILABLE", true, false, "Gemini call failed", ex);
        }
    }

    private boolean hasCause(Throwable ex, Class<? extends Throwable> target) {
        Throwable curr = ex;
        while (curr != null) {
            if (target.isInstance(curr)) {
                return true;
            }
            curr = curr.getCause();
        }
        return false;
    }
}

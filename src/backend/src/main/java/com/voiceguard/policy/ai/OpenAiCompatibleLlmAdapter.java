package com.voiceguard.policy.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;

/**
 * OpenAI-compatible chat-completions adapter (works with OpenAI, Groq, OpenRouter, or local Ollama)
 * enforcing JSON object output, strict timeouts, and retryable error mapping.
 */
public class OpenAiCompatibleLlmAdapter implements LlmEvaluatorPort {

    public static final String PROVIDER = "openai-compatible";

    private final LlmEvaluationProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public OpenAiCompatibleLlmAdapter(LlmEvaluationProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        int timeout = (int) Math.min(Integer.MAX_VALUE, Math.max(1000L, properties.getTimeoutMs()));
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        this.restClient = RestClient.builder()
                .baseUrl(properties.getOpenaiCompatible().getBaseUrl())
                .requestFactory(factory)
                .build();
    }

    @Override
    public String providerName() {
        return PROVIDER;
    }

    @Override
    public String modelId() {
        return properties.getOpenaiCompatible().getModel();
    }

    @Override
    public LlmEvaluationResponse evaluate(LlmEvaluationRequest request) {
        String apiKey = properties.getOpenaiCompatible().getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new LlmProviderException("PROVIDER_CONFIG_MISSING", false, false, "OPENAI_COMPAT_API_KEY is not configured");
        }

        long startNanos = System.nanoTime();
        Map<String, Object> body = Map.of(
                "model", modelId(),
                "temperature", 0.0,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", request.prompt().systemPrompt()),
                        Map.of("role", "user", "content", request.prompt().userPrompt())
                )
        );

        try {
            String responseStr = restClient.post()
                    .uri("/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(responseStr);
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (contentNode.isMissingNode() || contentNode.asText().isBlank()) {
                throw new LlmProviderException("MALFORMED_AI_OUTPUT", false, false, "OpenAI-compatible response did not contain JSON content");
            }
            int latencyMs = (int) Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
            return new LlmEvaluationResponse(PROVIDER, modelId(), contentNode.asText(), latencyMs);
        } catch (LlmProviderException ex) {
            throw ex;
        } catch (HttpStatusCodeException httpEx) {
            int code = httpEx.getStatusCode().value();
            if (code == 429) {
                throw new LlmProviderException("PROVIDER_RATE_LIMITED", true, false, "LLM provider rate limited (429)", httpEx);
            }
            boolean retryable = code >= 500 || code == 408;
            throw new LlmProviderException(
                    retryable ? "PROVIDER_UNAVAILABLE" : "PROVIDER_CLIENT_ERROR",
                    retryable,
                    code == 408,
                    "OpenAI-compatible HTTP error " + code,
                    httpEx
            );
        } catch (ResourceAccessException ioEx) {
            boolean isTimeout = hasCause(ioEx, SocketTimeoutException.class);
            throw new LlmProviderException(
                    isTimeout ? "PROVIDER_TIMEOUT" : "PROVIDER_UNAVAILABLE",
                    true,
                    isTimeout,
                    "OpenAI-compatible network/timeout error",
                    ioEx
            );
        } catch (Exception ex) {
            throw new LlmProviderException("PROVIDER_UNAVAILABLE", true, false, "OpenAI-compatible call failed", ex);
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

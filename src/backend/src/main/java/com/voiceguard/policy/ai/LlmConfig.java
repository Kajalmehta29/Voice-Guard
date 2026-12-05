package com.voiceguard.policy.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Locale;

@Configuration
@EnableConfigurationProperties(LlmEvaluationProperties.class)
public class LlmConfig {

    @Bean
    public LlmEvaluatorPort llmEvaluatorPort(LlmEvaluationProperties properties, ObjectMapper objectMapper) {
        String provider = properties.getProvider() != null
                ? properties.getProvider().trim().toLowerCase(Locale.ROOT)
                : LocalSimulationLlmAdapter.PROVIDER;

        return switch (provider) {
            case GeminiLlmAdapter.PROVIDER -> new GeminiLlmAdapter(properties, objectMapper);
            case OpenAiCompatibleLlmAdapter.PROVIDER -> new OpenAiCompatibleLlmAdapter(properties, objectMapper);
            case LocalSimulationLlmAdapter.PROVIDER -> new LocalSimulationLlmAdapter(objectMapper);
            default -> throw new IllegalArgumentException(
                    "Unsupported voiceguard.llm.provider: '" + provider
                            + "'. Supported values: local-simulation, gemini, openai-compatible"
            );
        };
    }
}

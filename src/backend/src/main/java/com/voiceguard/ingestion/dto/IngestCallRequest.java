package com.voiceguard.ingestion.dto;

import com.voiceguard.ingestion.Speaker;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record IngestCallRequest(
        @NotBlank(message = "externalCallId is required")
        @Size(max = 200, message = "externalCallId must be at most 200 characters")
        String externalCallId,

        @NotBlank(message = "agentId is required")
        @Size(max = 120, message = "agentId must be at most 120 characters")
        String agentId,

        @Size(max = 200, message = "agentName must be at most 200 characters")
        String agentName,

        @Size(max = 100, message = "agentDomain must be at most 100 characters")
        String agentDomain,

        @Size(max = 100, message = "agentModelVersion must be at most 100 characters")
        String agentModelVersion,

        @Size(max = 50, message = "channel must be at most 50 characters")
        String channel,

        Instant callStartedAt,
        Instant callEndedAt,

        @Size(max = 12, message = "metadata cannot exceed 12 permitted entries")
        Map<String, Object> metadata,

        @NotEmpty(message = "turns must contain at least one transcript turn")
        @Size(max = 250, message = "turns cannot exceed 250 turns per call")
        List<@Valid @NotNull(message = "turn entry cannot be null") TurnInput> turns
) {

    public record TurnInput(
            @NotNull(message = "speaker is required (AGENT, CUSTOMER, or SYSTEM)")
            Speaker speaker,

            @NotBlank(message = "turn text must not be blank")
            @Size(max = 4000, message = "turn text must be at most 4000 characters")
            String text,

            @Min(value = 0, message = "timestampMs must be non-negative")
            Long timestampMs
    ) {
        @Override
        public String toString() {
            return "TurnInput{speaker=" + speaker + ", timestampMs=" + timestampMs + "}";
        }
    }

    @Override
    public String toString() {
        return "IngestCallRequest{externalCallId='" + externalCallId + "', agentId='" + agentId
                + "', turnCount=" + (turns != null ? turns.size() : 0) + "}";
    }
}

package com.voiceguard.ingestion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "call_turns")
public class CallTurnEntity {

    @Id
    private UUID id;

    @Column(name = "call_id", nullable = false)
    private UUID callId;

    @Column(name = "turn_index", nullable = false)
    private int turnIndex;

    @Enumerated(EnumType.STRING)
    @Column(name = "speaker", nullable = false, length = 20)
    private Speaker speaker;

    @Column(name = "raw_text")
    private String rawText;

    @Column(name = "redacted_text", nullable = false)
    private String redactedText;

    @Column(name = "timestamp_ms")
    private Long timestampMs;

    protected CallTurnEntity() {
    }

    public CallTurnEntity(
            UUID id,
            UUID callId,
            int turnIndex,
            Speaker speaker,
            String rawText,
            String redactedText,
            Long timestampMs
    ) {
        this.id = id;
        this.callId = callId;
        this.turnIndex = turnIndex;
        this.speaker = speaker;
        this.rawText = rawText;
        this.redactedText = redactedText;
        this.timestampMs = timestampMs;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCallId() {
        return callId;
    }

    public int getTurnIndex() {
        return turnIndex;
    }

    public Speaker getSpeaker() {
        return speaker;
    }

    public String getRawText() {
        return rawText;
    }

    public String getRedactedText() {
        return redactedText;
    }

    public Long getTimestampMs() {
        return timestampMs;
    }

    /**
     * Intentionally omits rawText and redactedText to prohibit accidental transcript logging.
     */
    @Override
    public String toString() {
        return "CallTurnEntity{id=" + id + ", callId=" + callId + ", turnIndex=" + turnIndex + ", speaker=" + speaker + "}";
    }
}

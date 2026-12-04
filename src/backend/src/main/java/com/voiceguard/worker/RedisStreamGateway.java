package com.voiceguard.worker;

import io.lettuce.core.StreamMessage;
import io.lettuce.core.XAutoClaimArgs;
import io.lettuce.core.api.async.RedisStreamAsyncCommands;
import io.lettuce.core.models.stream.ClaimedMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Redis Streams transport adapter for at-least-once job delivery,
 * consumer-group reads,
 * cursor-based XAUTOCLAIM stale-pending recovery, XCLAIM IDLE 0 JUSTID lease
 * renewal,
 * explicit post-commit XACK, and DLQ stream mirroring.
 */
@Component
public class RedisStreamGateway {

    public static final String CURSOR_START = "0-0";
    private static final Logger log = LoggerFactory.getLogger(RedisStreamGateway.class);

    private final StringRedisTemplate redisTemplate;
    private final WorkerProperties properties;

    public RedisStreamGateway(StringRedisTemplate redisTemplate, WorkerProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    public void ensureConsumerGroup() {
        try {
            redisTemplate.execute((RedisCallback<String>) connection -> {
                connection.streamCommands().xGroupCreate(
                        properties.getStreamKey().getBytes(StandardCharsets.UTF_8),
                        properties.getConsumerGroup(),
                        ReadOffset.from(CURSOR_START),
                        true);
                return "OK";
            });
            log.info("Initialized Redis Stream consumer group [stream={}, group={}]",
                    properties.getStreamKey(), properties.getConsumerGroup());
        } catch (Exception ex) {
            if (isBusyGroupError(ex)) {
                return;
            }
            throw ex;
        }
    }

    public RecordId publishAuditJob(UUID eventId, UUID callId, int processingGeneration, String eventType) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("eventId", eventId.toString());
        fields.put("callId", callId.toString());
        fields.put("processingGeneration", String.valueOf(processingGeneration));
        fields.put("eventType", eventType);

        RecordId id = redisTemplate.opsForStream().add(
                StreamRecords.string(fields).withStreamKey(properties.getStreamKey()));
        if (id == null) {
            throw new IllegalStateException("Redis XADD returned null RecordId");
        }
        return id;
    }

    public RecordId publishDeadLetter(UUID dlqJobId, UUID callId, String errorCategory, String safeFailureReason,
            int attemptCount) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("dlqJobId", dlqJobId.toString());
        fields.put("callId", callId.toString());
        fields.put("errorCategory", errorCategory);
        fields.put("failureReason", safeFailureReason != null ? safeFailureReason : "Processing failed");
        fields.put("attemptCount", String.valueOf(attemptCount));

        RecordId id = redisTemplate.opsForStream().add(
                StreamRecords.string(fields).withStreamKey(properties.getDlqStreamKey()));
        if (id == null) {
            throw new IllegalStateException("Redis DLQ XADD returned null RecordId");
        }
        return id;
    }

    @SuppressWarnings("unchecked")
    public List<StreamJobMessage> readGroup(String consumerName, int count) {
        ensureConsumerGroup();
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                Consumer.from(properties.getConsumerGroup(), consumerName),
                StreamReadOptions.empty().count(count),
                StreamOffset.create(properties.getStreamKey(), ReadOffset.lastConsumed()));
        return mapRecords(records);
    }

    /**
     * Executes native Redis XAUTOCLAIM with an explicit scan cursor and COUNT
     * limit:
     * {@code XAUTOCLAIM <streamKey> <consumerGroup> <consumerName> <minIdleMs> <startCursor> COUNT <count>}.
     *
     * <p>
     * Returns the next scan cursor ("0-0" when the PEL scan completes) together
     * with any
     * stale messages claimed in this page, preventing starvation when fresh pending
     * entries
     * sit ahead of stale entries.
     */
    @SuppressWarnings("unchecked")
    public AutoClaimBatch autoClaimStalePending(
            String consumerName,
            Duration minIdle,
            String startCursor,
            int count) {
        ensureConsumerGroup();
        String effectiveCursor = (startCursor == null || startCursor.isBlank()) ? CURSOR_START : startCursor;
        int safeCount = Math.max(1, count);

        byte[] streamBytes = properties.getStreamKey().getBytes(StandardCharsets.UTF_8);
        byte[] groupBytes = properties.getConsumerGroup().getBytes(StandardCharsets.UTF_8);
        byte[] consumerBytes = consumerName.getBytes(StandardCharsets.UTF_8);

        XAutoClaimArgs<byte[]> args = new XAutoClaimArgs<byte[]>()
                .consumer(io.lettuce.core.Consumer.from(groupBytes, consumerBytes))
                .minIdleTime(minIdle)
                .startId(effectiveCursor)
                .count(safeCount);

        ClaimedMessages<byte[], byte[]> claimed = redisTemplate
                .execute((RedisCallback<ClaimedMessages<byte[], byte[]>>) connection -> {
                    Object nativeConn = connection.getNativeConnection();
                    try {
                        if (nativeConn instanceof RedisStreamAsyncCommands<?, ?> asyncCmds) {
                            return ((RedisStreamAsyncCommands<byte[], byte[]>) asyncCmds)
                                    .xautoclaim(streamBytes, args)
                                    .get(5, TimeUnit.SECONDS);
                        }
                        if (nativeConn instanceof io.lettuce.core.api.sync.RedisStreamCommands<?, ?> syncCmds) {
                            return ((io.lettuce.core.api.sync.RedisStreamCommands<byte[], byte[]>) syncCmds)
                                    .xautoclaim(streamBytes, args);
                        }
                        throw new IllegalStateException("Unsupported Redis native connection for XAUTOCLAIM: "
                                + (nativeConn != null ? nativeConn.getClass().getName() : "null"));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Interrupted while executing Redis XAUTOCLAIM", ie);
                    } catch (Exception ex) {
                        throw new IllegalStateException("Failed to execute Redis XAUTOCLAIM", ex);
                    }
                });

        if (claimed == null) {
            return new AutoClaimBatch(CURSOR_START, List.of());
        }

        String nextCursor = (claimed.getId() != null && !claimed.getId().isBlank()) ? claimed.getId() : CURSOR_START;
        List<StreamJobMessage> messages = new ArrayList<>();
        if (claimed.getMessages() != null) {
            for (StreamMessage<byte[], byte[]> sm : claimed.getMessages()) {
                if (sm == null || sm.getId() == null) {
                    continue;
                }
                Map<String, String> fields = new LinkedHashMap<>();
                if (sm.getBody() != null) {
                    for (Map.Entry<byte[], byte[]> entry : sm.getBody().entrySet()) {
                        if (entry.getKey() != null) {
                            String k = new String(entry.getKey(), StandardCharsets.UTF_8);
                            String v = entry.getValue() != null ? new String(entry.getValue(), StandardCharsets.UTF_8)
                                    : "";
                            fields.put(k, v);
                        }
                    }
                }
                StreamJobMessage parsed = toJobMessage(RecordId.of(sm.getId()), fields);
                if (parsed != null) {
                    messages.add(parsed);
                }
            }
        }
        return new AutoClaimBatch(nextCursor, messages);
    }

    /**
     * Renews the active worker's processing lease on a pending message by resetting
     * its Redis PEL
     * idle timer to 0ms via {@code XCLAIM ... IDLE 0 JUSTID}, preventing false
     * crash recovery
     * while a healthy worker is still executing a slow audit.
     */
    public boolean renewMessageLease(String consumerName, RecordId recordId) {
        if (recordId == null) {
            return false;
        }
        List<RecordId> claimed = redisTemplate
                .execute((RedisCallback<List<RecordId>>) connection -> connection.streamCommands().xClaimJustId(
                        properties.getStreamKey().getBytes(StandardCharsets.UTF_8),
                        properties.getConsumerGroup(),
                        consumerName,
                        RedisStreamCommands.XClaimOptions
                                .minIdle(Duration.ZERO)
                                .ids(recordId)
                                .idle(Duration.ZERO)));
        return claimed != null && !claimed.isEmpty();
    }

    public void acknowledge(RecordId recordId) {
        if (recordId == null) {
            return;
        }
        redisTemplate.opsForStream().acknowledge(
                properties.getStreamKey(),
                properties.getConsumerGroup(),
                recordId);
    }

    public QueueDepthSnapshot getQueueDepth() {
        Long streamLen = redisTemplate.opsForStream().size(properties.getStreamKey());
        Long dlqLen = redisTemplate.opsForStream().size(properties.getDlqStreamKey());
        long pendingCount = 0;
        try {
            PendingMessagesSummary summary = redisTemplate.opsForStream()
                    .pending(properties.getStreamKey(), properties.getConsumerGroup());
            if (summary != null) {
                pendingCount = summary.getTotalPendingMessages();
            }
        } catch (Exception ignored) {
            pendingCount = 0;
        }
        return new QueueDepthSnapshot(
                streamLen != null ? streamLen : 0L,
                pendingCount,
                dlqLen != null ? dlqLen : 0L);
    }

    private List<StreamJobMessage> mapRecords(List<MapRecord<String, Object, Object>> records) {
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        List<StreamJobMessage> result = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> rec : records) {
            Map<String, String> fields = new LinkedHashMap<>();
            for (Map.Entry<Object, Object> e : rec.getValue().entrySet()) {
                if (e.getKey() != null) {
                    fields.put(e.getKey().toString(), e.getValue() != null ? e.getValue().toString() : "");
                }
            }
            StreamJobMessage parsed = toJobMessage(rec.getId(), fields);
            if (parsed != null) {
                result.add(parsed);
            }
        }
        return result;
    }

    private StreamJobMessage toJobMessage(RecordId recordId, Map<String, String> fields) {
        String callIdRaw = fields.get("callId");
        String genRaw = fields.getOrDefault("processingGeneration", "1");
        String eventId = fields.getOrDefault("eventId", "");
        String eventType = fields.getOrDefault("eventType", "");
        if (callIdRaw == null || callIdRaw.isBlank()) {
            log.warn("Received malformed Redis Stream record without callId [recordId={}]", recordId);
            acknowledge(recordId);
            return null;
        }
        try {
            return new StreamJobMessage(
                    recordId,
                    UUID.fromString(callIdRaw),
                    Integer.parseInt(genRaw),
                    eventId,
                    eventType);
        } catch (IllegalArgumentException ex) {
            log.warn("Received unparseable Redis Stream record [recordId={}]", recordId);
            acknowledge(recordId);
            return null;
        }
    }

    private boolean isBusyGroupError(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current.getMessage() != null && current.getMessage().contains("BUSYGROUP")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    public record AutoClaimBatch(String nextCursor, List<StreamJobMessage> messages) {
    }

    public record QueueDepthSnapshot(long streamLength, long pendingCount, long dlqLength) {
    }
}

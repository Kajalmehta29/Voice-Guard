package com.voiceguard.retention;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "voiceguard.retention")
public class RetentionProperties {

    private int rawTranscriptRetentionDays = 30;
    private int purgeBatchSize = 200;
    private boolean schedulingEnabled = true;
    private long purgeIntervalMs = 3_600_000L;

    public int getRawTranscriptRetentionDays() {
        return rawTranscriptRetentionDays;
    }

    public void setRawTranscriptRetentionDays(int rawTranscriptRetentionDays) {
        this.rawTranscriptRetentionDays = rawTranscriptRetentionDays;
    }

    public int getPurgeBatchSize() {
        return purgeBatchSize;
    }

    public void setPurgeBatchSize(int purgeBatchSize) {
        this.purgeBatchSize = purgeBatchSize;
    }

    public boolean isSchedulingEnabled() {
        return schedulingEnabled;
    }

    public void setSchedulingEnabled(boolean schedulingEnabled) {
        this.schedulingEnabled = schedulingEnabled;
    }

    public long getPurgeIntervalMs() {
        return purgeIntervalMs;
    }

    public void setPurgeIntervalMs(long purgeIntervalMs) {
        this.purgeIntervalMs = purgeIntervalMs;
    }
}

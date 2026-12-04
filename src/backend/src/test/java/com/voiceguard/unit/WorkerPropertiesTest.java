package com.voiceguard.unit;

import com.voiceguard.worker.WorkerProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerPropertiesTest {

    @Test
    void defaultTimingHierarchyPassesValidation() {
        WorkerProperties props = new WorkerProperties();
        assertThatCode(props::validateTimingInvariants).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnsafeClaimIdleOrLeaseRelationships() {
        WorkerProperties claimTooShort = new WorkerProperties();
        claimTooShort.setMaxProcessingDurationMs(60_000);
        claimTooShort.setClaimIdleMs(60_000);
        assertThatThrownBy(claimTooShort::validateTimingInvariants)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("claim-idle-ms");

        WorkerProperties processingTooShort = new WorkerProperties();
        processingTooShort.setLlmTimeoutMs(20_000);
        processingTooShort.setMaxProcessingDurationMs(15_000);
        assertThatThrownBy(processingTooShort::validateTimingInvariants)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("max-processing-duration-ms");

        WorkerProperties leaseTooSlow = new WorkerProperties();
        leaseTooSlow.setClaimIdleMs(60_000);
        leaseTooSlow.setLeaseRenewIntervalMs(60_000);
        assertThatThrownBy(leaseTooSlow::validateTimingInvariants)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lease-renew-interval-ms");
    }
}

package com.voiceguard.unit;

import com.voiceguard.security.LoginRateLimiter;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class LoginRateLimiterTest {

    @Test
    void locksOutAfterMaxFailuresAndExpiresAfterLockoutWindow() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-01-10T10:00:00Z"));
        Clock mutableClock = mutableClock(now);

        LoginRateLimiter limiter = new LoginRateLimiter(true, 3, 10, 300, 120, 100, 100, mutableClock);

        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquireAttempt("10.0.0.1", "admin@voiceguard.test")).isZero();
            limiter.recordFailure("10.0.0.1", "admin@voiceguard.test");
        }

        // 4th attempt is blocked
        assertThat(limiter.tryAcquireAttempt("10.0.0.1", "admin@voiceguard.test")).isGreaterThan(0);

        // Advance past lockout window -> allowed again
        now.set(now.get().plusSeconds(121));
        assertThat(limiter.tryAcquireAttempt("10.0.0.1", "admin@voiceguard.test")).isZero();
    }

    @Test
    void successfulLoginResetsUserFailureStateWithoutClearingAggregateIpProtection() {
        Clock fixed = Clock.fixed(Instant.parse("2026-01-10T10:00:00Z"), ZoneOffset.UTC);
        LoginRateLimiter limiter = new LoginRateLimiter(true, 3, 4, 300, 120, 100, 100, fixed);

        // 2 failures for user1 -> ip aggregate = 2
        assertThat(limiter.tryAcquireAttempt("10.0.0.2", "user1")).isZero();
        limiter.recordFailure("10.0.0.2", "user1");
        assertThat(limiter.tryAcquireAttempt("10.0.0.2", "user1")).isZero();
        limiter.recordFailure("10.0.0.2", "user1");

        // 3rd attempt for user1 succeeds -> clears user1 bucket, refunds only this 1 attempt on IP (IP remains 2)
        assertThat(limiter.tryAcquireAttempt("10.0.0.2", "user1")).isZero();
        limiter.recordSuccess("10.0.0.2", "user1");

        // 2 more failures from other usernames push IP aggregate to 4 (the IP threshold)
        assertThat(limiter.tryAcquireAttempt("10.0.0.2", "user2")).isZero();
        limiter.recordFailure("10.0.0.2", "user2");
        assertThat(limiter.tryAcquireAttempt("10.0.0.2", "user3")).isZero();
        limiter.recordFailure("10.0.0.2", "user3");

        // Next attempt from same IP (even for a brand-new user or user1) is locked out by aggregate IP cap
        assertThat(limiter.tryAcquireAttempt("10.0.0.2", "brand-new-user")).isGreaterThan(0);
        assertThat(limiter.tryAcquireAttempt("10.0.0.2", "user1")).isGreaterThan(0);
    }

    @Test
    void concurrentParallelAttemptsCannotBypassConfiguredLimit() throws Exception {
        Clock fixed = Clock.fixed(Instant.parse("2026-01-10T10:00:00Z"), ZoneOffset.UTC);
        int maxAttempts = 5;
        int threads = 25;
        LoginRateLimiter limiter = new LoginRateLimiter(true, maxAttempts, 50, 300, 120, 100, 100, fixed);

        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);

        try {
            List<Future<Long>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    long retryAfter = limiter.tryAcquireAttempt("10.0.0.5", "admin@voiceguard.test");
                    if (retryAfter == 0) {
                        // Simulate slow password verification before recording failure
                        Thread.sleep(25);
                        limiter.recordFailure("10.0.0.5", "admin@voiceguard.test");
                    }
                    return retryAfter;
                }));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int admitted = 0;
            int throttled = 0;
            for (Future<Long> f : futures) {
                if (f.get(10, TimeUnit.SECONDS) == 0L) {
                    admitted++;
                } else {
                    throttled++;
                }
            }

            assertThat(admitted).isEqualTo(maxAttempts);
            assertThat(throttled).isEqualTo(threads - maxAttempts);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void boundedStorageCleansExpiredEntriesAndNeverEvictsActiveLockouts() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-01-10T10:00:00Z"));
        Clock mutableClock = mutableClock(now);

        // Max 3 user+IP entries, window = 60s, lockout = 300s
        LoginRateLimiter limiter = new LoginRateLimiter(true, 2, 50, 60, 300, 3, 10, mutableClock);

        // 1. Lock out 'locked-user'
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "locked-user")).isZero();
        limiter.recordFailure("10.0.0.9", "locked-user");
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "locked-user")).isZero();
        limiter.recordFailure("10.0.0.9", "locked-user");
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "locked-user")).isGreaterThan(0);

        // 2. Flood with 5 distinct non-locked usernames -> capacity remains <= 3 and active lockout stays intact
        for (int i = 1; i <= 5; i++) {
            assertThat(limiter.tryAcquireAttempt("10.0.0.9", "spray-user-" + i)).isZero();
            limiter.recordFailure("10.0.0.9", "spray-user-" + i);
            assertThat(limiter.getTrackedUserIpCount()).isLessThanOrEqualTo(3);
        }
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "locked-user")).isGreaterThan(0);

        // 3. Advance past failure window (61s) but BEFORE lockout expiry (300s):
        // cleanup removes stale non-locked entries while keeping active lockout
        now.set(now.get().plusSeconds(61));
        limiter.cleanupExpired();
        assertThat(limiter.getTrackedUserIpCount()).isEqualTo(1);
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "locked-user")).isGreaterThan(0);

        // 4. Fill all 3 slots with active lockouts -> 4th new user fails closed without evicting any active lockout
        for (String user : List.of("locked-2", "locked-3")) {
            assertThat(limiter.tryAcquireAttempt("10.0.0.9", user)).isZero();
            limiter.recordFailure("10.0.0.9", user);
            assertThat(limiter.tryAcquireAttempt("10.0.0.9", user)).isZero();
            limiter.recordFailure("10.0.0.9", user);
        }
        assertThat(limiter.getTrackedUserIpCount()).isEqualTo(3);
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "overflow-user")).isGreaterThan(0);
        assertThat(limiter.getTrackedUserIpCount()).isEqualTo(3);
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "locked-user")).isGreaterThan(0);
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "locked-2")).isGreaterThan(0);
        assertThat(limiter.tryAcquireAttempt("10.0.0.9", "locked-3")).isGreaterThan(0);

        // 5. Advance past all lockout expirations -> cleanup empties both maps completely
        now.set(now.get().plusSeconds(301));
        limiter.cleanupExpired();
        assertThat(limiter.getTrackedUserIpCount()).isZero();
        assertThat(limiter.getTrackedIpCount()).isZero();
    }

    private Clock mutableClock(AtomicReference<Instant> ref) {
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return ref.get();
            }
        };
    }
}

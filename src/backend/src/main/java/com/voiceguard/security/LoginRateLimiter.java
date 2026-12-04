package com.voiceguard.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Lightweight, thread-safe in-memory login throttler with atomic attempt reservation
 * and bounded LRU storage.
 *
 * <p>Attempts are atomically reserved BEFORE password verification so concurrent requests
 * cannot race past {@code maxAttempts}. Expired entries are cleaned up opportunistically
 * and active lockouts are never evicted under capacity pressure.
 */
@Component
public class LoginRateLimiter {

    private static final class AttemptWindow {
        Instant windowStart;
        int attempts;
        Instant lockedUntil;

        AttemptWindow(Instant now) {
            this.windowStart = now;
            this.attempts = 0;
            this.lockedUntil = null;
        }
    }

    private final boolean enabled;
    private final int maxAttempts;
    private final int maxAttemptsPerIp;
    private final long windowSeconds;
    private final long lockoutSeconds;
    private final int maxTrackedUserIpEntries;
    private final int maxTrackedIpEntries;
    private final Clock clock;

    private final ReentrantLock lock = new ReentrantLock();
    private final LinkedHashMap<String, AttemptWindow> userIpBuckets = new LinkedHashMap<>(64, 0.75f, true);
    private final LinkedHashMap<String, AttemptWindow> ipBuckets = new LinkedHashMap<>(64, 0.75f, true);
    private int operationsSinceCleanup = 0;

    @Autowired
    public LoginRateLimiter(VoiceGuardSecurityProperties properties) {
        this(
                properties.getLoginRateLimit().isEnabled(),
                properties.getLoginRateLimit().getMaxAttempts(),
                properties.getLoginRateLimit().getMaxAttemptsPerIp(),
                properties.getLoginRateLimit().getWindowSeconds(),
                properties.getLoginRateLimit().getLockoutSeconds(),
                properties.getLoginRateLimit().getMaxTrackedUserIpEntries(),
                properties.getLoginRateLimit().getMaxTrackedIpEntries(),
                Clock.systemUTC()
        );
    }

    public LoginRateLimiter(
            boolean enabled,
            int maxAttempts,
            int maxAttemptsPerIp,
            long windowSeconds,
            long lockoutSeconds,
            int maxTrackedUserIpEntries,
            int maxTrackedIpEntries,
            Clock clock
    ) {
        this.enabled = enabled;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.maxAttemptsPerIp = Math.max(this.maxAttempts, maxAttemptsPerIp);
        this.windowSeconds = Math.max(1, windowSeconds);
        this.lockoutSeconds = Math.max(1, lockoutSeconds);
        this.maxTrackedUserIpEntries = Math.max(1, maxTrackedUserIpEntries);
        this.maxTrackedIpEntries = Math.max(1, maxTrackedIpEntries);
        this.clock = clock;
    }

    /**
     * Atomically checks lockout state and reserves one authentication attempt slot in both
     * the (clientIp, username) and aggregate clientIp buckets BEFORE password verification.
     *
     * @return 0 if the attempt is admitted; otherwise remaining Retry-After seconds (> 0).
     */
    public long tryAcquireAttempt(String clientIp, String username) {
        if (!enabled) {
            return 0;
        }
        String ipKey = normalizeIp(clientIp);
        String userKey = userIpKey(ipKey, username);

        lock.lock();
        try {
            Instant now = clock.instant();
            maybePeriodicCleanup(now);

            AttemptWindow ipWindow = ipBuckets.get(ipKey);
            AttemptWindow userWindow = userIpBuckets.get(userKey);

            long activeRetry = Math.max(remainingLockout(ipWindow, now), remainingLockout(userWindow, now));
            if (activeRetry > 0) {
                return activeRetry;
            }

            // Reset expired windows or expired lockouts before evaluating capacity/thresholds
            if (ipWindow != null && isWindowOrLockExpired(ipWindow, now)) {
                ipBuckets.remove(ipKey);
                ipWindow = null;
            }
            if (userWindow != null && isWindowOrLockExpired(userWindow, now)) {
                userIpBuckets.remove(userKey);
                userWindow = null;
            }

            // Check thresholds BEFORE reserving (blocks concurrent bursts beyond maxAttempts)
            if (ipWindow != null && ipWindow.attempts >= maxAttemptsPerIp) {
                ipWindow.lockedUntil = now.plusSeconds(lockoutSeconds);
                return lockoutSeconds;
            }
            if (userWindow != null && userWindow.attempts >= maxAttempts) {
                userWindow.lockedUntil = now.plusSeconds(lockoutSeconds);
                return lockoutSeconds;
            }

            // Enforce bounded storage without ever evicting active lockouts
            if (ipWindow == null && !ensureCapacity(ipBuckets, maxTrackedIpEntries, now)) {
                return lockoutSeconds;
            }
            if (userWindow == null && !ensureCapacity(userIpBuckets, maxTrackedUserIpEntries, now)) {
                return lockoutSeconds;
            }

            if (ipWindow == null) {
                ipWindow = new AttemptWindow(now);
                ipBuckets.put(ipKey, ipWindow);
            }
            if (userWindow == null) {
                userWindow = new AttemptWindow(now);
                userIpBuckets.put(userKey, userWindow);
            }

            ipWindow.attempts++;
            userWindow.attempts++;
            return 0;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Finalizes a failed authentication whose slot was already reserved by {@link #tryAcquireAttempt}.
     * Arms the lockout timer immediately when the reserved attempt reaches the configured threshold.
     */
    public void recordFailure(String clientIp, String username) {
        if (!enabled) {
            return;
        }
        String ipKey = normalizeIp(clientIp);
        String userKey = userIpKey(ipKey, username);

        lock.lock();
        try {
            Instant now = clock.instant();
            AttemptWindow userWindow = userIpBuckets.get(userKey);
            if (userWindow != null && userWindow.attempts >= maxAttempts && !isActivelyLocked(userWindow, now)) {
                userWindow.lockedUntil = now.plusSeconds(lockoutSeconds);
            }
            AttemptWindow ipWindow = ipBuckets.get(ipKey);
            if (ipWindow != null && ipWindow.attempts >= maxAttemptsPerIp && !isActivelyLocked(ipWindow, now)) {
                ipWindow.lockedUntil = now.plusSeconds(lockoutSeconds);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Resets the username-specific failure state on successful authentication and refunds ONLY
     * this single successful attempt's reservation from the aggregate IP bucket so prior failures
     * from other usernames on the same IP remain protected.
     */
    public void recordSuccess(String clientIp, String username) {
        if (!enabled) {
            return;
        }
        String ipKey = normalizeIp(clientIp);
        String userKey = userIpKey(ipKey, username);

        lock.lock();
        try {
            Instant now = clock.instant();
            userIpBuckets.remove(userKey);

            AttemptWindow ipWindow = ipBuckets.get(ipKey);
            if (ipWindow != null && !isActivelyLocked(ipWindow, now)) {
                ipWindow.attempts = Math.max(0, ipWindow.attempts - 1);
                if (ipWindow.attempts == 0) {
                    ipBuckets.remove(ipKey);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Removes expired windows and expired lockouts from both maps; never removes active lockouts.
     */
    public void cleanupExpired() {
        lock.lock();
        try {
            Instant now = clock.instant();
            purgeStaleEntries(userIpBuckets, now);
            purgeStaleEntries(ipBuckets, now);
        } finally {
            lock.unlock();
        }
    }

    public int getTrackedUserIpCount() {
        lock.lock();
        try {
            return userIpBuckets.size();
        } finally {
            lock.unlock();
        }
    }

    public int getTrackedIpCount() {
        lock.lock();
        try {
            return ipBuckets.size();
        } finally {
            lock.unlock();
        }
    }

    public void resetAll() {
        lock.lock();
        try {
            userIpBuckets.clear();
            ipBuckets.clear();
            operationsSinceCleanup = 0;
        } finally {
            lock.unlock();
        }
    }

    private void maybePeriodicCleanup(Instant now) {
        operationsSinceCleanup++;
        if (operationsSinceCleanup >= 256) {
            operationsSinceCleanup = 0;
            purgeStaleEntries(userIpBuckets, now);
            purgeStaleEntries(ipBuckets, now);
        }
    }

    private boolean ensureCapacity(LinkedHashMap<String, AttemptWindow> map, int capacity, Instant now) {
        if (map.size() < capacity) {
            return true;
        }
        purgeStaleEntries(map, now);
        if (map.size() < capacity) {
            return true;
        }
        // Evict the least-recently-used NON-LOCKED entry; never evict an active lockout
        Iterator<Map.Entry<String, AttemptWindow>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, AttemptWindow> entry = it.next();
            if (!isActivelyLocked(entry.getValue(), now)) {
                it.remove();
                return true;
            }
        }
        // All tracked entries are active lockouts -> fail closed rather than dropping active lockouts
        return false;
    }

    private void purgeStaleEntries(LinkedHashMap<String, AttemptWindow> map, Instant now) {
        Iterator<Map.Entry<String, AttemptWindow>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            AttemptWindow window = it.next().getValue();
            if (!isActivelyLocked(window, now) && (window.attempts == 0 || isWindowOrLockExpired(window, now))) {
                it.remove();
            }
        }
    }

    private boolean isActivelyLocked(AttemptWindow window, Instant now) {
        return window != null && window.lockedUntil != null && now.isBefore(window.lockedUntil);
    }

    private boolean isWindowOrLockExpired(AttemptWindow window, Instant now) {
        if (window.lockedUntil != null) {
            return !now.isBefore(window.lockedUntil);
        }
        return now.isAfter(window.windowStart.plusSeconds(windowSeconds));
    }

    private long remainingLockout(AttemptWindow window, Instant now) {
        if (!isActivelyLocked(window, now)) {
            return 0;
        }
        long seconds = window.lockedUntil.getEpochSecond() - now.getEpochSecond();
        return Math.max(1, seconds);
    }

    private String userIpKey(String normalizedIp, String username) {
        String normalizedUser = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        return normalizedIp + "|" + normalizedUser;
    }

    private String normalizeIp(String clientIp) {
        return (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
    }
}

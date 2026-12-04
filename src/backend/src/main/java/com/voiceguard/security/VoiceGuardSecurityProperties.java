package com.voiceguard.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "voiceguard.security")
public class VoiceGuardSecurityProperties {

    private String jwtSecret;
    private long jwtExpirationSeconds = 3600;
    private List<String> corsAllowedOrigins = new ArrayList<>(List.of("http://localhost:5173"));
    private LoginRateLimitProperties loginRateLimit = new LoginRateLimitProperties();
    private SeedProperties seed = new SeedProperties();

    public String getJwtSecret() {
        return jwtSecret;
    }

    public void setJwtSecret(String jwtSecret) {
        this.jwtSecret = jwtSecret;
    }

    public long getJwtExpirationSeconds() {
        return jwtExpirationSeconds;
    }

    public void setJwtExpirationSeconds(long jwtExpirationSeconds) {
        this.jwtExpirationSeconds = jwtExpirationSeconds;
    }

    public List<String> getCorsAllowedOrigins() {
        return corsAllowedOrigins;
    }

    public void setCorsAllowedOrigins(List<String> corsAllowedOrigins) {
        this.corsAllowedOrigins = corsAllowedOrigins;
    }

    public SeedProperties getSeed() {
        return seed;
    }

    public void setSeed(SeedProperties seed) {
        this.seed = seed;
    }

    public LoginRateLimitProperties getLoginRateLimit() {
        return loginRateLimit;
    }

    public void setLoginRateLimit(LoginRateLimitProperties loginRateLimit) {
        this.loginRateLimit = loginRateLimit;
    }

    public static class LoginRateLimitProperties {
        private boolean enabled = true;
        private int maxAttempts = 5;
        private int maxAttemptsPerIp = 15;
        private long windowSeconds = 300;
        private long lockoutSeconds = 300;
        private int maxTrackedUserIpEntries = 10000;
        private int maxTrackedIpEntries = 5000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public int getMaxAttemptsPerIp() {
            return maxAttemptsPerIp;
        }

        public void setMaxAttemptsPerIp(int maxAttemptsPerIp) {
            this.maxAttemptsPerIp = maxAttemptsPerIp;
        }

        public long getWindowSeconds() {
            return windowSeconds;
        }

        public void setWindowSeconds(long windowSeconds) {
            this.windowSeconds = windowSeconds;
        }

        public long getLockoutSeconds() {
            return lockoutSeconds;
        }

        public void setLockoutSeconds(long lockoutSeconds) {
            this.lockoutSeconds = lockoutSeconds;
        }

        public int getMaxTrackedUserIpEntries() {
            return maxTrackedUserIpEntries;
        }

        public void setMaxTrackedUserIpEntries(int maxTrackedUserIpEntries) {
            this.maxTrackedUserIpEntries = maxTrackedUserIpEntries;
        }

        public int getMaxTrackedIpEntries() {
            return maxTrackedIpEntries;
        }

        public void setMaxTrackedIpEntries(int maxTrackedIpEntries) {
            this.maxTrackedIpEntries = maxTrackedIpEntries;
        }
    }

    public static class SeedProperties {
        private boolean enabled = true;
        private AccountProperties admin = new AccountProperties();
        private AccountProperties reviewer = new AccountProperties();
        private AccountProperties auditor = new AccountProperties();
        private IngestionClientSeedProperties ingestionClient = new IngestionClientSeedProperties();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public AccountProperties getAdmin() {
            return admin;
        }

        public void setAdmin(AccountProperties admin) {
            this.admin = admin;
        }

        public AccountProperties getReviewer() {
            return reviewer;
        }

        public void setReviewer(AccountProperties reviewer) {
            this.reviewer = reviewer;
        }

        public AccountProperties getAuditor() {
            return auditor;
        }

        public void setAuditor(AccountProperties auditor) {
            this.auditor = auditor;
        }

        public IngestionClientSeedProperties getIngestionClient() {
            return ingestionClient;
        }

        public void setIngestionClient(IngestionClientSeedProperties ingestionClient) {
            this.ingestionClient = ingestionClient;
        }
    }

    public static class AccountProperties {
        private String username;
        private String password;

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class IngestionClientSeedProperties {
        private String clientKeyId;
        private String tenantId;
        private String sourceSystem;
        private String name = "Seeded BFSI Voice Gateway";
        private String apiKey;

        public String getClientKeyId() {
            return clientKeyId;
        }

        public void setClientKeyId(String clientKeyId) {
            this.clientKeyId = clientKeyId;
        }

        public String getTenantId() {
            return tenantId;
        }

        public void setTenantId(String tenantId) {
            this.tenantId = tenantId;
        }

        public String getSourceSystem() {
            return sourceSystem;
        }

        public void setSourceSystem(String sourceSystem) {
            this.sourceSystem = sourceSystem;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }
    }
}

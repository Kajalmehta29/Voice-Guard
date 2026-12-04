package com.voiceguard.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(WorkerProperties.class)
public class WorkerConfig {

    @Bean
    @ConditionalOnMissingBean(CallAuditProcessor.class)
    public CallAuditProcessor baselinePhase3CallProcessor() {
        return new BaselinePhase3CallProcessor();
    }
}

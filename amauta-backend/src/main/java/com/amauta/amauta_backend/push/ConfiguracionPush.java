package com.amauta.amauta_backend.push;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.push.enabled", havingValue = "true")
class ConfiguracionPush {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler amautaPushScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("amauta-push-");
        return scheduler;
    }
}

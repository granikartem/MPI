package com.karavany.common.health;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import java.util.concurrent.TimeUnit;

/** Ограничивает ожидание вспомогательного хранилища при его отказе. */
@Configuration
public class MongoTimeoutConfig {

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    MongoClientSettingsBuilderCustomizer mongoTimeouts(
            @Value("${karavany.mongo.timeout-ms:3000}") int timeoutMs,
            @Value("${karavany.mongo.read-timeout-ms:15000}") int readTimeoutMs) {
        if (timeoutMs <= 0 || readTimeoutMs <= 0) {
            throw new IllegalArgumentException("MongoDB timeouts must be positive");
        }
        // Записи аудита и снимка риска могут последовательно ожидать MongoDB
        // после коммита одной транзакции. Ограничиваем каждый вид ожидания.
        return builder -> builder
                .applyToClusterSettings(settings -> settings.serverSelectionTimeout(timeoutMs, TimeUnit.MILLISECONDS))
                .applyToSocketSettings(settings -> settings
                        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS))
                .applyToConnectionPoolSettings(settings -> settings.maxWaitTime(timeoutMs, TimeUnit.MILLISECONDS));
    }
}


package com.karavany.audit;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Подключает {@link AuditProperties}; недопустимый срок хранения журнала останавливает старт приложения. */
@Configuration
@EnableConfigurationProperties(AuditProperties.class)
public class AuditConfig {
}

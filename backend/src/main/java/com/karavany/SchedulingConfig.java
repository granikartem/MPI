package com.karavany;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Включает плановые задачи (UC-34: автоматическое истечение подписок). */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}

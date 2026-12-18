package com.shop.common.event;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on @Scheduled for every service that scans com.shop.common (needed by the outbox relay). */
@Configuration
@EnableScheduling
class SchedulingConfig { }
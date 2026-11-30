package com.gymvip.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Expire idle security budgets even when optional reminder jobs are disabled. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class RateLimitSchedulingConfiguration {
}

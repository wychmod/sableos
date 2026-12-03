package com.sableos.boot.run;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 运行时限和订阅队列容量。 */
@ConfigurationProperties(prefix = "sableos.run")
public record RunProperties(
    @DefaultValue("60s") Duration defaultTimeout,
    @DefaultValue("256") int subscriberQueueCapacity) {}

package com.daf360.payroll.modules.periodclosure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/** The clock of the payroll closing: « today » in the payroll's zone, replaceable in tests. */
@Configuration
public class PeriodClosureConfig {

    @Bean
    @ConditionalOnMissingBean(Clock.class)
    public Clock periodClosureClock(@Value("${app.period-closure.zone:Africa/Tunis}") String zone) {
        return Clock.system(ZoneId.of(zone));
    }
}

package com.daf360.payroll.modules.periodclosure;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class PeriodClosureControllerSecurityTest {

    private static String rule(String method) {
        Method m = Arrays.stream(PeriodClosureController.class.getDeclaredMethods())
                .filter(x -> x.getName().equals(method)).findFirst().orElseThrow();
        return m.getAnnotation(PreAuthorize.class).value();
    }

    @Test void closeAndDateNeedClosePeriod() {
        assertThat(rule("close")).contains("PAYROLL_CLOSE_PERIOD").doesNotContain("PAYROLL_REOPEN_PERIOD");
        assertThat(rule("setClosingDate")).contains("PAYROLL_CLOSE_PERIOD");
    }

    @Test void reopenNeedsReopenPeriod() {
        assertThat(rule("reopen")).contains("PAYROLL_REOPEN_PERIOD").doesNotContain("PAYROLL_CLOSE_PERIOD'");
    }

    @Test void readsAcceptViewersRunnersAndClosers() {
        assertThat(rule("year")).contains("PAYROLL_VIEW_RESULTS", "PAYROLL_RUN_ENGINE", "PAYROLL_CLOSE_PERIOD",
                "PAYROLL_REOPEN_PERIOD");
        assertThat(rule("events")).isEqualTo(rule("year"));
    }
}

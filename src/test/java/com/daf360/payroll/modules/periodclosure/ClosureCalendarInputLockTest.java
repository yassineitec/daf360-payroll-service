package com.daf360.payroll.modules.periodclosure;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class ClosureCalendarInputLockTest {

    @Test void calendarPeriodKeepsTheMonthOfTheDate() {
        assertThat(ClosureCalendar.payrollMonthOf(LocalDate.of(2026, 11, 30), 1)).isEqualTo(YearMonth.of(2026, 11));
        assertThat(ClosureCalendar.payrollMonthOf(LocalDate.of(2026, 11, 30), 0)).isEqualTo(YearMonth.of(2026, 11));
    }

    @Test void shiftedPeriodBoundaries() {
        assertThat(ClosureCalendar.payrollMonthOf(LocalDate.of(2026, 11, 20), 21)).isEqualTo(YearMonth.of(2026, 11));
        assertThat(ClosureCalendar.payrollMonthOf(LocalDate.of(2026, 11, 21), 21)).isEqualTo(YearMonth.of(2026, 12));
    }

    @Test void december21RollsToJanuaryOfNextYear() {
        assertThat(ClosureCalendar.payrollMonthOf(LocalDate.of(2026, 12, 21), 21)).isEqualTo(YearMonth.of(2027, 1));
        assertThat(ClosureCalendar.payrollMonthOf(LocalDate.of(2026, 12, 20), 21)).isEqualTo(YearMonth.of(2026, 12));
    }

    @Test void inputDeadlineIsClampedToTheMonthEnd() {
        assertThat(ClosureCalendar.inputDeadline(12, 2026, 11)).isEqualTo(LocalDate.of(2026, 11, 12));
        assertThat(ClosureCalendar.inputDeadline(31, 2026, 2)).isEqualTo(LocalDate.of(2026, 2, 28));
        assertThat(ClosureCalendar.inputDeadline(null, 2026, 2)).isNull();
    }

    @Test void deadlineDayItselfIsStillOpen() {
        LocalDate d = LocalDate.of(2026, 11, 12);
        assertThat(ClosureCalendar.inputLock(false, d, d)).isEqualTo("OPEN");
        assertThat(ClosureCalendar.inputLock(false, d, d.plusDays(1))).isEqualTo("DEADLINE_PASSED");
        assertThat(ClosureCalendar.inputLock(false, d, d.minusDays(1))).isEqualTo("OPEN");
    }

    @Test void noDeadlineMeansOpenAndClosedWinsOverEverything() {
        LocalDate today = LocalDate.of(2026, 12, 25);
        assertThat(ClosureCalendar.inputLock(false, null, today)).isEqualTo("OPEN");
        assertThat(ClosureCalendar.inputLock(true, null, today)).isEqualTo("CLOSED");
        assertThat(ClosureCalendar.inputLock(true, LocalDate.of(2026, 11, 1), today)).isEqualTo("CLOSED");
    }
}

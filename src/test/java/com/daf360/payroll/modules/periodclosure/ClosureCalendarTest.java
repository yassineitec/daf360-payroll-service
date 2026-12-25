package com.daf360.payroll.modules.periodclosure;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class ClosureCalendarTest {

    // ── target date ──
    @Test void ruleDayInTheMonth() {
        assertThat(ClosureCalendar.targetDate(25, null, 2026, 11)).isEqualTo(LocalDate.of(2026, 11, 25));
    }
    @Test void ruleDayClampedToShortMonths() {
        assertThat(ClosureCalendar.targetDate(31, null, 2026, 11)).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(ClosureCalendar.targetDate(31, null, 2026, 2)).isEqualTo(LocalDate.of(2026, 2, 28));
        assertThat(ClosureCalendar.targetDate(30, null, 2028, 2)).isEqualTo(LocalDate.of(2028, 2, 29));
    }
    @Test void overrideWinsOverRule() {
        LocalDate own = LocalDate.of(2026, 12, 18);
        assertThat(ClosureCalendar.targetDate(25, own, 2026, 12)).isEqualTo(own);
    }
    @Test void noRuleNoOverrideNoDate() {
        assertThat(ClosureCalendar.targetDate(null, null, 2026, 11)).isNull();
    }
    @Test void sourceOfTheDate() {
        assertThat(ClosureCalendar.targetSource(25, LocalDate.of(2026, 12, 18))).isEqualTo("OVERRIDE");
        assertThat(ClosureCalendar.targetSource(25, null)).isEqualTo("RULE");
        assertThat(ClosureCalendar.targetSource(null, null)).isEqualTo("NONE");
    }

    // ── auto-close date ──
    @Test void autoCloseDateIsTargetPlusDelay() {
        assertThat(ClosureCalendar.autoCloseDate(LocalDate.of(2026, 11, 25), 5, false))
            .isEqualTo(LocalDate.of(2026, 11, 30));
    }
    @Test void noAutoCloseDateWhenMissingOrSuspended() {
        assertThat(ClosureCalendar.autoCloseDate(null, 5, false)).isNull();
        assertThat(ClosureCalendar.autoCloseDate(LocalDate.of(2026, 11, 25), null, false)).isNull();
        assertThat(ClosureCalendar.autoCloseDate(LocalDate.of(2026, 11, 25), 5, true)).isNull();
    }

    // ── state ──
    private static final LocalDate T = LocalDate.of(2026, 11, 25);
    @Test void closedWins() {
        assertThat(ClosureCalendar.state(true, T, 0, T.plusDays(10))).isEqualTo("CLOSED");
    }
    @Test void overdueWithAndWithoutResults() {
        assertThat(ClosureCalendar.state(false, T, 3, T.plusDays(1))).isEqualTo("OVERDUE");
        assertThat(ClosureCalendar.state(false, T, 0, T.plusDays(1))).isEqualTo("OVERDUE_NOT_CALCULATED");
    }
    @Test void dueSoonFromThreeDaysBeforeUpToTheDay() {
        assertThat(ClosureCalendar.state(false, T, 0, T.minusDays(3))).isEqualTo("DUE_SOON");
        assertThat(ClosureCalendar.state(false, T, 0, T)).isEqualTo("DUE_SOON");
        assertThat(ClosureCalendar.state(false, T, 0, T.minusDays(4))).isEqualTo("OPEN");
    }
    @Test void openWithoutTarget() {
        assertThat(ClosureCalendar.state(false, null, 0, T)).isEqualTo("OPEN");
    }

    // ── auto-close eligibility (rule 7) ──
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);

    @Test void eligibleWhenEverythingHolds() {
        assertThat(ClosureCalendar.autoCloseDue(false, T, 5, false, 12, NOV, DEC_1)).isTrue();
    }
    @Test void notEligibleOnTheAutoCloseDayItself() {
        assertThat(ClosureCalendar.autoCloseDue(false, T, 5, false, 12, NOV, LocalDate.of(2026, 11, 30))).isFalse();
    }
    @Test void eachMissingConditionBlocks() {
        assertThat(ClosureCalendar.autoCloseDue(true,  T,    5,    false, 12, NOV, DEC_1)).as("already closed").isFalse();
        assertThat(ClosureCalendar.autoCloseDue(false, null, 5,    false, 12, NOV, DEC_1)).as("no target").isFalse();
        assertThat(ClosureCalendar.autoCloseDue(false, T,    null, false, 12, NOV, DEC_1)).as("no delay").isFalse();
        assertThat(ClosureCalendar.autoCloseDue(false, T,    5,    true,  12, NOV, DEC_1)).as("suspended").isFalse();
        assertThat(ClosureCalendar.autoCloseDue(false, T,    5,    false, 0,  NOV, DEC_1)).as("no results").isFalse();
    }
    @Test void neverAFutureMonth() {
        LocalDate target = LocalDate.of(2027, 1, 2);
        assertThat(ClosureCalendar.autoCloseDue(false, target, 0, false, 5, YearMonth.of(2027, 1), LocalDate.of(2026, 12, 31)))
            .isFalse();
    }
}

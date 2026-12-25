package com.daf360.payroll.modules.periodclosure;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * Pure rules of the monthly payroll closing (spec §3) — no Spring, no repository, so every
 * case is unit-tested on its own.
 */
public final class ClosureCalendar {

    /** A month is « bientôt » this many days before its target date (inclusive). */
    static final int DUE_SOON_DAYS = 3;

    private ClosureCalendar() {}

    /** Rule 1: the month's own date, else the country's day in that month (clamped), else none. */
    public static LocalDate targetDate(Integer closingDay, LocalDate override, int year, int month) {
        if (override != null) return override;
        if (closingDay == null) return null;
        YearMonth ym = YearMonth.of(year, month);
        return ym.atDay(Math.min(closingDay, ym.lengthOfMonth()));
    }

    public static String targetSource(Integer closingDay, LocalDate override) {
        if (override != null) return "OVERRIDE";
        return closingDay != null ? "RULE" : "NONE";
    }

    /** Rule 2: target + delay; none without a target, a delay, or when suspended. */
    public static LocalDate autoCloseDate(LocalDate target, Integer delayDays, boolean suspended) {
        if (target == null || delayDays == null || suspended) return null;
        return target.plusDays(delayDays);
    }

    /** Rule 9: CLOSED, OVERDUE_NOT_CALCULATED, OVERDUE, DUE_SOON, OPEN — first match wins. */
    public static String state(boolean closed, LocalDate target, long resultCount, LocalDate today) {
        if (closed) return "CLOSED";
        if (target != null && today.isAfter(target)) {
            return resultCount == 0 ? "OVERDUE_NOT_CALCULATED" : "OVERDUE";
        }
        if (target != null && !today.isBefore(target.minusDays(DUE_SOON_DAYS))) return "DUE_SOON";
        return "OPEN";
    }

    /** Rule 7: every condition must hold; the close happens the day AFTER target + delay. */
    public static boolean autoCloseDue(boolean closed, LocalDate target, Integer delayDays, boolean suspended,
                                       long resultCount, YearMonth month, LocalDate today) {
        if (closed || target == null || delayDays == null || suspended || resultCount <= 0) return false;
        if (month.isAfter(YearMonth.from(today))) return false;
        return today.isAfter(target.plusDays(delayDays));
    }

    // ── Input deadline (steps 2-3, §1.1) ──

    /** The payroll month a calendar date belongs to for a country whose pay period starts on {@code startDay}. */
    public static YearMonth payrollMonthOf(LocalDate d, int startDay) {
        YearMonth ym = YearMonth.from(d);
        return startDay > 1 && d.getDayOfMonth() >= startDay ? ym.plusMonths(1) : ym;
    }

    /** Last day inputs of the month are accepted (clamped to the month's end); null = no deadline. */
    public static LocalDate inputDeadline(Integer day, int year, int month) {
        if (day == null) return null;
        YearMonth ym = YearMonth.of(year, month);
        return ym.atDay(Math.min(day, ym.lengthOfMonth()));
    }

    /** CLOSED beats DEADLINE_PASSED beats OPEN; the deadline day itself is still open. */
    public static String inputLock(boolean closed, LocalDate deadline, LocalDate today) {
        if (closed) return "CLOSED";
        if (deadline != null && today.isAfter(deadline)) return "DEADLINE_PASSED";
        return "OPEN";
    }
}

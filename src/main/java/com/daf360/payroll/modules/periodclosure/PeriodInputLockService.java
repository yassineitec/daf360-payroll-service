package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Input lock of a payroll month (steps 2-3, spec §1): CLOSED once the month is closed,
 * DEADLINE_PASSED after the country's input deadline, else OPEN. Violations are
 * IllegalStateException → 409 (GlobalExceptionHandler).
 */
@Service
public class PeriodInputLockService {

    static final String OPEN = "OPEN";
    static final String DEADLINE_PASSED = "DEADLINE_PASSED";
    static final String CLOSED = "CLOSED";
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final PayrollPeriodClosureRepository closures;
    private final PayrollPeriodSettingRepository settings;
    private final Clock clock;

    public PeriodInputLockService(PayrollPeriodClosureRepository closures,
                                  PayrollPeriodSettingRepository settings, Clock clock) {
        this.closures = closures;
        this.settings = settings;
        this.clock = clock;
    }

    public record MonthLock(int year, int month, String lock, LocalDate deadline, boolean closed) {}

    public record LockCheck(Long paysId, List<MonthLock> months, boolean locked, MonthLock lockedMonth, String message) {}

    @Transactional(readOnly = true)
    public MonthLock lockFor(Long paysId, YearMonth ym) {
        return lockFor(paysId, ym, setting(paysId), LocalDate.now(clock));
    }

    /** Distinct payroll months touched by [from, to] (inclusive), in order. */
    @Transactional(readOnly = true)
    public List<YearMonth> monthsTouched(Long paysId, LocalDate from, LocalDate to) {
        return monthsTouched(startDay(setting(paysId)), from, to);
    }

    @Transactional(readOnly = true)
    public LockCheck check(Long paysId, LocalDate from, LocalDate to) {
        if (paysId == null) return new LockCheck(null, List.of(), false, null, null);
        PayrollPeriodSetting s = setting(paysId);
        LocalDate today = LocalDate.now(clock);
        List<MonthLock> months = new ArrayList<>();
        for (YearMonth ym : monthsTouched(startDay(s), from, to)) months.add(lockFor(paysId, ym, s, today));
        MonthLock first = months.stream().filter(m -> CLOSED.equals(m.lock())).findFirst()
                .orElseGet(() -> months.stream().filter(m -> DEADLINE_PASSED.equals(m.lock())).findFirst().orElse(null));
        return new LockCheck(paysId, months, first != null, first, first != null ? message(first) : null);
    }

    /**
     * Refuses an input on month {@code ym}. {@code bypass} (permission PAYROLL_BYPASS_INPUT_DEADLINE)
     * forgives DEADLINE_PASSED only — a closed month must be reopened.
     */
    @Transactional(readOnly = true)
    public void requireInputsOpen(Long paysId, YearMonth ym, boolean bypass) {
        if (paysId == null) return;
        MonthLock l = lockFor(paysId, ym);
        if (CLOSED.equals(l.lock()) || (DEADLINE_PASSED.equals(l.lock()) && !bypass)) {
            throw new IllegalStateException(message(l));
        }
    }

    /**
     * Refuses only a CLOSED month. For records that are not pay inputs (e.g. marking an
     * instalment as deducted): they stay possible after the input deadline, never on a closed month.
     */
    @Transactional(readOnly = true)
    public void requireNotClosed(Long paysId, YearMonth ym) {
        if (paysId == null) return;
        MonthLock l = lockFor(paysId, ym);
        if (CLOSED.equals(l.lock())) throw new IllegalStateException(message(l));
    }

    /** True when inputs of {@code ym} are refused to a caller without bypass. */
    @Transactional(readOnly = true)
    public boolean isLocked(Long paysId, YearMonth ym) {
        return paysId != null && !OPEN.equals(lockFor(paysId, ym).lock());
    }

    // ── internals ──

    private PayrollPeriodSetting setting(Long paysId) {
        return paysId == null ? null : settings.findById(paysId).orElse(null);
    }

    private static int startDay(PayrollPeriodSetting s) {
        return s != null && s.getPeriodStartDay() != null ? s.getPeriodStartDay() : 1;
    }

    private static List<YearMonth> monthsTouched(int startDay, LocalDate from, LocalDate to) {
        YearMonth a = ClosureCalendar.payrollMonthOf(from, startDay);
        YearMonth b = ClosureCalendar.payrollMonthOf(to, startDay);
        List<YearMonth> out = new ArrayList<>();
        for (YearMonth m = a; !m.isAfter(b); m = m.plusMonths(1)) out.add(m);
        return out;
    }

    private MonthLock lockFor(Long paysId, YearMonth ym, PayrollPeriodSetting s, LocalDate today) {
        boolean closed = paysId != null && closures
                .findByPaysIdAndPeriodYearAndPeriodMonth(paysId, ym.getYear(), ym.getMonthValue())
                .map(PayrollPeriodClosure::isClosed).orElse(false);
        LocalDate deadline = ClosureCalendar.inputDeadline(
                s != null ? s.getInputDeadlineDay() : null, ym.getYear(), ym.getMonthValue());
        return new MonthLock(ym.getYear(), ym.getMonthValue(), ClosureCalendar.inputLock(closed, deadline, today),
                deadline, closed);
    }

    static String message(MonthLock l) {
        String mmYyyy = String.format("%02d/%d", l.month(), l.year());
        if (CLOSED.equals(l.lock())) {
            return "Saisie verrouillée : la paie de " + mmYyyy + " est clôturée — demandez sa réouverture.";
        }
        return "Saisie verrouillée pour la paie de " + mmYyyy + " : date limite du "
                + l.deadline().format(DMY) + " dépassée.";
    }
}

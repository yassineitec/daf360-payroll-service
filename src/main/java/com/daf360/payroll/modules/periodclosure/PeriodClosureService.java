package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import com.daf360.payroll.modules.payroll.repository.PayrollResultRepository;
import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

/**
 * Monthly payroll closing (V46, spec §3): per country and month, OPEN or CLOSED. A CLOSED
 * month refuses the payroll run; reopening needs a reason and suspends the automatic close.
 * Errors follow GlobalExceptionHandler: IllegalArgumentException → 400, IllegalStateException → 409.
 */
@Service
public class PeriodClosureService {

    static final int REASON_MIN = 10;
    static final int REASON_MAX = 500;
    /** How far back the nightly job looks for months to close. */
    static final int AUTO_CLOSE_LOOKBACK_MONTHS = 12;

    private final PayrollPeriodClosureRepository closures;
    private final PayrollPeriodClosureEventRepository events;
    private final PayrollPeriodSettingRepository settings;
    private final PayrollResultRepository results;
    private final UsersRefRepository users;
    private final Clock clock;
    private final ClosureRowCreator rowCreator;

    public PeriodClosureService(PayrollPeriodClosureRepository closures,
                                PayrollPeriodClosureEventRepository events,
                                PayrollPeriodSettingRepository settings,
                                PayrollResultRepository results,
                                UsersRefRepository users,
                                Clock clock,
                                ClosureRowCreator rowCreator) {
        this.rowCreator = rowCreator;
        this.closures = closures;
        this.events = events;
        this.settings = settings;
        this.results = results;
        this.users = users;
        this.clock = clock;
    }

    // ── Read ──────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<MonthView> year(Long paysId, int year) {
        requirePays(paysId);
        requireYear(year);
        Rule rule = rule(paysId);
        Map<Integer, Long> counts = resultCounts(paysId, year);
        Map<Integer, PayrollPeriodClosure> rows = new HashMap<>();
        closures.findByPaysIdAndPeriodYear(paysId, year).forEach(c -> rows.put(c.getPeriodMonth(), c));
        LocalDate today = LocalDate.now(clock);
        List<MonthView> out = new ArrayList<>(12);
        for (int m = 1; m <= 12; m++) {
            out.add(view(year, m, rows.get(m), rule, counts.getOrDefault(m, 0L), today));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<EventView> events(Long paysId, int year, int month) {
        requirePeriod(paysId, year, month);
        return closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .map(c -> events.findByClosureIdOrderByCreatedAtDescIdDesc(c.getId()).stream()
                        .map(e -> new EventView(e.getId(), e.getEventType(), e.getReason(), e.getOldDate(),
                                e.getNewDate(), e.getActorId(), userName(e.getActorId()), e.getCreatedAt()))
                        .toList())
                .orElse(List.of());
    }

    @Transactional(readOnly = true)
    public boolean isClosed(Long paysId, int year, int month) {
        if (paysId == null) return false;
        return closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .map(PayrollPeriodClosure::isClosed).orElse(false);
    }

    /** Rule 4 — called by PayrollOrchestrator.run before anything is computed. */
    @Transactional(readOnly = true)
    public void requireOpenForRun(Long paysId, int year, int month) {
        if (isClosed(paysId, year, month)) {
            throw new IllegalStateException(String.format(
                    "Le mois %02d/%d est clôturé — rouvrez-le pour recalculer.", month, year));
        }
    }

    // ── Write ─────────────────────────────────────────────────────────────────────────────

    /** Rule 3 — manual close. */
    @Transactional
    public MonthView close(Long paysId, int year, int month, boolean confirmNoResults, Long caller) {
        requirePeriod(paysId, year, month);
        LocalDate today = LocalDate.now(clock);
        if (YearMonth.of(year, month).isAfter(YearMonth.from(today))) {
            throw new IllegalArgumentException("Impossible de clôturer un mois futur.");
        }
        Optional<PayrollPeriodClosure> existing = closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month);
        if (existing.filter(PayrollPeriodClosure::isClosed).isPresent()) throw alreadyClosed(year, month);
        long count = resultCounts(paysId, year).getOrDefault(month, 0L);
        if (count == 0 && !confirmNoResults) {
            throw new IllegalArgumentException("Ce mois n'a aucun résultat de paie : confirmez la clôture.");
        }
        PayrollPeriodClosure c = existing.orElseGet(() -> createRow(paysId, year, month));
        // A concurrent caller may have closed it between the read and the creation race.
        if (c.isClosed()) throw alreadyClosed(year, month);
        c.setStatus(PayrollPeriodClosure.CLOSED);
        c.setClosedAt(OffsetDateTime.now(clock));
        c.setClosedBy(caller);
        c.setClosedAuto(false);
        c.setAutoCloseSuspended(false);
        c = saveClosure(c);
        saveEvent(PayrollPeriodClosureEvent.of(c.getId(), PayrollPeriodClosureEvent.CLOSED, caller));
        return view(year, month, c, rule(paysId), count, today);
    }

    /** Rules 5 and 6 — reopen with a reason; the automatic close is suspended. */
    @Transactional
    public MonthView reopen(Long paysId, int year, int month, String reason, Long caller) {
        requirePeriod(paysId, year, month);
        String r = reason == null ? "" : reason.trim();
        if (r.length() < REASON_MIN || r.length() > REASON_MAX) {
            throw new IllegalArgumentException("Le motif de réouverture doit faire entre "
                    + REASON_MIN + " et " + REASON_MAX + " caractères.");
        }
        PayrollPeriodClosure c = closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .filter(PayrollPeriodClosure::isClosed)
                .orElseThrow(() -> new IllegalStateException(
                        String.format("Le mois %02d/%d n'est pas clôturé.", month, year)));
        c.setStatus(PayrollPeriodClosure.OPEN);
        c.setClosedAt(null);
        c.setClosedBy(null);
        c.setClosedAuto(false);
        c.setAutoCloseSuspended(true);
        c = saveClosure(c);
        PayrollPeriodClosureEvent e = PayrollPeriodClosureEvent.of(c.getId(), PayrollPeriodClosureEvent.REOPENED, caller);
        e.setReason(r);
        saveEvent(e);
        return view(year, month, c, rule(paysId), resultCounts(paysId, year).getOrDefault(month, 0L),
                LocalDate.now(clock));
    }

    /** Rule 8 — the month's own closing date (null = back to the country rule). */
    @Transactional
    public MonthView setClosingDate(Long paysId, int year, int month, LocalDate date, Long caller) {
        requirePeriod(paysId, year, month);
        Optional<PayrollPeriodClosure> existing = closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month);
        if (existing.isEmpty() && date == null) {
            // Nothing stored and nothing to store: no row, no event.
            return view(year, month, null, rule(paysId), resultCounts(paysId, year).getOrDefault(month, 0L),
                    LocalDate.now(clock));
        }
        PayrollPeriodClosure c = existing.orElseGet(() -> createRow(paysId, year, month));
        if (c.isClosed()) {
            throw new IllegalArgumentException("La date d'un mois clôturé ne peut pas être modifiée.");
        }
        Rule rule = rule(paysId);
        if (Objects.equals(c.getClosingDateOverride(), date)) {
            // Nothing changes: no write, no event.
            return view(year, month, c, rule,
                    resultCounts(paysId, year).getOrDefault(month, 0L), LocalDate.now(clock));
        }
        LocalDate before = ClosureCalendar.targetDate(rule.closingDay(), c.getClosingDateOverride(), year, month);
        c.setClosingDateOverride(date);
        c = saveClosure(c);
        LocalDate after = ClosureCalendar.targetDate(rule.closingDay(), date, year, month);
        PayrollPeriodClosureEvent e = PayrollPeriodClosureEvent.of(c.getId(), PayrollPeriodClosureEvent.DATE_CHANGED, caller);
        e.setOldDate(before);
        e.setNewDate(after);
        saveEvent(e);
        return view(year, month, c, rule, resultCounts(paysId, year).getOrDefault(month, 0L), LocalDate.now(clock));
    }

    /** A month closed by {@link #autoClosePays}; the caller notifies once the transaction is committed. */
    public record AutoClosed(Long paysId, YearMonth month, Long closureId, OffsetDateTime closedAt) {}

    /** Rule 7 for one country — the nightly job calls it once per country. Returns the months closed. */
    @Transactional
    public List<AutoClosed> autoClosePays(Long paysId, LocalDate today) {
        Rule rule = rule(paysId);
        if (rule.autoCloseDelayDays() == null) return List.of();
        Map<Integer, Map<Integer, Long>> countsByYear = new HashMap<>();
        List<AutoClosed> closed = new ArrayList<>();
        YearMonth current = YearMonth.from(today);
        for (int i = 0; i < AUTO_CLOSE_LOOKBACK_MONTHS; i++) {
            YearMonth ym = current.minusMonths(i);
            Optional<PayrollPeriodClosure> row = closures.findByPaysIdAndPeriodYearAndPeriodMonth(
                    paysId, ym.getYear(), ym.getMonthValue());
            boolean isClosed = row.map(PayrollPeriodClosure::isClosed).orElse(false);
            boolean suspended = row.map(PayrollPeriodClosure::isAutoCloseSuspended).orElse(false);
            LocalDate override = row.map(PayrollPeriodClosure::getClosingDateOverride).orElse(null);
            LocalDate target = ClosureCalendar.targetDate(rule.closingDay(), override, ym.getYear(), ym.getMonthValue());
            long count = countsByYear.computeIfAbsent(ym.getYear(), y -> resultCounts(paysId, y))
                    .getOrDefault(ym.getMonthValue(), 0L);
            if (!ClosureCalendar.autoCloseDue(isClosed, target, rule.autoCloseDelayDays(), suspended, count, ym, today)) {
                continue;
            }
            PayrollPeriodClosure c;
            if (row.isPresent()) {
                c = row.get();
            } else {
                Optional<PayrollPeriodClosure> created = createOrReread(paysId, ym.getYear(), ym.getMonthValue());
                if (created.isEmpty()) continue;
                c = created.get();
            }
            OffsetDateTime now = OffsetDateTime.now(clock);
            if (closures.autoCloseIfOpen(c.getId(), now) == 1) {
                saveEvent(PayrollPeriodClosureEvent.of(c.getId(), PayrollPeriodClosureEvent.AUTO_CLOSED, null));
                closed.add(new AutoClosed(paysId, ym, c.getId(), now));
            }
        }
        return closed;
    }

    /**
     * Id of the month's closure row, creating an OPEN row when none exists yet (the reminders
     * need an entity to point at). A concurrent creation is absorbed: the winner's row is used.
     */
    @Transactional
    public Long ensureClosureId(Long paysId, int year, int month) {
        requirePeriod(paysId, year, month);
        Optional<PayrollPeriodClosure> row = closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month);
        if (row.isPresent()) return row.get().getId();
        return createOrReread(paysId, year, month).map(PayrollPeriodClosure::getId)
                .orElseThrow(() -> new IllegalStateException("Impossible de créer la ligne de clôture."));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────────────

    private record Rule(Integer closingDay, Integer autoCloseDelayDays, Integer inputDeadlineDay) {}

    private Rule rule(Long paysId) {
        return settings.findById(paysId)
                .map(s -> new Rule(s.getClosingDay(), s.getAutoCloseDelayDays(), s.getInputDeadlineDay()))
                .orElse(new Rule(null, null, null));
    }

    private Map<Integer, Long> resultCounts(Long paysId, int year) {
        Map<Integer, Long> out = new HashMap<>();
        for (Object[] row : results.countEmployeesByMonth(paysId, year)) {
            out.put(((Number) row[0]).intValue(), ((Number) row[1]).longValue());
        }
        return out;
    }

    private MonthView view(int year, int month, PayrollPeriodClosure c, Rule rule, long count, LocalDate today) {
        LocalDate override = c != null ? c.getClosingDateOverride() : null;
        boolean closed = c != null && c.isClosed();
        boolean suspended = c != null && c.isAutoCloseSuspended();
        LocalDate target = ClosureCalendar.targetDate(rule.closingDay(), override, year, month);
        Long closedBy = c != null ? c.getClosedBy() : null;
        LocalDate inputDeadline = ClosureCalendar.inputDeadline(rule.inputDeadlineDay(), year, month);
        return new MonthView(
                month, target, ClosureCalendar.targetSource(rule.closingDay(), override),
                closed ? null : ClosureCalendar.autoCloseDate(target, rule.autoCloseDelayDays(), suspended),
                closed ? PayrollPeriodClosure.CLOSED : PayrollPeriodClosure.OPEN,
                ClosureCalendar.state(closed, target, count, today),
                c != null ? c.getClosedAt() : null, closedBy, userName(closedBy),
                c != null && c.isClosedAuto(), suspended, count,
                inputDeadline, ClosureCalendar.inputLock(closed, inputDeadline, today));
    }

    private static IllegalStateException alreadyClosed(int year, int month) {
        return new IllegalStateException(String.format("Le mois %02d/%d est déjà clôturé.", month, year));
    }

    private PayrollPeriodClosure createRow(Long paysId, int year, int month) {
        return createOrReread(paysId, year, month)
                .orElseThrow(() -> new IllegalStateException("Impossible de créer la ligne de clôture."));
    }

    /**
     * Creates the OPEN row in its own transaction ({@link ClosureRowCreator}); when a concurrent
     * creator won the unique constraint, returns the row it created. The failed insert only rolled
     * back the inner transaction, so this re-read runs in a healthy one.
     */
    private Optional<PayrollPeriodClosure> createOrReread(Long paysId, int year, int month) {
        try {
            rowCreator.createOpen(paysId, year, month);
        } catch (DataIntegrityViolationException race) {
            // Someone created the row meanwhile: fall through and use theirs.
        }
        return closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month);
    }

    /** New rows are flushed so a unique-constraint race surfaces here and becomes a 409. */
    private PayrollPeriodClosure saveClosure(PayrollPeriodClosure c) {
        if (c.getId() != null) return closures.save(c);
        try {
            return closures.saveAndFlush(c);
        } catch (DataIntegrityViolationException race) {
            throw new IllegalStateException("Ce mois vient d'être modifié par quelqu'un d'autre — rechargez la page.");
        }
    }

    private void saveEvent(PayrollPeriodClosureEvent e) {
        e.setCreatedAt(OffsetDateTime.now(clock));
        events.save(e);
    }

    private String userName(Long id) {
        return id == null ? null : users.findById(id).map(UsersRef::getFullName).orElse(null);
    }

    private static void requirePays(Long paysId) {
        if (paysId == null || paysId <= 0) throw new IllegalArgumentException("Pays obligatoire.");
    }

    private static void requireYear(int year) {
        if (year < 2000 || year > 2100) throw new IllegalArgumentException("Année invalide.");
    }

    private static void requirePeriod(Long paysId, int year, int month) {
        requirePays(paysId);
        requireYear(year);
        if (month < 1 || month > 12) throw new IllegalArgumentException("Mois invalide (1 à 12).");
    }

    // ── Views ─────────────────────────────────────────────────────────────────────────────

    public record MonthView(
            int month,
            LocalDate targetDate,
            /** OVERRIDE, RULE or NONE. */
            String targetDateSource,
            LocalDate autoCloseDate,
            String status,
            /** CLOSED, OVERDUE_NOT_CALCULATED, OVERDUE, DUE_SOON or OPEN. */
            String state,
            OffsetDateTime closedAt,
            Long closedBy,
            String closedByName,
            boolean closedAuto,
            boolean autoCloseSuspended,
            long resultCount,
            /** Last day inputs of the month are accepted; null = no deadline. */
            LocalDate inputDeadline,
            /** OPEN, DEADLINE_PASSED or CLOSED. */
            String inputLock
    ) {}

    public record EventView(Long id, String eventType, String reason, LocalDate oldDate, LocalDate newDate,
                            Long actorId, String actorName, OffsetDateTime createdAt) {}
}

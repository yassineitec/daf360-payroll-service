package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Daily closing reminders (steps 2-3, spec §3): for every country with a closing day, each OPEN
 * month of the last 12 whose target date is {@code reminder-days} away (default 5, 2, 0) triggers
 * one PAYROLL_CLOSING_REMINDER to the holders of PAYROLL_CLOSE_PERIOD. At most one per
 * (country, month, day); a failed send leaves no ledger row, so the next run retries.
 * Disabled with app.period-closure.reminders-enabled=false.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.period-closure.reminders-enabled", havingValue = "true", matchIfMissing = true)
public class PeriodReminderJob {

    static final String EVENT = "PAYROLL_CLOSING_REMINDER";
    static final int LOOKBACK_MONTHS = 12;
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final PayrollPeriodSettingRepository settings;
    private final PeriodClosureService service;
    private final PayrollPeriodNotificationRepository ledger;
    private final PeriodNotificationClient client;
    private final Clock clock;
    private final Set<Integer> reminderDays;

    public PeriodReminderJob(PayrollPeriodSettingRepository settings, PeriodClosureService service,
                             PayrollPeriodNotificationRepository ledger, PeriodNotificationClient client,
                             Clock clock,
                             @Value("${app.period-closure.reminder-days:5,2,0}") String reminderDays) {
        this.settings = settings;
        this.service = service;
        this.ledger = ledger;
        this.client = client;
        this.clock = clock;
        this.reminderDays = parseDays(reminderDays);
    }

    @Scheduled(cron = "${app.period-closure.reminder-cron:0 0 7 * * *}", zone = "${app.period-closure.zone:Africa/Tunis}")
    public void daily() {
        int sent = runOnce();
        if (sent > 0) log.info("Rappels de clôture de paie : {} envoyé(s).", sent);
    }

    /** One pass; returns the number of reminders sent. */
    int runOnce() {
        LocalDate today = LocalDate.now(clock);
        int sent = 0;
        for (PayrollPeriodSetting s : settings.findAll()) {
            if (s.getClosingDay() == null) continue;
            try {
                sent += remindPays(s.getPaysId(), today);
            } catch (RuntimeException e) {
                log.warn("Rappels de clôture impossibles pour le pays {} : {}", s.getPaysId(), e.getMessage());
            }
        }
        return sent;
    }

    private int remindPays(Long paysId, LocalDate today) {
        Map<Integer, List<PeriodClosureService.MonthView>> byYear = new HashMap<>();
        YearMonth current = YearMonth.from(today);
        int sent = 0;
        for (int i = 0; i < LOOKBACK_MONTHS; i++) {
            YearMonth ym = current.minusMonths(i);
            PeriodClosureService.MonthView v = byYear
                    .computeIfAbsent(ym.getYear(), y -> service.year(paysId, y)).get(ym.getMonthValue() - 1);
            if (!PayrollPeriodClosure.OPEN.equals(v.status()) || v.targetDate() == null) continue;
            long daysLeft = ChronoUnit.DAYS.between(today, v.targetDate());
            if (daysLeft < 0 || !reminderDays.contains((int) daysLeft)) continue;
            if (ledger.existsByPaysIdAndPeriodYearAndPeriodMonthAndKindAndSentOn(
                    paysId, ym.getYear(), ym.getMonthValue(), PayrollPeriodNotification.REMINDER, today)) continue;
            Long closureId = service.ensureClosureId(paysId, ym.getYear(), ym.getMonthValue());
            Map<String, String> vars = new LinkedHashMap<>();
            vars.put("month", String.format("%02d/%d", ym.getMonthValue(), ym.getYear()));
            vars.put("targetDate", v.targetDate().format(DMY));
            vars.put("daysLeft", String.valueOf(daysLeft));
            vars.put("daysLabel", daysLabel(daysLeft));
            vars.put("state", v.state());
            vars.put("resultCount", String.valueOf(v.resultCount()));
            if (client.notify(EVENT, paysId, closureId, vars)) {
                record(paysId, ym, PayrollPeriodNotification.REMINDER, today);
                sent++;
            }
        }
        return sent;
    }

    private void record(Long paysId, YearMonth ym, String kind, LocalDate today) {
        try {
            ledger.save(PayrollPeriodNotification.of(paysId, ym.getYear(), ym.getMonthValue(), kind, today));
        } catch (DataIntegrityViolationException alreadyThere) {
            // A concurrent run recorded it first: nothing to do.
        }
    }

    static String daysLabel(long daysLeft) {
        if (daysLeft <= 0) return "aujourd'hui";
        return daysLeft == 1 ? "dans 1 jour" : "dans " + daysLeft + " jours";
    }

    static Set<Integer> parseDays(String csv) {
        Set<Integer> out = new TreeSet<>();
        for (String p : (csv == null ? "" : csv).split(",")) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            try {
                int d = Integer.parseInt(t);
                if (d >= 0) out.add(d);
            } catch (NumberFormatException e) {
                log.warn("app.period-closure.reminder-days : valeur ignorée « {} »", t);
            }
        }
        return out;
    }
}

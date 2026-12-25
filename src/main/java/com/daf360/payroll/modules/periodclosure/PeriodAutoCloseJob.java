package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Nightly automatic close (spec §5): for every country with an auto-close delay, closes the
 * months that are due (rule 7). Re-running is harmless (conditional UPDATE in the service).
 * Disabled with app.period-closure.auto-enabled=false.
 * <p>
 * A failed AUTO_CLOSED notice is logged and <b>not retried</b>: the close is already committed and
 * the ledger row is only written once the notice went out, but the month is no longer due, so the
 * next pass never reaches it again.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.period-closure.auto-enabled", havingValue = "true", matchIfMissing = true)
public class PeriodAutoCloseJob {

    static final String EVENT = "PAYROLL_PERIOD_AUTO_CLOSED";
    private static final DateTimeFormatter CLOSED_AT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final PayrollPeriodSettingRepository settings;
    private final PeriodClosureService service;
    private final PeriodNotificationClient notifications;
    private final PayrollPeriodNotificationRepository ledger;
    private final Clock clock;

    public PeriodAutoCloseJob(PayrollPeriodSettingRepository settings, PeriodClosureService service,
                              PeriodNotificationClient notifications, PayrollPeriodNotificationRepository ledger,
                              Clock clock) {
        this.settings = settings;
        this.service = service;
        this.notifications = notifications;
        this.ledger = ledger;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.period-closure.cron:0 0 1 * * *}", zone = "${app.period-closure.zone:Africa/Tunis}")
    public void nightly() {
        int closed = runOnce();
        if (closed > 0) log.info("Clôture automatique de la paie : {} mois clôturé(s).", closed);
    }

    /** One pass; returns the number of months closed. */
    int runOnce() {
        LocalDate today = LocalDate.now(clock);
        int closed = 0;
        for (PayrollPeriodSetting s : settings.findAll()) {
            if (s.getAutoCloseDelayDays() == null) continue;
            try {
                for (PeriodClosureService.AutoClosed c : service.autoClosePays(s.getPaysId(), today)) {
                    closed++;
                    // After the service's transaction has committed: a failed notice never undoes a close.
                    notifyClosed(c, today);
                }
            } catch (RuntimeException e) {
                log.warn("Clôture automatique impossible pour le pays {} : {}", s.getPaysId(), e.getMessage());
            }
        }
        return closed;
    }

    private void notifyClosed(PeriodClosureService.AutoClosed c, LocalDate today) {
        try {
            Map<String, String> vars = Map.of(
                    "month", String.format("%02d/%d", c.month().getMonthValue(), c.month().getYear()),
                    "closedAt", c.closedAt().atZoneSameInstant(clock.getZone()).format(CLOSED_AT));
            if (notifications.notify(EVENT, c.paysId(), c.closureId(), vars)) {
                ledger.save(PayrollPeriodNotification.of(c.paysId(), c.month().getYear(), c.month().getMonthValue(),
                        PayrollPeriodNotification.AUTO_CLOSED, today));
            }
        } catch (RuntimeException e) {
            log.warn("Avis de clôture automatique non envoyé (pays {}, {}) : {}", c.paysId(), c.month(), e.getMessage());
        }
    }
}

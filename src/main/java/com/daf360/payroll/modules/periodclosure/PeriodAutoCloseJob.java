package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;

/**
 * Nightly automatic close (spec §5): for every country with an auto-close delay, closes the
 * months that are due (rule 7). Re-running is harmless (conditional UPDATE in the service).
 * Disabled with app.period-closure.auto-enabled=false.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.period-closure.auto-enabled", havingValue = "true", matchIfMissing = true)
public class PeriodAutoCloseJob {

    private final PayrollPeriodSettingRepository settings;
    private final PeriodClosureService service;
    private final Clock clock;

    public PeriodAutoCloseJob(PayrollPeriodSettingRepository settings, PeriodClosureService service, Clock clock) {
        this.settings = settings;
        this.service = service;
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
                closed += service.autoClosePays(s.getPaysId(), today);
            } catch (RuntimeException e) {
                log.warn("Clôture automatique impossible pour le pays {} : {}", s.getPaysId(), e.getMessage());
            }
        }
        return closed;
    }
}

package com.daf360.payroll.modules.payroll.orchestrator;

import com.daf360.payroll.modules.payroll.entity.PayrollCountry;
import com.daf360.payroll.modules.payroll.entity.PayrollForexSnapshot;
import com.daf360.payroll.modules.payroll.repository.PayrollCountryRepository;
import com.daf360.payroll.modules.payroll.repository.PayrollForexSnapshotRepository;
import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService;
import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService.RateKind;
import org.springframework.stereotype.Service;

import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Persists, for each payroll result, the immutable exchange rates it was read with — for audit.
 *
 * <p>Depuis le 2026-12-08 : taux mensuels de la finance au mois de paie (taux moyen, {@link
 * PayrollMonthlyFxService}), devise locale → EUR, USD et CHF — comme les pages finance. Plus
 * d'appel aux URL forex_api_sources de payroll_countries (gardées en base, plus lues).
 */
@Service
public class ForexSnapshotService {

    static final List<String> TARGETS = List.of("EUR", "USD", "CHF");

    private final PayrollCountryRepository countryRepo;
    private final PayrollForexSnapshotRepository snapshotRepo;
    private final PayrollMonthlyFxService monthlyFx;

    public ForexSnapshotService(PayrollCountryRepository countryRepo,
                                PayrollForexSnapshotRepository snapshotRepo,
                                PayrollMonthlyFxService monthlyFx) {
        this.countryRepo = countryRepo;
        this.snapshotRepo = snapshotRepo;
        this.monthlyFx = monthlyFx;
    }

    /** Au mois en cours. */
    public List<PayrollForexSnapshot> fetchAndPersist(Long payrollResultId, Long paysId) {
        return fetchAndPersist(payrollResultId, paysId, null);
    }

    /**
     * @param month mois de paie du résultat (nul = mois en cours)
     * @return the saved snapshots (empty if the country has no currency, or no monthly rate)
     */
    public List<PayrollForexSnapshot> fetchAndPersist(Long payrollResultId, Long paysId, YearMonth month) {
        String local = countryRepo.findByPaysIdAndActiveTrue(paysId)
                .map(PayrollCountry::getCurrencyCode)
                .filter(c -> c != null && !c.isBlank())
                .map(c -> c.trim().toUpperCase())
                .orElse(null);
        if (local == null) return List.of();
        YearMonth ym = month != null ? month : monthlyFx.currentMonth();

        List<PayrollForexSnapshot> saved = new ArrayList<>();
        for (String target : TARGETS) {
            if (target.equals(local)) continue;
            Optional<PayrollMonthlyFxService.Rate> rate = monthlyFx.rate(local, target, ym, RateKind.AVG);
            if (rate.isEmpty() || rate.get().value().signum() <= 0) continue;
            PayrollForexSnapshot snap = new PayrollForexSnapshot();
            snap.setPayrollResultId(payrollResultId);
            snap.setFromCurrency(local);
            snap.setToCurrency(target);
            snap.setRate(rate.get().value().setScale(8, RoundingMode.HALF_UP));
            snap.setSourceName(PayrollMonthlyFxService.SOURCE + " " + ym
                    + (rate.get().approximate() ? " (≈ provisoire)" : ""));
            snap.setSourceHttpCode(200);
            snap.setFetchedAt(OffsetDateTime.now());
            saved.add(snapshotRepo.save(snap));
        }
        return saved;
    }

}

package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.engine.FxSnapshotService;
import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService;
import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService.RateKind;
import com.daf360.payroll.modules.simulation.dto.CohortAggregateResponse.CohortFx;
import com.daf360.payroll.modules.simulation.dto.CohortAggregateResponse.CohortMessage;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The one FX resolution used by the cohort (A6 / DEC7): 1 unit of the country's payroll
 * currency = ? EUR and ? CHF.
 *
 * <p>Depuis le 2026-12-08 : taux mensuels de la finance au mois demandé (mois en cours par
 * défaut), via {@link PayrollMonthlyFxService} — CHF composé par l'EUR. payroll_fx_rates,
 * payroll_countries et app.fx-rates ne fournissent plus de taux. Un taux provisoire (≈) est
 * utilisé et signalé par un message FX_APPROXIMATE_*.
 *
 * <p>A rate of exactly 1 between two different currencies is never trusted: it is skipped, and
 * the converted amount is {@code null} with a message — never a silent 1.0.
 */
@Component
public class CohortFxResolver {

    public static final String SRC_IDENTITY = "IDENTITY";
    public static final String SRC_MONTHLY = "pl_monthly_exchange_rates";

    private final FxSnapshotService fxSnapshotService;
    private final PayrollMonthlyFxService monthlyFx;

    public CohortFxResolver(FxSnapshotService fxSnapshotService, PayrollMonthlyFxService monthlyFx) {
        this.fxSnapshotService = fxSnapshotService;
        this.monthlyFx = monthlyFx;
    }

    /** Rates plus the messages explaining any missing one. */
    public record Resolution(CohortFx fx, List<CohortMessage> messages) {

        public BigDecimal toEur(BigDecimal local) {
            return local == null || fx.eurRate() == null ? null : local.multiply(fx.eurRate()).setScale(4, RoundingMode.HALF_UP);
        }

        public BigDecimal toChf(BigDecimal local) {
            return local == null || fx.chfRate() == null ? null : local.multiply(fx.chfRate()).setScale(4, RoundingMode.HALF_UP);
        }

        public String summary() {
            return "EUR: " + (fx.eurRate() == null ? "indisponible" : fx.eurSource())
                    + " ; CHF: " + (fx.chfRate() == null ? "indisponible" : fx.chfSource());
        }
    }

    private record Rate(BigDecimal value, String source) {}

    public Resolution resolve(Long paysId) {
        return resolve(paysId, null);
    }

    /** @param month mois des taux ; nul = mois en cours */
    public Resolution resolve(Long paysId, YearMonth month) {
        String local = fxSnapshotService.localCurrency(paysId);
        List<CohortMessage> messages = new ArrayList<>();
        if (local == null || local.isBlank()) {
            messages.add(CohortMessage.warn("FX_NO_CURRENCY",
                    "La devise de paie de ce pays n'est pas configurée : aucune conversion EUR / CHF."));
            return new Resolution(new CohortFx(null, null, null, null, null, null), messages);
        }
        String cur = local.toUpperCase();
        YearMonth ym = month != null ? month : monthlyFx.currentMonth();

        Rate eur = pick(cur, "EUR", ym, messages);
        Rate chf = pick(cur, "CHF", ym, messages);

        OffsetDateTime syncedAt = (SRC_MONTHLY.equals(eur.source()) || SRC_MONTHLY.equals(chf.source()))
                ? monthlyFx.syncedAt(cur, ym).map(t -> t.atOffset(ZoneOffset.UTC)).orElse(null)
                : null;
        return new Resolution(new CohortFx(cur, eur.value(), eur.source(), chf.value(), chf.source(), syncedAt),
                messages);
    }

    private Rate pick(String local, String target, YearMonth ym, List<CohortMessage> messages) {
        if (local.equals(target)) return new Rate(BigDecimal.ONE, SRC_IDENTITY);
        Optional<PayrollMonthlyFxService.Rate> r = monthlyFx.rate(local, target, ym, RateKind.AVG);
        boolean rejectedOne = false;
        if (r.isPresent() && r.get().value() != null && r.get().value().signum() > 0) {
            if (r.get().value().compareTo(BigDecimal.ONE) != 0) {
                if (r.get().approximate()) {
                    messages.add(CohortMessage.info("FX_APPROXIMATE_" + target,
                            "Taux " + local + " → " + target + " provisoire (≈) pour " + ym
                                    + " : pas encore confirmé dans Administration → Taux de change."));
                }
                return new Rate(r.get().value(), SRC_MONTHLY);
            }
            rejectedOne = true;
        }
        messages.add(CohortMessage.warn("FX_MISSING_" + target,
                "Aucun taux mensuel " + local + " → " + target + " fiable pour " + ym
                        + (rejectedOne ? " (le taux vaut 1,0, ce qui est impossible entre deux devises différentes)" : "")
                        + " : les montants en " + target + " ne sont pas affichés."));
        return new Rate(null, null);
    }
}

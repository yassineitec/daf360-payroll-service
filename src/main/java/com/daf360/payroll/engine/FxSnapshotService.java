package com.daf360.payroll.engine;

import com.daf360.payroll.config.AppProperties;
import com.daf360.payroll.modules.payroll.entity.PayrollCountry;
import com.daf360.payroll.modules.payroll.repository.PayrollCountryRepository;
import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService;
import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService.RateKind;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.Optional;

/**
 * Devise de paie d'un pays et ses taux vers EUR / USD / CHF.
 *
 * <p>Depuis le 2026-12-08 les taux sont les taux mensuels de la finance, au mois du montant
 * ({@link PayrollMonthlyFxService}, taux moyen) — comme les pages finance. Les champs
 * eur_rate / usd_rate / chf_rate de payroll_countries et le YAML app.fx-rates ne fournissent
 * plus de taux (ils pouvaient être faux ou dans le mauvais sens) ; ils ne servent plus qu'à la
 * devise du pays.
 */
@Service
public class FxSnapshotService {

    private final AppProperties appProperties;
    private final PayrollCountryRepository countryRepo;
    private final PayrollMonthlyFxService monthlyFx;

    public FxSnapshotService(AppProperties appProperties, PayrollCountryRepository countryRepo,
                             PayrollMonthlyFxService monthlyFx) {
        this.appProperties = appProperties;
        this.countryRepo = countryRepo;
        this.monthlyFx = monthlyFx;
    }

    private Optional<PayrollCountry> activeCountry(Long paysId) {
        return countryRepo.findByPaysIdAndActiveTrue(paysId);
    }

    /** ISO code of the local currency (e.g. "TND", "EGP"). DB-configured value wins; falls back
     *  to the static YAML config only when no active payroll_countries row exists for this pays,
     *  or it doesn't have a currency code set. */
    public String localCurrency(Long paysId) {
        return activeCountry(paysId).map(PayrollCountry::getCurrencyCode)
                .filter(s -> s != null && !s.isBlank())
                .orElseGet(() -> Optional.ofNullable(appProperties.getFxRates())
                        .map(m -> m.get(String.valueOf(paysId)))
                        .map(AppProperties.FxRateEntry::getCurrency)
                        .filter(s -> s != null && !s.isBlank())
                        .orElse(null));
    }

    /** EUR pour une unité locale au mois en cours (ex. 1 TND = 0,30 EUR), nul sans taux. */
    public BigDecimal eurRate(Long paysId) {
        return rateTo(paysId, "EUR", null).orElse(null);
    }

    public BigDecimal usdRate(Long paysId) {
        return rateTo(paysId, "USD", null).orElse(null);
    }

    public BigDecimal chfRate(Long paysId) {
        return rateTo(paysId, "CHF", null).orElse(null);
    }

    public BigDecimal convertToEur(BigDecimal localAmount, Long paysId) {
        return multiply(localAmount, eurRate(paysId));
    }

    public BigDecimal convertToUsd(BigDecimal localAmount, Long paysId) {
        return multiply(localAmount, usdRate(paysId));
    }

    public BigDecimal convertToChf(BigDecimal localAmount, Long paysId) {
        return multiply(localAmount, chfRate(paysId));
    }

    /** Immutable snapshot of a pays's currency/rates for one month, resolved once per logical unit
     *  of work (e.g. once per cohort batch, not once per employee) so that every entity produced
     *  by that run is consistent. {@code approximate} = au moins un taux provisoire (≈). */
    public record FxSnapshot(String currency, BigDecimal eur, BigDecimal usd, BigDecimal chf,
                             YearMonth month, boolean approximate) {
        public FxSnapshot(String currency, BigDecimal eur, BigDecimal usd, BigDecimal chf) {
            this(currency, eur, usd, chf, null, false);
        }
    }

    /** Devise et taux du mois en cours. */
    public FxSnapshot resolve(Long paysId) {
        return resolve(paysId, null);
    }

    /** Devise et taux de {@code month} (nul = mois en cours), taux moyen du mois. */
    public FxSnapshot resolve(Long paysId, YearMonth month) {
        YearMonth ym = month != null ? month : monthlyFx.currentMonth();
        String local = localCurrency(paysId);
        Optional<PayrollMonthlyFxService.Rate> eur = rate(local, "EUR", ym);
        Optional<PayrollMonthlyFxService.Rate> usd = rate(local, "USD", ym);
        Optional<PayrollMonthlyFxService.Rate> chf = rate(local, "CHF", ym);
        boolean approximate = eur.map(PayrollMonthlyFxService.Rate::approximate).orElse(false)
                || usd.map(PayrollMonthlyFxService.Rate::approximate).orElse(false)
                || chf.map(PayrollMonthlyFxService.Rate::approximate).orElse(false);
        return new FxSnapshot(local, value(eur), value(usd), value(chf), ym, approximate);
    }

    public BigDecimal convertToEur(BigDecimal localAmount, FxSnapshot fx) {
        return multiply(localAmount, fx.eur());
    }

    public BigDecimal convertToUsd(BigDecimal localAmount, FxSnapshot fx) {
        return multiply(localAmount, fx.usd());
    }

    public BigDecimal convertToChf(BigDecimal localAmount, FxSnapshot fx) {
        return multiply(localAmount, fx.chf());
    }

    private Optional<BigDecimal> rateTo(Long paysId, String target, YearMonth month) {
        return rate(localCurrency(paysId), target, month).map(PayrollMonthlyFxService.Rate::value);
    }

    private Optional<PayrollMonthlyFxService.Rate> rate(String local, String target, YearMonth month) {
        if (local == null || local.isBlank()) return Optional.empty();
        return monthlyFx.rate(local, target, month, RateKind.AVG);
    }

    private static BigDecimal value(Optional<PayrollMonthlyFxService.Rate> r) {
        return r.map(PayrollMonthlyFxService.Rate::value).orElse(null);
    }

    private static BigDecimal multiply(BigDecimal amount, BigDecimal rate) {
        if (amount == null || rate == null || rate.signum() == 0) return null;
        return amount.multiply(rate).setScale(4, RoundingMode.HALF_UP);
    }
}

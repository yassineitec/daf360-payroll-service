package com.daf360.payroll.modules.ref.service;

import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService.RateKind;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.Map;

/**
 * Converts an amount entered in any currency into the country's working currency, composing
 * through EUR. Used ONLY at entry (simulator, employee config, variable elements of a payroll
 * month), before the engine runs -- the engine itself never sees a currency other than the
 * country's working one.
 *
 * <p>Depuis le 2026-12-08 : taux mensuels de la finance ({@link PayrollMonthlyFxService}, taux
 * moyen) — au mois de paie pour les éléments variables, au mois en cours pour une saisie.
 */
@Service
public class FxEntryConversionService {

    /**
     * Countries whose platform "working currency" (pays_ref.devise) is a deliberate accounting
     * label, not the real currency its payroll amounts are expressed in: Tunisia's rates were
     * calibrated so a number entered with no conversion already IS the real TND figure, under
     * the label "EUR"; Egypt the same, real EGP under the label "USD". Picking the country's own
     * real currency in an entry-currency picker must be a no-op, not a real market-rate
     * conversion against a number that was never actually foreign.
     */
    private static final Map<Long, String> NATIVE_CURRENCY_BY_PAYS_ID = Map.of(
            179L, "TND", // Tunisie
            53L, "EGP"   // Egypte
    );

    private final PayrollMonthlyFxService monthlyFx;

    public FxEntryConversionService(PayrollMonthlyFxService monthlyFx) {
        this.monthlyFx = monthlyFx;
    }

    /** True when {@code currencyCode} is {@code paysId}'s own real currency per {@link
     *  #NATIVE_CURRENCY_BY_PAYS_ID}, not a currency genuinely foreign to it. */
    public boolean isNativeCurrency(Long paysId, String currencyCode) {
        return currencyCode != null
                && currencyCode.equalsIgnoreCase(NATIVE_CURRENCY_BY_PAYS_ID.get(paysId));
    }

    /** Au taux du mois en cours. */
    public BigDecimal convert(BigDecimal amount, String fromCurrency, String toCurrency) {
        return convert(amount, fromCurrency, toCurrency, (YearMonth) null);
    }

    /**
     * @param amount        the amount as entered, in {@code fromCurrency}
     * @param fromCurrency  the currency the user actually typed the amount in
     * @param toCurrency    the country's working currency (what the engine must receive)
     * @param month         mois du taux (nul = mois en cours)
     * @throws FxEntryConversionException if either currency has no monthly rate
     */
    public BigDecimal convert(BigDecimal amount, String fromCurrency, String toCurrency, YearMonth month) {
        if (fromCurrency == null || fromCurrency.equalsIgnoreCase(toCurrency)) return amount;
        BigDecimal fromRate = rateToEur(fromCurrency, month);
        BigDecimal toRate = rateToEur(toCurrency, month);
        return amount.multiply(fromRate).divide(toRate, 4, RoundingMode.HALF_UP);
    }

    /** Same as {@link #convert(BigDecimal, String, String)}, but a no-op when {@code fromCurrency}
     *  is {@code paysId}'s own native currency. */
    public BigDecimal convert(BigDecimal amount, String fromCurrency, String toCurrency, Long paysId) {
        return convert(amount, fromCurrency, toCurrency, paysId, null);
    }

    /** Idem, au taux de {@code month} (mois de paie des éléments variables). */
    public BigDecimal convert(BigDecimal amount, String fromCurrency, String toCurrency, Long paysId, YearMonth month) {
        if (isNativeCurrency(paysId, fromCurrency)) return amount;
        return convert(amount, fromCurrency, toCurrency, month);
    }

    private BigDecimal rateToEur(String currency, YearMonth month) {
        if (currency == null || currency.isBlank()) {
            throw new FxEntryConversionException("Devise manquante : conversion impossible.");
        }
        if ("EUR".equalsIgnoreCase(currency)) return BigDecimal.ONE;
        return monthlyFx.eurRate(currency, month, RateKind.AVG)
                .map(PayrollMonthlyFxService.EurRate::eurPerUnit)
                .orElseThrow(() -> new FxEntryConversionException(
                        "Aucun taux mensuel pour '" + currency.toUpperCase()
                                + "' (Administration → Taux de change, paire " + currency.toUpperCase() + "/EUR)."));
    }
}

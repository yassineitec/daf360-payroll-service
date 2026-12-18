package com.daf360.payroll.engine;

import com.daf360.payroll.config.AppProperties;
import com.daf360.payroll.modules.payroll.entity.PayrollCountry;
import com.daf360.payroll.modules.payroll.repository.PayrollCountryRepository;
import com.daf360.payroll.modules.ref.service.MonthlyFxStub;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Devise : payroll_countries, puis le YAML app.fx-rates. Taux (depuis le 2026-12-08) : taux
 * mensuels de la finance au mois demandé — les taux de payroll_countries et du YAML ne sont
 * plus lus.
 */
@ExtendWith(MockitoExtension.class)
class FxSnapshotServiceTest {

    private static final Long PAYS_ID = 179L;

    @Mock AppProperties appProperties;
    @Mock PayrollCountryRepository countryRepo;

    MonthlyFxStub fx;
    FxSnapshotService service;

    @BeforeEach
    void setUp() {
        fx = new MonthlyFxStub();
        service = new FxSnapshotService(appProperties, countryRepo, fx.service);
        AppProperties.FxRateEntry yaml = new AppProperties.FxRateEntry();
        yaml.setCurrency("TND");
        yaml.setEur(new BigDecimal("9.999"));   // ne doit plus jamais être lu
        yaml.setUsd(new BigDecimal("9.999"));
        yaml.setChf(new BigDecimal("9.999"));
        lenient().when(appProperties.getFxRates()).thenReturn(Map.of(String.valueOf(PAYS_ID), yaml));
    }

    private static PayrollCountry country(String currency) {
        PayrollCountry c = new PayrollCountry();
        c.setPaysId(PAYS_ID);
        c.setActive(true);
        c.setCurrencyCode(currency);
        c.setEurRate(new BigDecimal("3.350"));   // valeur locale réelle, dans le mauvais sens : ignorée
        c.setUsdRate(new BigDecimal("0.325"));
        c.setChfRate(new BigDecimal("0.316"));
        return c;
    }

    // ── localCurrency ────────────────────────────────────────────────────────

    @Test
    void localCurrency_activeRowWithCurrencySet_returnsDbValue() {
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.of(country("USD")));
        assertEquals("USD", service.localCurrency(PAYS_ID));
    }

    @Test
    void localCurrency_activeRowWithoutCurrency_fallsBackToYaml() {
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.of(country(null)));
        assertEquals("TND", service.localCurrency(PAYS_ID));
    }

    @Test
    void localCurrency_noRowAtAll_fallsBackToYaml() {
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.empty());
        assertEquals("TND", service.localCurrency(PAYS_ID));
    }

    @Test
    void inactiveRow_isIgnored_neverConsultsUnfilteredLookup() {
        lenient().when(countryRepo.findByPaysId(PAYS_ID)).thenReturn(Optional.of(country("USD")));
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.empty());
        assertEquals("TND", service.localCurrency(PAYS_ID));
        verify(countryRepo, never()).findByPaysId(any());
    }

    // ── Taux : taux mensuels de la finance ──────────────────────────────────

    @Test
    void rates_comeFromMonthlyRates_notFromPayrollCountriesNorYaml() {
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.of(country("TND")));
        fx.put("TND", "0.30").put("USD", "0.90").put("CHF", "1.05");

        assertThat(service.eurRate(PAYS_ID)).isEqualByComparingTo("0.30");
        assertThat(service.usdRate(PAYS_ID)).isEqualByComparingTo("0.3333333333333333");
        assertThat(service.chfRate(PAYS_ID)).isEqualByComparingTo("0.2857142857142857");
        assertThat(service.convertToEur(new BigDecimal("1000"), PAYS_ID)).isEqualByComparingTo("300.0000");
    }

    @Test
    void noMonthlyRate_meansNoRate_neverALegacyOne() {
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.of(country("TND")));

        assertNull(service.eurRate(PAYS_ID));
        assertNull(service.usdRate(PAYS_ID));
        assertNull(service.chfRate(PAYS_ID));
        assertNull(service.convertToEur(new BigDecimal("1000"), PAYS_ID));
    }

    @Test
    void noCurrencyAnywhere_everythingIsNull() {
        when(countryRepo.findByPaysIdAndActiveTrue(999L)).thenReturn(Optional.empty());
        FxSnapshotService.FxSnapshot s = service.resolve(999L);
        assertNull(s.currency());
        assertNull(s.eur());
        assertNull(s.usd());
        assertNull(s.chf());
    }

    @Test
    void resolve_withMonth_usesThatMonthsRates() {
        YearMonth march = YearMonth.of(2026, 3);
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.of(country("TND")));
        fx.put("TND", "0.30").put("TND", march, "0.29", false);

        FxSnapshotService.FxSnapshot s = service.resolve(PAYS_ID, march);

        assertEquals("TND", s.currency());
        assertThat(s.eur()).isEqualByComparingTo("0.29");
        assertEquals(march, s.month());
        assertThat(s.approximate()).isFalse();
        assertThat(service.convertToEur(new BigDecimal("1000"), s)).isEqualByComparingTo("290.0000");
        assertNull(service.convertToUsd(new BigDecimal("1000"), s));   // pas de taux USD
    }

    @Test
    void resolve_defaultsToCurrentMonth_andFlagsProvisionalRates() {
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.of(country("TND")));
        fx.put("TND", MonthlyFxStub.NOW, "0.30", true);

        FxSnapshotService.FxSnapshot s = service.resolve(PAYS_ID);

        assertEquals(MonthlyFxStub.NOW, s.month());
        assertThat(s.approximate()).isTrue();
    }

    @Test
    void euroCountry_eurIsIdentity() {
        when(countryRepo.findByPaysIdAndActiveTrue(PAYS_ID)).thenReturn(Optional.of(country("EUR")));
        assertThat(service.eurRate(PAYS_ID)).isEqualByComparingTo("1");
    }

    @Test
    void convertWithSnapshot_nullOrZeroRate_returnsNull() {
        FxSnapshotService.FxSnapshot s = new FxSnapshotService.FxSnapshot("TND", BigDecimal.ZERO, null, new BigDecimal("0.28"));
        assertNull(service.convertToEur(new BigDecimal("100"), s));
        assertNull(service.convertToUsd(new BigDecimal("100"), s));
        assertThat(service.convertToChf(new BigDecimal("100"), s)).isEqualByComparingTo("28.0000");
    }
}

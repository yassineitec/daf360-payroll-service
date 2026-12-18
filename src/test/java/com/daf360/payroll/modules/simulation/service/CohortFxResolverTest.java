package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.engine.FxSnapshotService;
import com.daf360.payroll.modules.ref.service.MonthlyFxStub;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A6 / DEC7 — never a silent 1.0 ; taux mensuels de la finance (2026-12-08). */
class CohortFxResolverTest {

    private final MonthlyFxStub fx = new MonthlyFxStub();

    private CohortFxResolver resolver(String currency) {
        FxSnapshotService snap = mock(FxSnapshotService.class);
        when(snap.localCurrency(1L)).thenReturn(currency);
        return new CohortFxResolver(snap, fx.service);
    }

    @Test
    void monthlyRates_areUsed_chfComposedThroughEur() {
        fx.put("TND", "0.30").put("CHF", "1.05");
        CohortFxResolver.Resolution r = resolver("TND").resolve(1L);
        assertThat(r.fx().eurRate()).isEqualByComparingTo("0.30");
        assertThat(r.fx().eurSource()).isEqualTo(CohortFxResolver.SRC_MONTHLY);
        assertThat(r.fx().chfRate()).isEqualByComparingTo("0.2857142857142857");
        assertThat(r.toEur(new BigDecimal("1000"))).isEqualByComparingTo("300.0000");
        assertThat(r.messages()).isEmpty();
    }

    @Test
    void requestedMonth_isUsed() {
        YearMonth march = YearMonth.of(2026, 3);
        fx.put("TND", "0.30").put("TND", march, "0.29", false);
        assertThat(resolver("TND").resolve(1L, march).fx().eurRate()).isEqualByComparingTo("0.29");
    }

    @Test
    void rateOfOne_betweenDifferentCurrencies_isRejected_withMessage() {
        fx.put("ALL", "1.0");
        CohortFxResolver.Resolution r = resolver("ALL").resolve(1L);
        assertThat(r.fx().eurRate()).isNull();
        assertThat(r.toEur(new BigDecimal("1000"))).isNull();
        assertThat(r.messages()).extracting(m -> m.code()).contains("FX_MISSING_EUR", "FX_MISSING_CHF");
    }

    @Test
    void noMonthlyRate_givesNullWithMessage() {
        CohortFxResolver.Resolution r = resolver("TND").resolve(1L);
        assertThat(r.fx().eurRate()).isNull();
        assertThat(r.fx().chfRate()).isNull();
        assertThat(r.messages()).extracting(m -> m.code()).contains("FX_MISSING_EUR", "FX_MISSING_CHF");
    }

    @Test
    void provisionalRate_isUsed_andSignalled() {
        fx.put("TND", MonthlyFxStub.NOW, "0.30", true);
        CohortFxResolver.Resolution r = resolver("TND").resolve(1L);
        assertThat(r.fx().eurRate()).isEqualByComparingTo("0.30");
        assertThat(r.messages()).extracting(m -> m.code()).contains("FX_APPROXIMATE_EUR");
    }

    @Test
    void sameCurrency_isIdentity() {
        CohortFxResolver.Resolution r = resolver("EUR").resolve(1L);
        assertThat(r.fx().eurRate()).isEqualByComparingTo("1");
        assertThat(r.fx().eurSource()).isEqualTo(CohortFxResolver.SRC_IDENTITY);
    }
}

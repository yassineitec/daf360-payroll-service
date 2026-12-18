package com.daf360.payroll.modules.ref.service;

import com.daf360.payroll.modules.ref.entity.PayrollMonthlyFxRate;
import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService.RateKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Taux de la paie = taux mensuels de la finance (2026-12-08). */
class PayrollMonthlyFxServiceTest {

    private MonthlyFxStub fx;
    private PayrollMonthlyFxService service;

    @BeforeEach
    void setUp() {
        fx = new MonthlyFxStub();
        service = fx.service;
    }

    @Test
    void eur_isAlwaysOne_andNeverApproximate() {
        var r = service.eurRate("eur", null, RateKind.AVG).orElseThrow();
        assertThat(r.eurPerUnit()).isEqualByComparingTo("1");
        assertThat(r.approximate()).isFalse();
    }

    @Test
    void monthInCache_isUsed_withItsApproximateFlag() {
        YearMonth march = YearMonth.of(2026, 3);
        fx.put("TND", march, "0.29", true).put("TND", "0.30");
        var r = service.eurRate("TND", march, RateKind.AVG).orElseThrow();
        assertThat(r.eurPerUnit()).isEqualByComparingTo("0.29");
        assertThat(r.approximate()).isTrue();
        assertThat(r.month()).isEqualTo(march);
    }

    @Test
    void monthMissing_andFinanceUnreachable_borrowsNearestMonth_markedApproximate() {
        fx.put("TND", YearMonth.of(2026, 1), "0.31", false)
          .put("TND", YearMonth.of(2026, 9), "0.295", false);
        var r = service.eurRate("TND", YearMonth.of(2026, 7), RateKind.AVG).orElseThrow();
        assertThat(r.eurPerUnit()).isEqualByComparingTo("0.295");   // septembre : 2 mois, janvier : 6
        assertThat(r.approximate()).isTrue();
        assertThat(r.month()).isEqualTo(YearMonth.of(2026, 9));
    }

    @Test
    void nearestMonth_tie_prefersEarlierMonth() {
        fx.put("TND", YearMonth.of(2026, 5), "0.30", false)
          .put("TND", YearMonth.of(2026, 7), "0.31", false);
        assertThat(service.eurRate("TND", YearMonth.of(2026, 6), RateKind.AVG).orElseThrow().eurPerUnit())
                .isEqualByComparingTo("0.30");
    }

    @Test
    void unknownCurrency_hasNoRate() {
        assertThat(service.eurRate("XYZ", null, RateKind.AVG)).isEmpty();
        assertThat(service.convert(BigDecimal.TEN, "XYZ", "EUR", null, RateKind.AVG)).isEmpty();
    }

    @Test
    void monthEnd_withoutMonthEndRate_fallsBackToAverage_markedApproximate() {
        fx.put("TND", "0.30");
        var r = service.eurRate("TND", null, RateKind.MONTH_END).orElseThrow();
        assertThat(r.eurPerUnit()).isEqualByComparingTo("0.30");
        assertThat(r.approximate()).isTrue();
    }

    @Test
    void monthEnd_rateIsUsedWhenPresent() {
        fx.put("TND", "0.30");
        PayrollMonthlyFxRate row = fx.row("TND", MonthlyFxStub.NOW).orElseThrow();
        row.setMonthEndRateToEur(new BigDecimal("0.305"));
        row.setMonthEndApproximate(false);
        var r = service.eurRate("TND", null, RateKind.MONTH_END).orElseThrow();
        assertThat(r.eurPerUnit()).isEqualByComparingTo("0.305");
        assertThat(r.approximate()).isFalse();
    }

    @Test
    void crossRate_composesThroughEur_andConverts() {
        fx.put("TND", "0.30").put("USD", "0.90").put("CHF", "1.05");
        assertThat(service.rate("TND", "USD", null, RateKind.AVG).orElseThrow().value())
                .isEqualByComparingTo("0.3333333333333333");
        var res = service.convert(new BigDecimal("1000"), "TND", "CHF", null, RateKind.AVG).orElseThrow();
        assertThat(res.amount()).isEqualByComparingTo("285.7143");   // 1000 × 0,30 / 1,05
        assertThat(res.approximate()).isFalse();
    }

    @Test
    void crossRate_isApproximate_whenOneLegIs() {
        fx.put("TND", MonthlyFxStub.NOW, "0.30", true).put("USD", "0.90");
        assertThat(service.rate("TND", "USD", null, RateKind.AVG).orElseThrow().approximate()).isTrue();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    void syncRange_updatesExistingRows_andCreatesNewOnes() {
        fx.put("TND", "0.29");
        List<Map<String, Object>> body = List.of(
                Map.of("month", "2026-12", "currencyCode", "TND", "rateToEur", 0.30, "approximate", true,
                        "monthEndRateToEur", 0.301, "monthEndApproximate", false),
                Map.of("month", "2026-12", "currencyCode", "egp", "rateToEur", "0.0165", "approximate", false,
                        "monthEndApproximate", true),
                Map.of("month", "2026-12", "currencyCode", "BAD", "rateToEur", 0));
        when(fx.rest.exchange(contains("/api/fact/ref/fx-rates/monthly?from=2026-12&to=2026-12"),
                eq(HttpMethod.GET), isNull(), any(ParameterizedTypeReference.class)))
                .thenReturn(ResponseEntity.ok(body));
        List<PayrollMonthlyFxRate> saved = new ArrayList<>();
        when(fx.repo.saveAll(anyList())).thenAnswer(inv -> {
            saved.addAll((List) inv.getArgument(0));
            return inv.getArgument(0);
        });

        int written = service.syncRange(MonthlyFxStub.NOW, MonthlyFxStub.NOW);

        assertThat(written).isEqualTo(2);
        PayrollMonthlyFxRate tnd = saved.stream().filter(r -> r.getCurrencyCode().equals("TND")).findFirst().orElseThrow();
        assertThat(tnd).isSameAs(fx.row("TND", MonthlyFxStub.NOW).orElseThrow());   // mise à jour, pas doublon
        assertThat(tnd.getRateToEur()).isEqualByComparingTo("0.30");
        assertThat(tnd.isRateApproximate()).isTrue();
        assertThat(tnd.getMonthEndRateToEur()).isEqualByComparingTo("0.301");
        assertThat(tnd.isMonthEndApproximate()).isFalse();
        PayrollMonthlyFxRate egp = saved.stream().filter(r -> r.getCurrencyCode().equals("EGP")).findFirst().orElseThrow();
        assertThat(egp.getId()).isNull();
        assertThat(egp.getMonthEndRateToEur()).isNull();
        assertThat(egp.isMonthEndApproximate()).isTrue();
        verify(fx.repo, times(1)).saveAll(anyList());
    }

    @SuppressWarnings("unchecked")
    @Test
    void missingMonth_isFetchedFromFinance_onDemand() {
        YearMonth june = YearMonth.of(2026, 6);
        when(fx.rest.exchange(contains("from=2026-06&to=2026-06"), eq(HttpMethod.GET), isNull(),
                any(ParameterizedTypeReference.class)))
                .thenReturn(ResponseEntity.ok(List.of(Map.of("month", "2026-06", "currencyCode", "TND",
                        "rateToEur", "0.297", "approximate", false))));
        when(fx.repo.saveAll(anyList())).thenAnswer(inv -> {
            fx.rows.addAll(inv.getArgument(0));
            return inv.getArgument(0);
        });

        var r = service.eurRate("TND", june, RateKind.AVG).orElseThrow();

        assertThat(r.eurPerUnit()).isEqualByComparingTo("0.297");
        assertThat(r.approximate()).isFalse();
        assertThat(r.month()).isEqualTo(june);
    }
}

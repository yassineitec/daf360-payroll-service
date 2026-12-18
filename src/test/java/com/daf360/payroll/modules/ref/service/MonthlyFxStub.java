package com.daf360.payroll.modules.ref.service;

import com.daf360.payroll.modules.ref.entity.PayrollMonthlyFxRate;
import com.daf360.payroll.modules.ref.repository.PayrollMonthlyFxRateRepository;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * Pour les tests : un vrai {@link PayrollMonthlyFxService} sur un cache en mémoire (dépôt
 * simulé), mois en cours figé à {@link #NOW}, finance injoignable (RestTemplate simulé qui ne
 * renvoie rien).
 */
public final class MonthlyFxStub {

    public static final YearMonth NOW = YearMonth.of(2026, 12);

    public final List<PayrollMonthlyFxRate> rows = new ArrayList<>();
    public final PayrollMonthlyFxRateRepository repo = mock(PayrollMonthlyFxRateRepository.class);
    public final RestTemplate rest = mock(RestTemplate.class);
    public final PayrollMonthlyFxService service;

    public MonthlyFxStub() {
        lenient().when(repo.findByCurrencyCodeAndPeriodYearAndPeriodMonth(anyString(), anyInt(), anyInt()))
                .thenAnswer(inv -> rows.stream()
                        .filter(r -> r.getCurrencyCode().equals(inv.getArgument(0))
                                && r.getPeriodYear() == (int) inv.getArgument(1)
                                && r.getPeriodMonth() == (int) inv.getArgument(2))
                        .findFirst());
        lenient().when(repo.findByCurrencyCode(anyString()))
                .thenAnswer(inv -> rows.stream().filter(r -> r.getCurrencyCode().equals(inv.getArgument(0))).toList());
        lenient().when(repo.findByPeriodYearAndPeriodMonth(anyInt(), anyInt()))
                .thenAnswer(inv -> rows.stream()
                        .filter(r -> r.getPeriodYear() == (int) inv.getArgument(0)
                                && r.getPeriodMonth() == (int) inv.getArgument(1))
                        .toList());
        service = new PayrollMonthlyFxService(repo, rest) {
            @Override
            public YearMonth currentMonth() {
                return NOW;
            }
        };
    }

    /** Taux confirmé du mois en cours. */
    public MonthlyFxStub put(String code, String rateToEur) {
        return put(code, NOW, rateToEur, false);
    }

    public MonthlyFxStub put(String code, YearMonth month, String rateToEur, boolean approximate) {
        PayrollMonthlyFxRate r = new PayrollMonthlyFxRate();
        r.setCurrencyCode(code);
        r.setPeriodYear(month.getYear());
        r.setPeriodMonth(month.getMonthValue());
        r.setRateToEur(new BigDecimal(rateToEur));
        r.setRateApproximate(approximate);
        rows.add(r);
        return this;
    }

    public Optional<PayrollMonthlyFxRate> row(String code, YearMonth month) {
        return rows.stream()
                .filter(r -> r.getCurrencyCode().equals(code)
                        && r.getPeriodYear() == month.getYear() && r.getPeriodMonth() == month.getMonthValue())
                .findFirst();
    }
}

package com.daf360.payroll.modules.payroll.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Country-level totals of the latest calculated payroll period — feeds the KPI tiles on
 * `/payroll/engine-results`. Amounts are summed within one country only, so they share
 * {@code currencyCode}. When the country has no result yet, {@code periodYear} /
 * {@code periodMonth} / {@code lastCalculatedAt} are null and every total is zero.
 */
public record PayrollResultsSummaryDto(
        Long paysId,
        String currencyCode,
        Integer periodYear,
        Integer periodMonth,
        /** Employees with a result for the period (one result per employee and month). */
        int employeeCount,
        BigDecimal totalGross,
        /** Sum of strate 5 — net to pay, same figure as the per-employee "Net à payer". */
        BigDecimal totalNet,
        BigDecimal totalLoadedCost,
        int convergenceFailures,
        OffsetDateTime lastCalculatedAt,
        /** Devise des totaux quand ils ont été convertis (?currency=), chaque mois au taux mensuel
         *  de la finance de ce mois ; nul = totaux dans {@code currencyCode}. */
        String convertedCurrency,
        /** Au moins un taux mensuel utilisé est provisoire (≈). */
        boolean fxApproximate
) {
    public PayrollResultsSummaryDto(Long paysId, String currencyCode, Integer periodYear, Integer periodMonth,
                                    int employeeCount, BigDecimal totalGross, BigDecimal totalNet,
                                    BigDecimal totalLoadedCost, int convergenceFailures,
                                    OffsetDateTime lastCalculatedAt) {
        this(paysId, currencyCode, periodYear, periodMonth, employeeCount, totalGross, totalNet,
                totalLoadedCost, convergenceFailures, lastCalculatedAt, null, false);
    }
}

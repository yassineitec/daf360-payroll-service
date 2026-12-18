package com.daf360.payroll.modules.ref.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Cache des taux mensuels de la finance (voir V29 et PayrollMonthlyFxService). Jamais saisi à la
 *  main : la seule source est Administration → Taux de change côté facturation. */
@Entity
@Table(name = "payroll_monthly_fx_rates")
@Getter @Setter
public class PayrollMonthlyFxRate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "currency_code", length = 3, nullable = false)
    private String currencyCode;

    @Column(name = "period_year", nullable = false)
    private int periodYear;

    @Column(name = "period_month", nullable = false)
    private int periodMonth;

    /** Valeur en EUR d'une unité, taux moyen du mois. */
    @Column(name = "rate_to_eur", nullable = false, precision = 19, scale = 8)
    private BigDecimal rateToEur;

    @Column(name = "rate_approximate", nullable = false)
    private boolean rateApproximate;

    /** Valeur en EUR d'une unité, taux de fin de mois (nul si la finance n'en a pas). */
    @Column(name = "month_end_rate_to_eur", precision = 19, scale = 8)
    private BigDecimal monthEndRateToEur;

    @Column(name = "month_end_approximate", nullable = false)
    private boolean monthEndApproximate = true;

    @Column(name = "synced_at", nullable = false)
    private LocalDateTime syncedAt = LocalDateTime.now();
}

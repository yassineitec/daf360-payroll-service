package com.daf360.payroll.modules.periodclosure;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * [dbo].[payroll_period_notifications] (V47) — idempotence ledger of the closing notifications:
 * one row per (country, month, kind, day) once RH accepted the notification.
 */
@Entity
@Table(name = "payroll_period_notifications")
@Getter @Setter
public class PayrollPeriodNotification {

    public static final String REMINDER = "REMINDER";
    public static final String AUTO_CLOSED = "AUTO_CLOSED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    @Column(name = "period_year", nullable = false)
    private Integer periodYear;

    @Column(name = "period_month", nullable = false)
    private Integer periodMonth;

    @Column(name = "kind", nullable = false, length = 40)
    private String kind;

    @Column(name = "sent_on", nullable = false)
    private LocalDate sentOn;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    public static PayrollPeriodNotification of(Long paysId, int year, int month, String kind, LocalDate sentOn) {
        PayrollPeriodNotification n = new PayrollPeriodNotification();
        n.paysId = paysId;
        n.periodYear = year;
        n.periodMonth = month;
        n.kind = kind;
        n.sentOn = sentOn;
        return n;
    }
}

package com.daf360.payroll.modules.periodclosure;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/** [dbo].[payroll_period_closures] (V46) — one payroll month of one country. No row = OPEN. */
@Entity
@Table(name = "payroll_period_closures")
@Getter @Setter
public class PayrollPeriodClosure {

    public static final String OPEN = "OPEN";
    public static final String CLOSED = "CLOSED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    @Column(name = "period_year", nullable = false)
    private Integer periodYear;

    @Column(name = "period_month", nullable = false)
    private Integer periodMonth;

    @Column(name = "closing_date_override")
    private LocalDate closingDateOverride;

    @Column(name = "status", nullable = false, length = 10)
    private String status = OPEN;

    @Column(name = "closed_at")
    private OffsetDateTime closedAt;

    @Column(name = "closed_by")
    private Long closedBy;

    @Column(name = "closed_auto", nullable = false)
    private boolean closedAuto;

    @Column(name = "auto_close_suspended", nullable = false)
    private boolean autoCloseSuspended;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @PrePersist @PreUpdate
    void touch() {
        updatedAt = OffsetDateTime.now();
    }

    public boolean isClosed() {
        return CLOSED.equals(status);
    }
}

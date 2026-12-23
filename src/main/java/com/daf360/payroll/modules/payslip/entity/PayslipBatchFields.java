package com.daf360.payroll.modules.payslip.entity;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Colonnes d'un lot de payslip_batches (aussi gardées en JSON dans payslip_batch_audit, V34).
 * L'id vient de la séquence payslip_batch_seq et reste celui du lot s'il est remplacé puis restauré.
 */
@MappedSuperclass
@Getter @Setter
public abstract class PayslipBatchFields {

    @jakarta.persistence.Id
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    @Column(name = "period_year", nullable = false)
    private Integer periodYear;

    @Column(name = "period_month", nullable = false)
    private Integer periodMonth;

    @Column(name = "file_name", nullable = false, length = 255)
    private String fileName;

    @Column(name = "activity_ref", length = 64)
    private String activityRef;

    @Column(name = "total_pages", nullable = false)
    private Integer totalPages;

    @Column(name = "success_count", nullable = false)
    private Integer successCount;

    @Column(name = "error_count", nullable = false)
    private Integer errorCount;

    @Column(name = "unidentified_count", nullable = false)
    private Integer unidentifiedCount;

    @Column(name = "duplicate_count", nullable = false)
    private Integer duplicateCount;

    @Column(name = "to_verify_count", nullable = false)
    private Integer toVerifyCount;

    @Column(name = "gross_total", precision = 19, scale = 3)
    private BigDecimal grossTotal;

    @Column(name = "contributions_total", precision = 19, scale = 3)
    private BigDecimal contributionsTotal;

    @Column(name = "net_total", precision = 19, scale = 3)
    private BigDecimal netTotal;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;
}

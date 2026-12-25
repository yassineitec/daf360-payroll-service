package com.daf360.payroll.modules.payslip.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;

/**
 * Une action sur les lots de fiches de paie d'un pays et d'un mois — voir V34.
 * Le lot qui sort de payslip_batches y est gardé en JSON ({@code snapshot}) pour pouvoir le
 * restaurer. Insertion seule.
 */
@Entity
@Table(name = "payslip_batch_audit")
@Getter @Setter
public class PayslipBatchAudit {

    public static final String CREATE = "CREATE";
    public static final String REPLACE = "REPLACE";
    public static final String RESTORE = "RESTORE";
    public static final String ARCHIVE = "ARCHIVE";
    public static final String DELETE = "DELETE";
    public static final String UNDELETE = "UNDELETE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Le lot en cours du mois après l'action ; null pour DELETE (V35). */
    @Column(name = "batch_id")
    private Long batchId;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    @Column(name = "period_year", nullable = false)
    private Integer periodYear;

    @Column(name = "period_month", nullable = false)
    private Integer periodMonth;

    /** CREATE | REPLACE | RESTORE | ARCHIVE | DELETE | UNDELETE. */
    @Column(name = "action", nullable = false, length = 20)
    private String action;

    /** Le lot qui sort, ou le lot supprimé (DELETE) / remis parmi les remplacés (UNDELETE). */
    @Column(name = "replaced_batch_id")
    private Long replacedBatchId;

    /** JSON du lot qui sort et de ses fiches (voir PayslipBatchSnapshot). */
    @Column(name = "snapshot", columnDefinition = "NVARCHAR(MAX)")
    private String snapshot;

    @Column(name = "done_by")
    private Long doneBy;

    @Column(name = "done_at", nullable = false)
    private OffsetDateTime doneAt;
}

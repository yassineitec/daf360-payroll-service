package com.daf360.payroll.modules.parameterset.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "parameter_sets")
@Getter @Setter
public class ParameterSet {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    @Column(name = "version", nullable = false)
    private Integer version;

    @Column(name = "fiscal_year", nullable = false)
    private Integer fiscalYear;

    @Column(name = "status", nullable = false)
    private String status = "DRAFT";  // DRAFT|PENDING_FINANCE|ACTIVE|ARCHIVED

    @Column(name = "irpp_brackets", columnDefinition = "NVARCHAR(MAX)", nullable = false)
    private String irppBrackets;  // JSON: [{min, max, rate}]

    @Column(name = "convergence_tolerance", nullable = false)
    private BigDecimal convergenceTolerance = new BigDecimal("0.01");

    @Column(name = "max_convergence_iterations", nullable = false)
    private Integer maxConvergenceIterations = 50;

    @Column(name = "calibration_threshold_pct", nullable = false)
    private BigDecimal calibrationThresholdPct = new BigDecimal("1.00");

    /** Professional-expense deduction applied to the annual taxable base before IRPP brackets
     *  (e.g. 0.10 for 10%). 0 = no abattement, matching every parameter set created before
     *  this field existed. */
    @Column(name = "abattement_rate_pct", nullable = false)
    private BigDecimal abattementRatePct = BigDecimal.ZERO;

    /** Annual cap on the abattement amount; null = uncapped. */
    @Column(name = "abattement_annual_cap")
    private BigDecimal abattementAnnualCap;

    /** Annual IRPP-base deduction when the employee is married. 0 = none. */
    @Column(name = "family_deduction_married_amount", nullable = false)
    private BigDecimal familyDeductionMarriedAmount = BigDecimal.ZERO;

    /** Annual IRPP-base deduction per dependent child, up to {@link #familyDeductionMaxChildren}. */
    @Column(name = "family_deduction_per_child_amount", nullable = false)
    private BigDecimal familyDeductionPerChildAmount = BigDecimal.ZERO;

    /** Maximum number of children counted toward the per-child deduction. 0 = none counted. */
    @Column(name = "family_deduction_max_children", nullable = false)
    private Integer familyDeductionMaxChildren = 0;

    /** Rounding of the annual IRPP base (after abattement and family deductions): to a multiple of this
     *  step — null = 1 (whole currency unit). Egypt: 10 (the taxable income is rounded to the 10 EGP below). */
    @Column(name = "irpp_base_rounding_step")
    private BigDecimal irppBaseRoundingStep;

    /** Direction of that rounding: CEILING (null = default, Tunisia: up to the dinar) or FLOOR (Egypt). */
    @Column(name = "irpp_base_rounding_mode", length = 10)
    private String irppBaseRoundingMode;

    @Column(name = "approved_by_hr")
    private Long approvedByHr;

    @Column(name = "approved_by_finance")
    private Long approvedByFinance;

    @Column(name = "approved_at")
    private OffsetDateTime approvedAt;

    @Column(name = "activated_at")
    private OffsetDateTime activatedAt;

    @Column(name = "change_rationale")
    private String changeRationale;

    @Column(name = "previous_version_id")
    private Long previousVersionId;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    /**
     * Formules d'assemblage personnalisées (table payroll_formulas), chargées avec le jeu pour que le
     * simulateur les voie quel que soit l'appelant. Lecture seule ici : l'écriture passe par
     * PayrollFormulaService. Liste vide = formules par défaut.
     */
    @OneToMany(fetch = FetchType.EAGER)
    @JoinColumn(name = "parameter_set_id", referencedColumnName = "id", insertable = false, updatable = false)
    private List<PayrollFormula> formulas = new ArrayList<>();

    /** code → expression des formules personnalisées. */
    public java.util.Map<String, String> customFormulas() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        if (formulas != null) for (PayrollFormula f : formulas) m.put(f.getCode(), f.getExpression());
        return com.daf360.payroll.engine.formula.AssemblyFormulas.custom(m);
    }

    /**
     * Réglages du ticket restaurant (table payroll_tr_settings, 0 ou 1 ligne), chargés avec le jeu pour que le
     * simulateur les voie quel que soit l'appelant. Écriture : PayrollTrSettingsService.
     */
    @OneToMany(fetch = FetchType.EAGER)
    @JoinColumn(name = "parameter_set_id", referencedColumnName = "id", insertable = false, updatable = false)
    private java.util.Set<PayrollTrSettings> trSettingsRows = new java.util.HashSet<>();

    /** Réglages TR enregistrés, ou null (= défauts du moteur). */
    public PayrollTrSettings trSettings() {
        return trSettingsRows == null || trSettingsRows.isEmpty() ? null : trSettingsRows.iterator().next();
    }

    /** code → expression des formules TR personnalisées. */
    public java.util.Map<String, String> customTrFormulas() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        if (formulas != null) for (PayrollFormula f : formulas) m.put(f.getCode(), f.getExpression());
        return com.daf360.payroll.engine.formula.TrFormulas.custom(m);
    }
}

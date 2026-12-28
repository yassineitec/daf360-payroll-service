package com.daf360.payroll.modules.parameterset.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.OffsetDateTime;

/** Formule d'assemblage personnalisée d'un jeu de paramètres (absence = défaut). */
@Entity
@Table(name = "payroll_formulas")
@Getter @Setter
public class PayrollFormula {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "parameter_set_id", nullable = false)
    private Long parameterSetId;

    @Column(name = "code", nullable = false, length = 40)
    private String code;

    @Column(name = "expression", nullable = false, length = 500)
    private String expression;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();
}

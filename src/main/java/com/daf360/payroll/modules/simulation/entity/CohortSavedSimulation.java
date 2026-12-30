package com.daf360.payroll.modules.simulation.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;

/**
 * Une simulation cohorte ENREGISTRÉE (V36) — « Enregistrer » à la fin du calcul sur
 * /payroll/cohort. Jusqu'ici l'historique cohorte vivait dans le navigateur (localStorage).
 *
 * Le serveur ne réinterprète pas `payload` : c'est la saisie et la réponse du calcul, en JSON,
 * telles que le front les relit. Les colonnes à côté servent au périmètre (pays) et au
 * regroupement des versions d'une même simulation (`scopeKey`).
 */
@Entity
@Table(name = "cohort_saved_simulations")
@Getter @Setter
public class CohortSavedSimulation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    /** `179|G|BC1|GC|CDI` (groupe) ou `179|E|42` (un employé) — calculée par le front. */
    @Column(name = "scope_key", nullable = false, length = 400)
    private String scopeKey;

    /** GROUP | EMPLOYEE. */
    @Column(name = "scope_mode", nullable = false, length = 10)
    private String scopeMode;

    @Column(name = "payload", nullable = false, columnDefinition = "NVARCHAR(MAX)")
    private String payload;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();
}

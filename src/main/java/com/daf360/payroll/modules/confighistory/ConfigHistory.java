package com.daf360.payroll.modules.confighistory;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;

/** One change to the payroll configuration — see V28__payroll_config_history.sql. Insert only. */
@Entity
@Table(name = "payroll_config_history")
@Getter @Setter
public class ConfigHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id")
    private Long paysId;

    @Column(name = "domain", nullable = false, length = 40)
    private String domain;

    @Column(name = "entity_id")
    private Long entityId;

    @Column(name = "reference", length = 200)
    private String reference;

    @Column(name = "action", nullable = false, length = 60)
    private String action;

    @Column(name = "actor_user_id")
    private Long actorUserId;

    /** JSON [{"field","item","before","after"}]. */
    @Column(name = "changes", columnDefinition = "NVARCHAR(MAX)")
    private String changes;

    @Column(name = "comment", length = 1000)
    private String comment;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) createdAt = OffsetDateTime.now();
    }
}

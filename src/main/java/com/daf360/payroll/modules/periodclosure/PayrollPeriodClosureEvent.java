package com.daf360.payroll.modules.periodclosure;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/** [dbo].[payroll_period_closure_events] (V46) — append-only history of one closure row. */
@Entity
@Table(name = "payroll_period_closure_events")
@Getter @Setter
public class PayrollPeriodClosureEvent {

    public static final String CLOSED = "CLOSED";
    public static final String AUTO_CLOSED = "AUTO_CLOSED";
    public static final String REOPENED = "REOPENED";
    public static final String DATE_CHANGED = "DATE_CHANGED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "closure_id", nullable = false)
    private Long closureId;

    @Column(name = "event_type", nullable = false, length = 20)
    private String eventType;

    @Column(name = "reason", length = 500)
    private String reason;

    @Column(name = "old_date")
    private LocalDate oldDate;

    @Column(name = "new_date")
    private LocalDate newDate;

    @Column(name = "actor_id")
    private Long actorId;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @PrePersist
    void stamp() {
        if (createdAt == null) createdAt = OffsetDateTime.now();
    }

    public static PayrollPeriodClosureEvent of(Long closureId, String type, Long actorId) {
        PayrollPeriodClosureEvent e = new PayrollPeriodClosureEvent();
        e.setClosureId(closureId);
        e.setEventType(type);
        e.setActorId(actorId);
        return e;
    }
}

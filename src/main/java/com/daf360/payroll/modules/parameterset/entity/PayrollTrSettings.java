package com.daf360.payroll.modules.parameterset.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Réglages du ticket restaurant d'un jeu de paramètres (absence ou champ null = défaut du moteur). */
@Entity
@Table(name = "payroll_tr_settings")
@Getter @Setter
public class PayrollTrSettings {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "parameter_set_id", nullable = false)
    private Long parameterSetId;
    @Column(name = "gross_up_method", length = 20)
    private String grossUpMethod;
    @Column(name = "full_month_days")
    private Integer fullMonthDays;
    @Column(name = "face_value_per_day", precision = 18, scale = 4)
    private BigDecimal faceValuePerDay;
    @Column(name = "cnss_exempt_per_day", precision = 18, scale = 4)
    private BigDecimal cnssExemptPerDay;
    @Column(name = "cnss_excess_mode", length = 20)
    private String cnssExcessMode;
    @Column(name = "settle_cnss_in_december")
    private Boolean settleCnssInDecember;
    @Column(name = "updated_by")
    private Long updatedBy;
    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();
}

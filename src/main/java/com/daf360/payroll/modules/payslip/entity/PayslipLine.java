package com.daf360.payroll.modules.payslip.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/** Une page d'un lot de fiches de paie : matricule, statut et montants lus — voir V31. */
@Entity
@Table(name = "payslip_lines")
@Getter @Setter
public class PayslipLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_id", nullable = false)
    private Long batchId;

    @Column(name = "page_number", nullable = false)
    private Integer pageNumber;

    @Column(name = "matricule", length = 50)
    private String matricule;

    @Column(name = "employee_full_name", length = 255)
    private String employeeFullName;

    /** SUCCESS | ERROR | UNIDENTIFIED | DUPLICATE | TO_VERIFY (statuts du service RH). */
    @Column(name = "status", nullable = false, length = 20)
    private String status;

    /** TEXT | OCR. */
    @Column(name = "read_by", length = 10)
    private String readBy;

    @Column(name = "sharepoint_url", length = 2000)
    private String sharePointUrl;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "gross_salary", precision = 19, scale = 3)
    private BigDecimal grossSalary;

    @Column(name = "total_contributions", precision = 19, scale = 3)
    private BigDecimal totalContributions;

    @Column(name = "net_pay", precision = 19, scale = 3)
    private BigDecimal netPay;
}

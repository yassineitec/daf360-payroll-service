package com.daf360.payroll.modules.payslip.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Une page d'un lot en cours : matricule, statut et montants lus — voir V33. */
@Entity
@Table(name = "payslip_lines")
public class PayslipLine extends PayslipLineFields {
}

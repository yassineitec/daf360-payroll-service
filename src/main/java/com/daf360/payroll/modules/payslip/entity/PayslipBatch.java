package com.daf360.payroll.modules.payslip.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Le lot EN COURS d'un pays pour un mois (un seul : index UX_payslip_batch_period) — voir V33. */
@Entity
@Table(name = "payslip_batches")
public class PayslipBatch extends PayslipBatchFields {
}

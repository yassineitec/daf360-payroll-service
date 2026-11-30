package com.daf360.payroll.modules.parameterset.dto;

import jakarta.validation.constraints.DecimalMin;
import java.math.BigDecimal;

public record SavePayrollRubriqueRequest(
        String code,
        String labelFr,
        String labelEn,
        String nature,
        String calcMode,
        BigDecimal amount,
        BigDecimal rate,
        @DecimalMin(value = "0.00", message = "capAmount doit être positif ou nul")
        BigDecimal capAmount,
        BigDecimal employerSharePct,
        BigDecimal employeeSharePct,
        Boolean isSubjectToSocialCharges,
        Boolean isSubjectToIrpp,
        String direction,
        String contractTypes,
        Boolean isActive,
        /** Formula expression for FORMULE calc mode, e.g. "BRUT * 0.02 + CNSS_EE * 0.5". */
        String formulaExpression,
        /** Position in evaluation order (0 = first); frontend sends array index. */
        Integer displayOrder,
        /** NET_GARANTI only: part of the guaranteed net ({@code amount}) exempt from employee CNSS. */
        @DecimalMin(value = "0.00", message = "cnssEeExemptAmount doit être positif ou nul")
        BigDecimal cnssEeExemptAmount
) {}

package com.daf360.payroll.modules.employeeconfig.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The net salary agreed at hiring (accepted offer, confirmed on the onboarding), to become the
 * employee's first salary. {@code netSalary} is in the country's working currency.
 */
public record HiringSalaryRequest(
        @NotNull @Positive BigDecimal netSalary,
        @NotNull Long paysId,
        @NotBlank String contractType,
        @NotNull LocalDate effectiveDate
) {}

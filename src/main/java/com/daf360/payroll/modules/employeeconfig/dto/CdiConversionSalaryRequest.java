package com.daf360.payroll.modules.employeeconfig.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.LocalDate;

/** The net salary validated on a CIVP → CDI request, in the country's working currency. */
public record CdiConversionSalaryRequest(
        @NotNull @Positive BigDecimal netSalary,
        @NotNull Long paysId,
        @NotNull LocalDate effectiveDate
) {}

package com.daf360.payroll.modules.employeeconfig.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The first salary worked out from the net agreed at hiring.
 *
 * @param grossSalary   base gross giving {@code netSalary}, by the calculation of the offer costing
 * @param saved         true when this call recorded it; false for a preview or {@code alreadyExists}
 * @param alreadyExists the employee already has a salary: nothing was changed
 */
public record HiringSalaryDto(
        BigDecimal netSalary,
        BigDecimal grossSalary,
        String currency,
        String contractType,
        LocalDate effectiveDate,
        boolean saved,
        boolean alreadyExists
) {}

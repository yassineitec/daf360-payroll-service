package com.daf360.payroll.modules.employeeconfig.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** Tax period of the employee payroll configuration, from the RH hire date. */
class EmployeePayrollConfigTaxMonthsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);

    @Test
    void hiredThisYear_paysOnlyTheMonthsSinceHire() {
        assertThat(EmployeePayrollConfigService.taxMonthsFor(LocalDate.of(2026, 2, 2), TODAY)).isEqualTo(11);
        assertThat(EmployeePayrollConfigService.taxMonthsFor(LocalDate.of(2026, 7, 15), TODAY)).isEqualTo(6);
        assertThat(EmployeePayrollConfigService.taxMonthsFor(LocalDate.of(2026, 12, 1), TODAY)).isEqualTo(1);
    }

    @Test
    void hiredInJanuaryOrEarlierOrUnknown_fullYear() {
        assertThat(EmployeePayrollConfigService.taxMonthsFor(LocalDate.of(2026, 1, 5), TODAY)).isEqualTo(12);
        assertThat(EmployeePayrollConfigService.taxMonthsFor(LocalDate.of(2025, 9, 1), TODAY)).isEqualTo(12);
        assertThat(EmployeePayrollConfigService.taxMonthsFor(null, TODAY)).isEqualTo(12);
    }

    @Test
    void futureHire_fullYear() {
        assertThat(EmployeePayrollConfigService.taxMonthsFor(LocalDate.of(2027, 3, 1), TODAY)).isEqualTo(12);
    }
}

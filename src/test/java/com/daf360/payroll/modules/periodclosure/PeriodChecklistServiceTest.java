package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfig;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigRepository;
import com.daf360.payroll.modules.payroll.entity.PayrollResult;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollLeaveSettingsService;
import com.daf360.payroll.modules.payroll.repository.PayrollResultRepository;
import com.daf360.payroll.modules.payroll.variable.HrPayrollInputsClient;
import com.daf360.payroll.modules.payslip.service.PayslipGrossService;
import com.daf360.payroll.modules.periodclosure.PeriodChecklistService.Item;
import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.modules.salaryadvance.entity.SalaryAdvance;
import com.daf360.payroll.modules.salaryadvance.entity.SalaryAdvanceInstallment;
import com.daf360.payroll.modules.salaryadvance.repository.SalaryAdvanceInstallmentRepository;
import com.daf360.payroll.modules.salaryadvance.repository.SalaryAdvanceRepository;
import com.daf360.payroll.modules.simulation.client.HrEmployeeClient;
import com.daf360.payroll.modules.simulation.client.HrEmployeeClient.HrEmployeeDto;
import com.daf360.payroll.modules.simulation.client.HrServiceUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PeriodChecklistServiceTest {

    static final long PAYS = 179L;

    HrEmployeeClient hrEmployees = mock(HrEmployeeClient.class);
    HrPayrollInputsClient hrInputs = mock(HrPayrollInputsClient.class);
    PayrollResultRepository results = mock(PayrollResultRepository.class);
    EmployeePayrollConfigRepository configs = mock(EmployeePayrollConfigRepository.class);
    SalaryAdvanceInstallmentRepository installments = mock(SalaryAdvanceInstallmentRepository.class);
    SalaryAdvanceRepository advances = mock(SalaryAdvanceRepository.class);
    PayslipGrossService payslips = mock(PayslipGrossService.class);
    PayrollLeaveSettingsService leave = mock(PayrollLeaveSettingsService.class);
    UsersRefRepository users = mock(UsersRefRepository.class);
    PeriodChecklistService svc = new PeriodChecklistService(hrEmployees, hrInputs, results, configs,
            installments, advances, payslips, leave, users);

    static HrEmployeeDto emp(long id) {
        return new HrEmployeeDto(id, PAYS, "CDI", "G1", "D", BigDecimal.TEN, null, null);
    }

    static PayrollResult result(long emp, boolean ok, int calcAt) {
        PayrollResult r = new PayrollResult();
        r.setId((long) calcAt);
        r.setEmployeeId(emp);
        r.setConvergenceOk(ok);
        return r;
    }

    static UsersRef user(long id, String name) {
        UsersRef u = new UsersRef();
        ReflectionTestUtils.setField(u, "id", id);
        u.setFullName(name);
        return u;
    }

    @BeforeEach void defaults() {
        when(hrEmployees.fetchActiveEmployeesOrThrow(PAYS)).thenReturn(List.of(emp(1), emp(2), emp(3)));
        when(results.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 11))
                .thenReturn(List.of(result(1, true, 1), result(2, true, 2), result(3, true, 3)));
        when(configs.findByProfileUserIdIn(anyCollection())).thenAnswer(i -> {
            return ((java.util.Collection<Long>) i.getArgument(0)).stream().map(id -> {
                EmployeePayrollConfig c = new EmployeePayrollConfig();
                c.setProfileUserId(id);
                return c;
            }).toList();
        });
        when(leave.periodFor(PAYS, 2026, 11)).thenReturn(new PayrollLeaveSettingsService.PayPeriod(
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 1, null));
        when(hrInputs.pending(any(), any(), any())).thenReturn(Optional.of(new HrPayrollInputsClient.PendingCounts(0, 0, 0)));
        when(installments.findPlannedFor(PAYS, 2026, 11)).thenReturn(List.of());
        when(payslips.monthGross(PAYS, 2026, 11)).thenReturn(new PayslipGrossService.MonthGross(BigDecimal.TEN, 3, 1));
        when(users.findAllById(any())).thenAnswer(i -> ((Iterable<Long>) i.getArgument(0)) == null ? List.of()
                : java.util.stream.StreamSupport.stream(((Iterable<Long>) i.getArgument(0)).spliterator(), false)
                    .map(id -> user(id, "Nom " + id)).toList());
    }

    Item item(String code) {
        return svc.checklist(PAYS, 2026, 11).items().stream().filter(i -> i.code().equals(code)).findFirst().orElseThrow();
    }

    @Test void allClearGivesSixOkItemsInSpecOrder() {
        var items = svc.checklist(PAYS, 2026, 11).items();
        assertThat(items).extracting(Item::code).containsExactly("EMPLOYEES_WITHOUT_RESULT", "EMPLOYEES_WITHOUT_CONFIG",
                "CONVERGENCE_FAILURES", "PENDING_RH_REQUESTS", "ADVANCES_NOT_SETTLED", "PAYSLIPS_NOT_IMPORTED");
        assertThat(items).extracting(Item::status).containsOnly("OK");
        assertThat(items).extracting(Item::severity).containsExactly("WARNING", "WARNING", "WARNING", "WARNING", "INFO", "INFO");
    }

    @Test void employeesWithoutResultAreListedByName() {
        when(results.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 11)).thenReturn(List.of(result(1, true, 1)));
        Item i = item("EMPLOYEES_WITHOUT_RESULT");
        assertThat(i.status()).isEqualTo("ISSUE");
        assertThat(i.count()).isEqualTo(2);
        assertThat(i.details()).containsExactly("Nom 2", "Nom 3");
    }

    @Test void detailsAreCappedAtTwenty() {
        when(hrEmployees.fetchActiveEmployeesOrThrow(PAYS)).thenReturn(IntStream.rangeClosed(1, 30).mapToObj(n -> emp(n)).toList());
        when(results.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 11)).thenReturn(List.of());
        Item i = item("EMPLOYEES_WITHOUT_RESULT");
        assertThat(i.count()).isEqualTo(30);
        assertThat(i.details()).hasSize(20);
    }

    @Test void employeesWithoutConfig() {
        when(configs.findByProfileUserIdIn(anyCollection())).thenAnswer(i -> {
            EmployeePayrollConfig c = new EmployeePayrollConfig();
            c.setProfileUserId(1L);
            return List.of(c);
        });
        Item i = item("EMPLOYEES_WITHOUT_CONFIG");
        assertThat(i.status()).isEqualTo("ISSUE");
        assertThat(i.count()).isEqualTo(2);
        assertThat(i.details()).containsExactly("Nom 2", "Nom 3");
    }

    @Test void convergenceFailuresUseTheLatestResultOnly() {
        // employee 2: old failing row superseded by a newer converged one; employee 3 still failing
        when(results.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 11)).thenReturn(List.of(
                result(1, true, 1), result(2, false, 2), result(2, true, 5), result(3, false, 3)));
        Item i = item("CONVERGENCE_FAILURES");
        assertThat(i.status()).isEqualTo("ISSUE");
        assertThat(i.count()).isEqualTo(1);
        assertThat(i.details()).containsExactly("Nom 3");
    }

    @Test void pendingRequestsSumTheThreeCounts() {
        when(hrInputs.pending(PAYS, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)))
                .thenReturn(Optional.of(new HrPayrollInputsClient.PendingCounts(2, 1, 1)));
        Item i = item("PENDING_RH_REQUESTS");
        assertThat(i.status()).isEqualTo("ISSUE");
        assertThat(i.count()).isEqualTo(4);
        assertThat(i.details()).hasSize(3);
    }

    @Test void advancesNotSettledCountsPlannedInstalments() {
        SalaryAdvanceInstallment a = new SalaryAdvanceInstallment();
        a.setSalaryAdvanceId(10L);
        SalaryAdvance adv = new SalaryAdvance();
        adv.setId(10L);
        adv.setProfileUserId(2L);
        when(installments.findPlannedFor(PAYS, 2026, 11)).thenReturn(List.of(a));
        when(advances.findAllById(any())).thenReturn(List.of(adv));
        Item i = item("ADVANCES_NOT_SETTLED");
        assertThat(i.status()).isEqualTo("ISSUE");
        assertThat(i.count()).isEqualTo(1);
        assertThat(i.details()).containsExactly("Nom 2");
    }

    @Test void noPayslipIsAnIssue() {
        when(payslips.monthGross(PAYS, 2026, 11)).thenReturn(new PayslipGrossService.MonthGross(null, 0, 0));
        Item i = item("PAYSLIPS_NOT_IMPORTED");
        assertThat(i.status()).isEqualTo("ISSUE");
        assertThat(i.count()).isZero();
    }

    @Test void hrDownMakesEmployeeChecksUnknownButOthersStillRun() {
        when(hrEmployees.fetchActiveEmployeesOrThrow(PAYS)).thenThrow(new HrServiceUnavailableException("down", null));
        assertThat(item("EMPLOYEES_WITHOUT_RESULT").status()).isEqualTo("UNKNOWN");
        assertThat(item("EMPLOYEES_WITHOUT_RESULT").count()).isNull();
        assertThat(item("EMPLOYEES_WITHOUT_CONFIG").status()).isEqualTo("UNKNOWN");
        assertThat(item("CONVERGENCE_FAILURES").status()).isEqualTo("OK");
        assertThat(item("PAYSLIPS_NOT_IMPORTED").status()).isEqualTo("OK");
    }

    @Test void pendingUnreachableIsUnknown() {
        when(hrInputs.pending(any(), any(), any())).thenReturn(Optional.empty());
        Item i = item("PENDING_RH_REQUESTS");
        assertThat(i.status()).isEqualTo("UNKNOWN");
        assertThat(i.count()).isNull();
    }

    @Test void resultsAndAdvancesAndPayslipsFailuresAreUnknown() {
        when(results.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 11)).thenThrow(new RuntimeException("db"));
        when(installments.findPlannedFor(PAYS, 2026, 11)).thenThrow(new RuntimeException("db"));
        when(payslips.monthGross(PAYS, 2026, 11)).thenThrow(new RuntimeException("db"));
        assertThat(item("EMPLOYEES_WITHOUT_RESULT").status()).isEqualTo("UNKNOWN");
        assertThat(item("CONVERGENCE_FAILURES").status()).isEqualTo("UNKNOWN");
        assertThat(item("ADVANCES_NOT_SETTLED").status()).isEqualTo("UNKNOWN");
        assertThat(item("PAYSLIPS_NOT_IMPORTED").status()).isEqualTo("UNKNOWN");
    }
}

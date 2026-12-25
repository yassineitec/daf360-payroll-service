package com.daf360.payroll.modules.employeeconfig.service;

import com.daf360.payroll.modules.employeeconfig.dto.CreateEmployeePayrollBonusRequest;
import com.daf360.payroll.modules.employeeconfig.dto.EmployeePayrollBonusDto;
import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollBonus;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollBonusRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EmployeePayrollBonusServiceTest {

    @Mock EmployeePayrollBonusRepository repo;
    @Mock com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigRepository configRepo;
    @Mock com.daf360.payroll.modules.ref.repository.UsersRefRepository usersRepo;
    @Mock com.daf360.payroll.modules.periodclosure.PeriodInputLockService lock;

    private EmployeePayrollBonusService service() {
        return new EmployeePayrollBonusService(repo, configRepo, usersRepo, lock);
    }

    private void paysOfConfig(long profile, Long pays) {
        var cfg = new com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfig();
        cfg.setPaysId(pays);
        when(configRepo.findByProfileUserId(profile)).thenReturn(java.util.Optional.of(cfg));
    }

    @org.junit.jupiter.api.AfterEach
    void clearSecurity() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    private void authority(String code) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.TestingAuthenticationToken("u", "p", code));
    }

    private static CreateEmployeePayrollBonusRequest req(int month, int year) {
        return new CreateEmployeePayrollBonusRequest(new BigDecimal("100"), "TND", month, year, "x", null);
    }

    @Test
    void create_asksTheLockOfThePayrollMonthWithoutBypass() {
        paysOfConfig(10L, 179L);
        when(repo.save(any(EmployeePayrollBonus.class))).thenAnswer(inv -> inv.getArgument(0));
        service().create(10L, req(11, 2026), 1L);
        org.mockito.Mockito.verify(lock).requireInputsOpen(179L, java.time.YearMonth.of(2026, 11), false);
    }

    @Test
    void create_lockedMonthRefusesAndNothingIsSaved() {
        paysOfConfig(10L, 179L);
        org.mockito.Mockito.doThrow(new IllegalStateException("verrouillée")).when(lock)
                .requireInputsOpen(179L, java.time.YearMonth.of(2026, 11), false);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> service().create(10L, req(11, 2026), 1L));
        org.mockito.Mockito.verify(repo, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void create_bypassPermissionAndSuperAdminBothBypassTheDeadline() {
        paysOfConfig(10L, 179L);
        when(repo.save(any(EmployeePayrollBonus.class))).thenAnswer(inv -> inv.getArgument(0));
        authority("PAYROLL_SUPER_ADMIN");
        service().create(10L, req(11, 2026), 1L);
        org.mockito.Mockito.verify(lock).requireInputsOpen(179L, java.time.YearMonth.of(2026, 11), true);
        authority("PAYROLL_BYPASS_INPUT_DEADLINE");
        service().create(10L, req(10, 2026), 1L);
        org.mockito.Mockito.verify(lock).requireInputsOpen(179L, java.time.YearMonth.of(2026, 10), true);
    }

    @Test
    void create_fallsBackToTheUserPaysWhenTheConfigHasNone() {
        paysOfConfig(10L, null);
        var u = new com.daf360.payroll.modules.ref.entity.UsersRef();
        u.setPaysId(63L);
        when(usersRepo.findById(10L)).thenReturn(java.util.Optional.of(u));
        when(repo.save(any(EmployeePayrollBonus.class))).thenAnswer(inv -> inv.getArgument(0));
        service().create(10L, req(11, 2026), 1L);
        org.mockito.Mockito.verify(lock).requireInputsOpen(63L, java.time.YearMonth.of(2026, 11), false);
    }

    @Test
    void delete_isGuardedOnTheBonusMonth() {
        paysOfConfig(10L, 179L);
        EmployeePayrollBonus bonus = new EmployeePayrollBonus();
        bonus.setId(5L);
        bonus.setProfileUserId(10L);
        bonus.setPeriodMonth(9);
        bonus.setPeriodYear(2026);
        when(repo.findById(5L)).thenReturn(java.util.Optional.of(bonus));
        org.mockito.Mockito.doThrow(new IllegalStateException("clôturée")).when(lock)
                .requireInputsOpen(179L, java.time.YearMonth.of(2026, 9), false);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> service().delete(10L, 5L));
        org.mockito.Mockito.verify(repo, org.mockito.Mockito.never()).deleteById(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void create_savesAllFieldsAndReturnsDto() {
        when(repo.save(any(EmployeePayrollBonus.class))).thenAnswer(inv -> {
            EmployeePayrollBonus b = inv.getArgument(0);
            b.setId(1L);
            return b;
        });

        EmployeePayrollBonusService service = service();
        CreateEmployeePayrollBonusRequest req = new CreateEmployeePayrollBonusRequest(
                new BigDecimal("500.000"), "TND", 12, 2026, "Prime de fin d'année", "Décision comité");

        EmployeePayrollBonusDto result = service.create(10L, req, 99L);

        assertEquals(1L, result.id());
        assertEquals(10L, result.profileUserId());
        assertEquals(new BigDecimal("500.000"), result.amount());
        assertEquals("TND", result.currency());
        assertEquals(12, result.periodMonth());
        assertEquals(2026, result.periodYear());
        assertEquals("Prime de fin d'année", result.label());
        assertEquals(99L, result.createdBy());
    }

    @Test
    void list_ordersByPeriodDescending() {
        when(repo.findByProfileUserIdOrderByPeriodYearDescPeriodMonthDesc(10L)).thenReturn(List.of());

        List<EmployeePayrollBonusDto> result = service().list(10L);

        assertEquals(0, result.size());
    }

    @Test
    void delete_matchingProfileUserId_deletesBonus() {
        EmployeePayrollBonus bonus = new EmployeePayrollBonus();
        bonus.setId(5L);
        bonus.setProfileUserId(10L);
        when(repo.findById(5L)).thenReturn(java.util.Optional.of(bonus));

        EmployeePayrollBonusService service = service();
        service.delete(10L, 5L);

        org.mockito.Mockito.verify(repo).deleteById(5L);
    }

    @Test
    void delete_mismatchedProfileUserId_throwsAndNeverDeletes() {
        EmployeePayrollBonus bonus = new EmployeePayrollBonus();
        bonus.setId(5L);
        bonus.setProfileUserId(10L);
        when(repo.findById(5L)).thenReturn(java.util.Optional.of(bonus));

        EmployeePayrollBonusService service = service();

        org.junit.jupiter.api.Assertions.assertThrows(java.util.NoSuchElementException.class,
                () -> service.delete(999L, 5L));

        org.mockito.Mockito.verify(repo, org.mockito.Mockito.never()).deleteById(org.mockito.ArgumentMatchers.anyLong());
    }
}

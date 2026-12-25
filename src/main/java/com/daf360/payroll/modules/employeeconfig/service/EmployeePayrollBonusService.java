package com.daf360.payroll.modules.employeeconfig.service;

import com.daf360.payroll.modules.employeeconfig.dto.CreateEmployeePayrollBonusRequest;
import com.daf360.payroll.modules.employeeconfig.dto.EmployeePayrollBonusDto;
import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollBonus;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollBonusRepository;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigRepository;
import com.daf360.payroll.modules.periodclosure.PeriodInputLockService;
import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.security.PaysScopeGuard;
import com.daf360.payroll.security.PermissionCatalog;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;

/**
 * "Primes exceptionnelles" — one-off, per-employee bonuses. Record only: not fed into
 * PayrollSimulatorService/TopologicalEvaluator (see
 * docs/superpowers/specs/2026-09-23-employee-config-enhancements-design.md, Non-Goals).
 * Added or deleted, never edited in place.
 */
@Service
public class EmployeePayrollBonusService {

    private final EmployeePayrollBonusRepository repo;

    private final EmployeePayrollConfigRepository configRepo;
    private final UsersRefRepository usersRepo;
    private final PeriodInputLockService inputLock;

    public EmployeePayrollBonusService(EmployeePayrollBonusRepository repo,
                                       EmployeePayrollConfigRepository configRepo,
                                       UsersRefRepository usersRepo,
                                       PeriodInputLockService inputLock) {
        this.repo = repo;
        this.configRepo = configRepo;
        this.usersRepo = usersRepo;
        this.inputLock = inputLock;
    }

    /** Input-deadline guard (steps 2-3 §1.3): the bonus month must still accept inputs. */
    private void requireMonthOpen(Long profileUserId, Integer month, Integer year) {
        if (month == null || year == null) return;
        inputLock.requireInputsOpen(paysOf(profileUserId), YearMonth.of(year, month),
                PaysScopeGuard.hasAuthority(PermissionCatalog.BYPASS_INPUT_DEADLINE));
    }

    /** The employee's payroll-config country, else the HR user's. */
    private Long paysOf(Long profileUserId) {
        return configRepo.findByProfileUserId(profileUserId)
                .map(c -> c.getPaysId())
                .orElseGet(() -> usersRepo.findById(profileUserId).map(UsersRef::getPaysId).orElse(null));
    }

    public List<EmployeePayrollBonusDto> list(Long profileUserId) {
        return repo.findByProfileUserIdOrderByPeriodYearDescPeriodMonthDesc(profileUserId).stream()
                .map(this::toDto)
                .toList();
    }

    public EmployeePayrollBonusDto create(Long profileUserId, CreateEmployeePayrollBonusRequest req, Long createdBy) {
        requireMonthOpen(profileUserId, req.periodMonth(), req.periodYear());
        EmployeePayrollBonus entity = new EmployeePayrollBonus();
        entity.setProfileUserId(profileUserId);
        entity.setAmount(req.amount());
        entity.setCurrency(req.currency());
        entity.setPeriodMonth(req.periodMonth());
        entity.setPeriodYear(req.periodYear());
        entity.setLabel(req.label());
        entity.setComment(req.comment());
        entity.setCreatedBy(createdBy);
        entity.setCreatedAt(OffsetDateTime.now());
        return toDto(repo.save(entity));
    }

    public void delete(Long profileUserId, Long bonusId) {
        EmployeePayrollBonus bonus = repo.findById(bonusId)
                .filter(b -> b.getProfileUserId().equals(profileUserId))
                .orElseThrow(() -> new java.util.NoSuchElementException("Prime introuvable : " + bonusId));
        requireMonthOpen(profileUserId, bonus.getPeriodMonth(), bonus.getPeriodYear());
        repo.deleteById(bonus.getId());
    }

    private EmployeePayrollBonusDto toDto(EmployeePayrollBonus e) {
        return new EmployeePayrollBonusDto(
                e.getId(), e.getProfileUserId(), e.getAmount(), e.getCurrency(),
                e.getPeriodMonth(), e.getPeriodYear(), e.getLabel(), e.getComment(),
                e.getCreatedBy(), e.getCreatedAt());
    }
}

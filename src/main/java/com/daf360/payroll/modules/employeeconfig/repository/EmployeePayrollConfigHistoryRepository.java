package com.daf360.payroll.modules.employeeconfig.repository;

import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfigHistory;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EmployeePayrollConfigHistoryRepository extends JpaRepository<EmployeePayrollConfigHistory, Long> {
    List<EmployeePayrollConfigHistory> findByProfileUserIdOrderByChangedAtDesc(Long profileUserId);

    /** The country's latest changes, newest first — the admin change log. */
    List<EmployeePayrollConfigHistory> findByPaysIdOrderByChangedAtDesc(Long paysId, Pageable page);

    /** Même liste, départagée par id : lecture par lots stable (journal entier d'Admin › Journal). */
    List<EmployeePayrollConfigHistory> findByPaysIdOrderByChangedAtDescIdDesc(Long paysId, Pageable page);
}

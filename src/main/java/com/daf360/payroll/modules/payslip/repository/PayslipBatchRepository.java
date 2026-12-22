package com.daf360.payroll.modules.payslip.repository;

import com.daf360.payroll.modules.payslip.entity.PayslipBatch;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PayslipBatchRepository extends JpaRepository<PayslipBatch, Long> {

    List<PayslipBatch> findAllByOrderByCreatedAtDescIdDesc(Pageable page);

    List<PayslipBatch> findByPaysIdInOrderByCreatedAtDescIdDesc(Collection<Long> paysIds, Pageable page);

    Optional<PayslipBatch> findFirstByActivityRef(String activityRef);

    List<PayslipBatch> findByPaysIdAndPeriodYearAndPeriodMonth(Long paysId, Integer periodYear, Integer periodMonth);
}

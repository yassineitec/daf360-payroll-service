package com.daf360.payroll.modules.payslip.repository;

import com.daf360.payroll.modules.payslip.entity.PayslipLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface PayslipLineRepository extends JpaRepository<PayslipLine, Long> {

    List<PayslipLine> findByBatchIdInOrderByBatchIdAscPageNumberAsc(Collection<Long> batchIds);
}

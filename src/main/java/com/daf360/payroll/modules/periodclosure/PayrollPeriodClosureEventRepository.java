package com.daf360.payroll.modules.periodclosure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PayrollPeriodClosureEventRepository extends JpaRepository<PayrollPeriodClosureEvent, Long> {

    List<PayrollPeriodClosureEvent> findByClosureIdOrderByCreatedAtDescIdDesc(Long closureId);
}

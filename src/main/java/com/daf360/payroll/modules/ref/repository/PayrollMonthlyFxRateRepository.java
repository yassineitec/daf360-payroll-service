package com.daf360.payroll.modules.ref.repository;

import com.daf360.payroll.modules.ref.entity.PayrollMonthlyFxRate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PayrollMonthlyFxRateRepository extends JpaRepository<PayrollMonthlyFxRate, Long> {

    Optional<PayrollMonthlyFxRate> findByCurrencyCodeAndPeriodYearAndPeriodMonth(String currencyCode, int periodYear, int periodMonth);

    List<PayrollMonthlyFxRate> findByCurrencyCode(String currencyCode);

    List<PayrollMonthlyFxRate> findByPeriodYearAndPeriodMonth(int periodYear, int periodMonth);

}

package com.daf360.payroll.modules.periodclosure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;

public interface PayrollPeriodNotificationRepository extends JpaRepository<PayrollPeriodNotification, Long> {

    boolean existsByPaysIdAndPeriodYearAndPeriodMonthAndKindAndSentOn(
            Long paysId, Integer year, Integer month, String kind, LocalDate sentOn);
}

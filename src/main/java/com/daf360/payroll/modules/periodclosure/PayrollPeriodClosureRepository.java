package com.daf360.payroll.modules.periodclosure;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface PayrollPeriodClosureRepository extends JpaRepository<PayrollPeriodClosure, Long> {

    Optional<PayrollPeriodClosure> findByPaysIdAndPeriodYearAndPeriodMonth(Long paysId, Integer year, Integer month);

    List<PayrollPeriodClosure> findByPaysIdAndPeriodYear(Long paysId, Integer year);

    /**
     * Automatic close, only if still OPEN: returns 1 when this call closed it, 0 when someone
     * (or a previous run) already did — so a re-run never writes a second AUTO_CLOSED event.
     * A bulk UPDATE skips @PreUpdate: updated_at is set here.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PayrollPeriodClosure c SET c.status = 'CLOSED', c.closedAt = :now, c.closedBy = null, "
         + "c.closedAuto = true, c.updatedAt = :now WHERE c.id = :id AND c.status = 'OPEN'")
    int autoCloseIfOpen(@Param("id") Long id, @Param("now") OffsetDateTime now);
}

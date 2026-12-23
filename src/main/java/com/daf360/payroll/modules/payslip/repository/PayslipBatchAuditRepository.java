package com.daf360.payroll.modules.payslip.repository;

import com.daf360.payroll.modules.payslip.entity.PayslipBatchAudit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Journal des lots (V34). Un lot remplacé = absent de payslip_batches et nommé dans
 * replaced_batch_id ; sa ligne d'audit la plus récente donne son contenu et son remplaçant.
 */
public interface PayslipBatchAuditRepository extends JpaRepository<PayslipBatchAudit, Long> {

    String REPLACED = """
            SELECT a.* FROM dbo.payslip_batch_audit a
             WHERE a.replaced_batch_id IS NOT NULL
               AND a.id = (SELECT MAX(b.id) FROM dbo.payslip_batch_audit b WHERE b.replaced_batch_id = a.replaced_batch_id)
               AND NOT EXISTS (SELECT 1 FROM dbo.payslip_batches p WHERE p.id = a.replaced_batch_id)
            """;

    /** Dernière ligne de chaque lot remplacé, tous pays. */
    @Query(value = REPLACED, nativeQuery = true)
    List<PayslipBatchAudit> findReplaced();

    /** Dernière ligne de chaque lot remplacé, pour ces pays. */
    @Query(value = REPLACED + " AND a.pays_id IN (:paysIds)", nativeQuery = true)
    List<PayslipBatchAudit> findReplacedByPays(@Param("paysIds") Collection<Long> paysIds);

    /** Dernière ligne d'un lot remplacé. */
    @Query(value = REPLACED + " AND a.replaced_batch_id = :batchId", nativeQuery = true)
    Optional<PayslipBatchAudit> findReplaced(@Param("batchId") Long batchId);

    /** Lot remplacé enregistré avec cette activityRef (envoi relancé), s'il existe. */
    @Query(value = REPLACED + " AND JSON_VALUE(a.snapshot, '$.activityRef') = :ref", nativeQuery = true)
    List<PayslipBatchAudit> findReplacedByActivityRef(@Param("ref") String activityRef);

    /** Toutes les actions d'un pays pour un mois, de la plus récente à la plus ancienne. */
    List<PayslipBatchAudit> findByPaysIdAndPeriodYearAndPeriodMonthOrderByIdDesc(Long paysId, Integer periodYear, Integer periodMonth);
}

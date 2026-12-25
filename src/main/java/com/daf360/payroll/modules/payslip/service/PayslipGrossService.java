package com.daf360.payroll.modules.payslip.service;

import com.daf360.payroll.modules.payslip.entity.PayslipBatch;
import com.daf360.payroll.modules.payslip.entity.PayslipLine;
import com.daf360.payroll.modules.payslip.repository.PayslipBatchRepository;
import com.daf360.payroll.modules.payslip.repository.PayslipLineRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A month's payroll (masse salariale) from the imported payslips -- the P&amp;L "Salary Costs"
 * rule (decided 2026-12-22):
 * <ul>
 *   <li>only the batches imported for that pays and month;</li>
 *   <li>only pages read successfully ({@code SUCCESS}: the matricule matched an employee
 *       profile's {@code payroll_matricule});</li>
 *   <li>the page's {@code gross_salary};</li>
 *   <li>each matricule counts once: when a month was imported again, the most recent batch
 *       wins, so a re-import never doubles the payroll.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class PayslipGrossService {

    static final String SUCCESS = "SUCCESS";

    private final PayslipBatchRepository batches;
    private final PayslipLineRepository lines;

    /** @param grossTotal null when no SUCCESS page of the month has a gross salary;
     *  netTotal / contributionsTotal: same kept pages, null when none carries the value. */
    public record MonthGross(BigDecimal grossTotal, int employeeCount, int batchCount,
                             BigDecimal netTotal, BigDecimal contributionsTotal) {}

    @Transactional(readOnly = true)
    public MonthGross monthGross(Long paysId, int year, int month) {
        // One current batch per pays + month since V33 (UX_payslip_batch_period); replaced
        // batches live in payslip_batches_archive and never count.
        List<PayslipBatch> found = batches.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .stream().toList();
        if (found.isEmpty()) return new MonthGross(null, 0, 0, null, null);
        List<PayslipLine> rows = lines.findByBatchIdInOrderByBatchIdAscPageNumberAsc(
                found.stream().map(PayslipBatch::getId).toList());
        return compute(found, rows);
    }

    /** Pure rule, see the class comment. */
    static MonthGross compute(List<PayslipBatch> found, List<PayslipLine> rows) {
        // Most recent batch first: created_at, then id for batches saved in the same instant.
        Map<Long, Integer> rank = new HashMap<>();
        List<PayslipBatch> ordered = found.stream()
                .sorted(Comparator.comparing(PayslipBatch::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(PayslipBatch::getId).reversed())
                .toList();
        for (int i = 0; i < ordered.size(); i++) rank.put(ordered.get(i).getId(), i);

        Map<String, PayslipLine> byMatricule = new HashMap<>();
        for (PayslipLine l : rows) {
            if (!SUCCESS.equals(l.getStatus()) || l.getGrossSalary() == null) continue;
            String m = l.getMatricule() == null ? null : l.getMatricule().trim().toUpperCase(Locale.ROOT);
            if (m == null || m.isEmpty()) continue;
            PayslipLine kept = byMatricule.get(m);
            if (kept == null || rank.getOrDefault(l.getBatchId(), Integer.MAX_VALUE)
                    < rank.getOrDefault(kept.getBatchId(), Integer.MAX_VALUE)) {
                byMatricule.put(m, l);
            }
        }
        BigDecimal total = null, net = null, contrib = null;
        for (PayslipLine l : byMatricule.values()) {
            total = add(total, l.getGrossSalary());
            net = add(net, l.getNetPay());
            contrib = add(contrib, l.getTotalContributions());
        }
        return new MonthGross(total, byMatricule.size(), found.size(), net, contrib);
    }

    private static BigDecimal add(BigDecimal a, BigDecimal b) {
        return b == null ? a : a == null ? b : a.add(b);
    }
}

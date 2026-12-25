package com.daf360.payroll.modules.payslip.service;

import com.daf360.payroll.modules.payslip.entity.PayslipBatch;
import com.daf360.payroll.modules.payslip.entity.PayslipLine;
import com.daf360.payroll.modules.payslip.service.PayslipGrossService.MonthGross;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PayslipGrossServiceTest {

    private static PayslipBatch batch(long id, String createdAt) {
        PayslipBatch b = new PayslipBatch();
        b.setId(id);
        b.setCreatedAt(OffsetDateTime.parse(createdAt));
        return b;
    }

    private static PayslipLine line(long batchId, String matricule, String status, String gross) {
        PayslipLine l = new PayslipLine();
        l.setBatchId(batchId);
        l.setMatricule(matricule);
        l.setStatus(status);
        l.setGrossSalary(gross == null ? null : new BigDecimal(gross));
        return l;
    }

    private static PayslipLine line(long batchId, String matricule, String status,
                                    String gross, String net, String contrib) {
        PayslipLine l = line(batchId, matricule, status, gross);
        l.setNetPay(new BigDecimal(net));
        l.setTotalContributions(new BigDecimal(contrib));
        return l;
    }

    @Test
    void compute_sumsNetAndContributions_onTheSameDedupedPages() {
        MonthGross g = PayslipGrossService.compute(
                List.of(batch(1, "2026-12-01T10:00:00Z"), batch(2, "2026-12-02T10:00:00Z")),
                List.of(line(1, "M1", "SUCCESS", "1000", "800", "90"),   // replaced by the newer batch
                        line(2, "M1", "SUCCESS", "1100", "880", "99"),
                        line(2, "M2", "SUCCESS", "2000", "1600", "180"),
                        line(2, "M3", "FAILED", "5000", "4000", "450")));
        assertThat(g.grossTotal()).isEqualByComparingTo("3100");
        assertThat(g.netTotal()).isEqualByComparingTo("2480");
        assertThat(g.contributionsTotal()).isEqualByComparingTo("279");
        assertThat(g.employeeCount()).isEqualTo(2);
    }

    @Test
    void sumsOnlySuccessPagesGross() {
        MonthGross g = PayslipGrossService.compute(
                List.of(batch(1, "2026-12-20T10:00:00Z")),
                List.of(line(1, "1001", "SUCCESS", "2000.500"),
                        line(1, "1002", "SUCCESS", "1500.000"),
                        line(1, "1003", "UNIDENTIFIED", "900.000"),
                        line(1, "1004", "ERROR", "800.000"),
                        line(1, "1001", "DUPLICATE", "2000.500"),
                        line(1, null, "SUCCESS", "700.000")));
        assertThat(g.grossTotal()).isEqualByComparingTo("3500.500");
        assertThat(g.employeeCount()).isEqualTo(2);
        assertThat(g.batchCount()).isEqualTo(1);
    }

    @Test
    void reimportedMonthCountsEachMatriculeOnceLatestBatchWins() {
        MonthGross g = PayslipGrossService.compute(
                List.of(batch(1, "2026-12-20T10:00:00Z"), batch(2, "2026-12-21T09:00:00Z")),
                List.of(line(1, "1001", "SUCCESS", "2000.000"),
                        line(1, "1002", "SUCCESS", "1500.000"),
                        line(2, " 1001 ", "SUCCESS", "2100.000")));
        // 1001 from the newer batch 2 (2100), 1002 only in batch 1 (1500).
        assertThat(g.grossTotal()).isEqualByComparingTo("3600.000");
        assertThat(g.employeeCount()).isEqualTo(2);
        assertThat(g.batchCount()).isEqualTo(2);
    }

    @Test
    void nullTotalWhenNoSuccessPage() {
        MonthGross g = PayslipGrossService.compute(
                List.of(batch(1, "2026-12-20T10:00:00Z")),
                List.of(line(1, "1003", "UNIDENTIFIED", "900.000")));
        assertThat(g.grossTotal()).isNull();
        assertThat(g.employeeCount()).isZero();
        assertThat(g.batchCount()).isEqualTo(1);
    }
}

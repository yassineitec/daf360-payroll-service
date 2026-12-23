package com.daf360.payroll.modules.payslip.service;

import com.daf360.payroll.modules.payslip.entity.PayslipBatchFields;
import com.daf360.payroll.modules.payslip.entity.PayslipLineFields;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Contenu complet d'un lot et de ses fiches, gardé en JSON dans payslip_batch_audit.snapshot
 * quand le lot sort de payslip_batches (V34). Mêmes noms que la reprise SQL de V34.
 */
public record PayslipBatchSnapshot(
        Long id, Long paysId, Integer periodYear, Integer periodMonth, String fileName, String activityRef,
        Integer totalPages, Integer successCount, Integer errorCount, Integer unidentifiedCount,
        Integer duplicateCount, Integer toVerifyCount,
        BigDecimal grossTotal, BigDecimal contributionsTotal, BigDecimal netTotal,
        Long createdBy, OffsetDateTime createdAt, List<Line> lines) {

    public record Line(Integer pageNumber, String matricule, String employeeFullName, String status, String readBy,
                       String sharePointUrl, String errorMessage,
                       BigDecimal grossSalary, BigDecimal totalContributions, BigDecimal netPay) {

        static Line of(PayslipLineFields l) {
            return new Line(l.getPageNumber(), l.getMatricule(), l.getEmployeeFullName(), l.getStatus(), l.getReadBy(),
                    l.getSharePointUrl(), l.getErrorMessage(), l.getGrossSalary(), l.getTotalContributions(), l.getNetPay());
        }

        void copyTo(PayslipLineFields l) {
            l.setPageNumber(pageNumber);
            l.setMatricule(matricule);
            l.setEmployeeFullName(employeeFullName);
            l.setStatus(status);
            l.setReadBy(readBy);
            l.setSharePointUrl(sharePointUrl);
            l.setErrorMessage(errorMessage);
            l.setGrossSalary(grossSalary);
            l.setTotalContributions(totalContributions);
            l.setNetPay(netPay);
        }
    }

    public List<Line> lines() {
        return lines == null ? List.of() : lines;
    }

    static PayslipBatchSnapshot of(PayslipBatchFields b, List<? extends PayslipLineFields> rows) {
        return new PayslipBatchSnapshot(b.getId(), b.getPaysId(), b.getPeriodYear(), b.getPeriodMonth(),
                b.getFileName(), b.getActivityRef(), b.getTotalPages(), b.getSuccessCount(), b.getErrorCount(),
                b.getUnidentifiedCount(), b.getDuplicateCount(), b.getToVerifyCount(),
                b.getGrossTotal(), b.getContributionsTotal(), b.getNetTotal(), b.getCreatedBy(), b.getCreatedAt(),
                rows.stream().map(Line::of).toList());
    }

    void copyTo(PayslipBatchFields b) {
        b.setId(id);
        b.setPaysId(paysId);
        b.setPeriodYear(periodYear);
        b.setPeriodMonth(periodMonth);
        b.setFileName(fileName);
        b.setActivityRef(activityRef);
        b.setTotalPages(totalPages);
        b.setSuccessCount(successCount);
        b.setErrorCount(errorCount);
        b.setUnidentifiedCount(unidentifiedCount);
        b.setDuplicateCount(duplicateCount);
        b.setToVerifyCount(toVerifyCount == null ? 0 : toVerifyCount);
        b.setGrossTotal(grossTotal);
        b.setContributionsTotal(contributionsTotal);
        b.setNetTotal(netTotal);
        b.setCreatedBy(createdBy);
        b.setCreatedAt(createdAt);
    }
}

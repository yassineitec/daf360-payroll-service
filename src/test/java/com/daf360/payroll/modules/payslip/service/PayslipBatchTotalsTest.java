package com.daf360.payroll.modules.payslip.service;

import com.daf360.payroll.modules.payslip.dto.PayslipBatchDtos.PageResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PayslipBatchTotalsTest {

    private static PageResult page(String status, String gross, String net) {
        return new PageResult(1, "9001", "TEXT", null, status, null, null,
                gross == null ? null : new BigDecimal(gross), null, net == null ? null : new BigDecimal(net));
    }

    @Test
    void sumsReadAmountsAndSkipsDuplicates() {
        List<PageResult> pages = List.of(
                page("SUCCESS", "1751.474", "1198.000"),
                page("UNIDENTIFIED", "2574.911", null),
                page("DUPLICATE", "1751.474", "1198.000"));
        assertThat(PayslipBatchRecordService.total(pages, PageResult::grossSalary))
                .isEqualByComparingTo("4326.385");
        assertThat(PayslipBatchRecordService.total(pages, PageResult::netPay))
                .isEqualByComparingTo("1198.000");
    }

    @Test
    void nullWhenNoPageHasTheAmount() {
        assertThat(PayslipBatchRecordService.total(List.of(page("SUCCESS", null, null)), PageResult::grossSalary))
                .isNull();
    }
}

package com.daf360.payroll.modules.payslip.controller;

import com.daf360.payroll.config.AppProperties;
import com.daf360.payroll.modules.payroll.entity.PayrollCountry;
import com.daf360.payroll.modules.payroll.repository.PayrollCountryRepository;
import com.daf360.payroll.modules.payslip.service.PayslipGrossService;
import com.daf360.payroll.modules.payslip.service.PayslipGrossService.MonthGross;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Service-to-service read of a month's payroll (masse salariale) from the imported payslips,
 * for facturation's P&amp;L "Salary Costs" row (31). Authenticated by the shared
 * {@code X-Internal-Key} secret; a missing or blank key fails closed with 403.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class InternalPayslipGrossController {

    private static final String HEADER = "X-Internal-Key";

    private final PayslipGrossService grossService;
    private final PayrollCountryRepository countryRepo;
    private final AppProperties appProperties;

    /**
     * @param grossTotal    sum of the payslips' gross salary, in {@code currency}; null when no
     *                      payslip of the month was imported
     * @param employeeCount distinct matricules counted
     * @param batchCount    batches imported for the month (any status)
     * @param netTotal      sum of the same pages' net pay; null when none carries it
     * @param contributionsTotal sum of the same pages' total contributions; null when none carries it
     */
    public record PayslipGross(Long paysId, int year, int month, BigDecimal grossTotal, String currency,
                               int employeeCount, int batchCount,
                               BigDecimal netTotal, BigDecimal contributionsTotal) {}

    /** GET /api/payroll/internal/payslip-gross?paysId=179&amp;year=2026&amp;month=12 */
    @GetMapping("/api/payroll/internal/payslip-gross")
    public PayslipGross payslipGross(
            @RequestParam Long paysId,
            @RequestParam int year,
            @RequestParam int month,
            @RequestHeader(value = HEADER, required = false) String key) {

        requireInternalKey(key);
        MonthGross g = grossService.monthGross(paysId, year, month);
        String currency = countryRepo.findByPaysId(paysId).map(PayrollCountry::getCurrencyCode).orElse(null);
        return new PayslipGross(paysId, year, month, g.grossTotal(), currency, g.employeeCount(), g.batchCount(),
                g.netTotal(), g.contributionsTotal());
    }

    private void requireInternalKey(String provided) {
        String expected = appProperties.getInternalApiKey();
        if (expected == null || expected.isBlank()) {
            log.warn("Internal API called but app.internal-api-key is not configured — denying.");
            throw new AccessDeniedException("Internal API disabled");
        }
        if (provided == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8))) {
            throw new AccessDeniedException("Invalid internal key");
        }
    }
}

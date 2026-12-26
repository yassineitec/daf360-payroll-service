package com.daf360.payroll.modules.employeeconfig.controller;

import com.daf360.payroll.config.AppProperties;
import com.daf360.payroll.modules.employeeconfig.dto.CdiConversionSalaryDto;
import com.daf360.payroll.modules.employeeconfig.dto.CdiConversionSalaryRequest;
import com.daf360.payroll.modules.employeeconfig.dto.HiringSalaryDto;
import com.daf360.payroll.modules.employeeconfig.dto.HiringSalaryRequest;
import com.daf360.payroll.modules.employeeconfig.service.EmployeePayrollConfigService;
import com.daf360.payroll.modules.employeeconfig.service.SalaryChangeRequestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Service-to-service: at the end of an onboarding, rh-service sends the net salary of the
 * accepted offer to become the employee's first salary. Never replaces an existing one. After a
 * CIVP → CDI conversion it sends the validated net salary, submitted as a change to approve.
 * Authenticated by the shared {@code X-Internal-Key} secret; missing or blank fails with 403.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class InternalHiringSalaryController {

    private static final String HEADER = "X-Internal-Key";

    private final EmployeePayrollConfigService service;
    private final SalaryChangeRequestService salaryChanges;
    private final AppProperties appProperties;

    /** {@code actorUserId}: the HR officer who completed the onboarding, shown in the history. */
    @PostMapping("/api/payroll/internal/employee-configs/{profileUserId}/hiring-salary")
    public HiringSalaryDto hiringSalary(@PathVariable Long profileUserId,
                                        @RequestParam Long actorUserId,
                                        @Valid @RequestBody HiringSalaryRequest req,
                                        @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        return service.saveHiringSalary(profileUserId, req, actorUserId);
    }

    /** {@code actorUserId}: the HR officer who converted the contract, shown as the submitter. */
    @PostMapping("/api/payroll/internal/salary-changes/{profileUserId}/cdi-conversion")
    public CdiConversionSalaryDto cdiConversionSalary(@PathVariable Long profileUserId,
                                                      @RequestParam Long actorUserId,
                                                      @Valid @RequestBody CdiConversionSalaryRequest req,
                                                      @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        return salaryChanges.submitCdiConversion(profileUserId, req, actorUserId);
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

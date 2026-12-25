package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.config.AppProperties;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

/**
 * Service-to-service reads of the payroll input lock (RH) and of a month's closure (facturation
 * P&amp;L). Authenticated by the shared {@code X-Internal-Key}; a missing or blank key fails closed
 * with 403. No user, so /api/payroll/internal/** is excluded from PaysIsolationInterceptor.
 */
@Slf4j
@RestController
public class InternalPeriodLockController {

    static final String HEADER = "X-Internal-Key";
    static final int MAX_RANGE_DAYS = 400;

    private final PeriodInputLockService lock;
    private final PayrollPeriodClosureRepository closures;
    private final AppProperties appProperties;
    private final PayrollPeriodSettingRepository settings;

    public InternalPeriodLockController(PeriodInputLockService lock, PayrollPeriodClosureRepository closures,
                                        AppProperties appProperties, PayrollPeriodSettingRepository settings) {
        this.lock = lock;
        this.closures = closures;
        this.appProperties = appProperties;
        this.settings = settings;
    }

    /**
     * plRequiresClosure: the country's V48 switch (true when the country has no settings row) —
     * false lets facturation close the P&amp;L period of this month even though payroll is open.
     */
    public record ClosureState(Long paysId, int year, int month, boolean closed, OffsetDateTime closedAt,
                               boolean closedAuto, boolean plRequiresClosure) {}

    /** GET /api/payroll/internal/period-lock?paysId=179&amp;from=2026-12-01&amp;to=2026-12-05 */
    @GetMapping("/api/payroll/internal/period-lock")
    public PeriodInputLockService.LockCheck periodLock(
            @RequestParam Long paysId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        if (from.isAfter(to)) throw new IllegalArgumentException("La date de début doit précéder la date de fin.");
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            throw new IllegalArgumentException("Plage trop longue (maximum " + MAX_RANGE_DAYS + " jours).");
        }
        return lock.check(paysId, from, to);
    }

    /** GET /api/payroll/internal/period-closure?paysId=179&amp;year=2026&amp;month=11 */
    @GetMapping("/api/payroll/internal/period-closure")
    @Transactional(readOnly = true)
    public ClosureState periodClosure(
            @RequestParam Long paysId,
            @RequestParam int year,
            @RequestParam int month,
            @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        if (month < 1 || month > 12) throw new IllegalArgumentException("Mois invalide (1 à 12).");
        boolean required = settings.findById(paysId).map(PayrollPeriodSetting::isPlRequiresPayrollClosure).orElse(true);
        return closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .filter(PayrollPeriodClosure::isClosed)
                .map(c -> new ClosureState(paysId, year, month, true, c.getClosedAt(), c.isClosedAuto(), required))
                .orElse(new ClosureState(paysId, year, month, false, null, false, required));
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

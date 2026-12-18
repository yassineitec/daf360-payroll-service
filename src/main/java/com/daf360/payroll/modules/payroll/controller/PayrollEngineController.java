package com.daf360.payroll.modules.payroll.controller;

import com.daf360.payroll.modules.calibration.entity.CalibrationImport;
import com.daf360.payroll.modules.calibration.entity.CalibrationImportLine;
import com.daf360.payroll.modules.calibration.entity.PrecisionKpiHistory;
import com.daf360.payroll.modules.calibration.service.CalibrationImportService;
import com.daf360.payroll.modules.calibration.service.KpiHistoryService;
import com.daf360.payroll.modules.calibration.service.ParameterSetWorkflowService;
import com.daf360.payroll.modules.payroll.dto.PayrollResultsSummaryDto;
import com.daf360.payroll.modules.payroll.dto.RunPayrollRequest;
import com.daf360.payroll.modules.payroll.dto.RunPayrollResponse;
import com.daf360.payroll.modules.payroll.entity.PayrollCountry;
import com.daf360.payroll.modules.payroll.entity.PayrollParamSet;
import com.daf360.payroll.modules.payroll.entity.PayrollResult;
import com.daf360.payroll.modules.payroll.entity.PayrollRubriqueDef;
import com.daf360.payroll.modules.payroll.orchestrator.PayrollOrchestrator;
import com.daf360.payroll.modules.payroll.repository.PayrollCountryRepository;
import com.daf360.payroll.modules.payroll.repository.PayrollResultRepository;
import com.daf360.payroll.modules.payroll.repository.PayrollRubriqueDefRepository;
import com.daf360.payroll.security.PermissionCatalog;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.format.annotation.DateTimeFormat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/payroll/engine")
public class PayrollEngineController {

    private final PayrollOrchestrator orchestrator;
    private final ParameterSetWorkflowService workflowService;
    private final CalibrationImportService calibrationService;
    private final KpiHistoryService kpiService;
    private final PayrollCountryRepository countryRepo;
    private final PayrollRubriqueDefRepository rubriqueRepo;
    private final PayrollResultRepository resultRepo;
    private final com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService monthlyFx;

    /** Journal « Activité » d'Admin › Paramètres moteur : le circuit de validation. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder configHistory;

    private PayrollParamSet recordStep(String action, PayrollParamSet ps) {
        if (configHistory != null && ps != null) {
            Long paysId = countryRepo.findById(ps.getCountryId()).map(PayrollCountry::getPaysId).orElse(null);
            configHistory.record(com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.ENGINE_PARAM_SET,
                    ps.getId(), paysId, "v" + ps.getVersionNumber(), action,
                    java.util.List.of(new com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.Change(
                            "status", null, null, ps.getStatus())), null, true);
        }
        return ps;
    }

    /** Who runs the engine — stamped on the result (« Activité » of /payroll/engine-results/:id). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.daf360.payroll.modules.ref.service.UserContextService userContext;

    public PayrollEngineController(PayrollOrchestrator orchestrator,
                                    ParameterSetWorkflowService workflowService,
                                    CalibrationImportService calibrationService,
                                    KpiHistoryService kpiService,
                                    PayrollCountryRepository countryRepo,
                                    PayrollRubriqueDefRepository rubriqueRepo,
                                    PayrollResultRepository resultRepo,
                                    com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService monthlyFx) {
        this.orchestrator = orchestrator;
        this.workflowService = workflowService;
        this.calibrationService = calibrationService;
        this.kpiService = kpiService;
        this.countryRepo = countryRepo;
        this.rubriqueRepo = rubriqueRepo;
        this.resultRepo = resultRepo;
        this.monthlyFx = monthlyFx;
    }

    // ── Engine run ────────────────────────────────────────────────────────────

    @PostMapping("/run")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.RUN_ENGINE + "')")
    public ResponseEntity<RunPayrollResponse> run(
            @RequestBody @Valid RunPayrollRequest request) {
        // The caller, not what the client says: the result records who calculated it.
        Long caller = userContext != null ? userContext.currentUserId() : null;
        if (caller != null) request.setTriggeredBy(String.valueOf(caller));
        return ResponseEntity.status(201).body(orchestrator.run(request));
    }

    /**
     * Same calculation as {@code /run} — saved salary and the month's variable elements
     * (weekend overtime, absences, autorisations, bonuses, advance instalments) — with nothing
     * written: the « Calculer la paie » pop-up shows it before the user launches the run.
     */
    @PostMapping("/run/preview")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.RUN_ENGINE + "')")
    public RunPayrollResponse runPreview(@RequestBody @Valid RunPayrollRequest request) {
        return orchestrator.dryRun(request);
    }

    /**
     * Totals of the latest calculated period for one country (gross, net, loaded cost,
     * convergence failures). Declared before {@code /results/{employeeId}} for
     * readability only — Spring already prefers the literal segment over the variable.
     */
    @GetMapping("/results/summary")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.VIEW_RESULTS + "','"
        + PermissionCatalog.RUN_ENGINE + "')")
    public PayrollResultsSummaryDto getResultsSummary(
            @RequestParam Long paysId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) List<Long> employeeIds,
            @RequestParam(name = "currency", required = false) String displayCurrency) {
        String currency = countryRepo.findByPaysId(paysId).map(PayrollCountry::getCurrencyCode).orElse(null);
        return summarize(paysId, currency, from, to, employeeIds, displayCurrency);
    }

    /**
     * Collaborateurs ayant au moins un résultat de paie entre {@code from} et {@code to}
     * (au mois près, bornes incluses), pour un pays ou tous — le filtre « Période » de
     * l'annuaire `/payroll/engine-results`.
     */
    @GetMapping("/results/employees")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.VIEW_RESULTS + "','"
        + PermissionCatalog.RUN_ENGINE + "')")
    public List<Long> getEmployeesWithResults(
            @RequestParam(required = false) Long paysId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return resultRepo.findEmployeeIdsWithResultsBetween(paysId, fromKey(from), toKey(to));
    }

    /**
     * One summary per payroll country, each in its own currency and for its own latest
     * period — the "all countries" KPI band. Amounts are NOT summed here: they are in
     * different currencies, so the client converts each one before adding them up.
     */
    @GetMapping("/results/summary/all")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.VIEW_RESULTS + "','"
        + PermissionCatalog.RUN_ENGINE + "')")
    public List<PayrollResultsSummaryDto> getAllResultsSummaries(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) List<Long> employeeIds,
            @RequestParam(name = "currency", required = false) String displayCurrency) {
        return countryRepo.findAll().stream()
            .map(c -> summarize(c.getPaysId(), c.getCurrencyCode(), from, to, employeeIds, displayCurrency))
            .toList();
    }

    /** Mois d'une date encodé {@code année * 100 + mois} ; sans borne basse, tout le passé. */
    private static int fromKey(LocalDate from) {
        return from == null ? 0 : from.getYear() * 100 + from.getMonthValue();
    }

    /** Idem pour la borne haute ; sans borne, tout l'avenir. */
    private static int toKey(LocalDate to) {
        return to == null ? 999_912 : to.getYear() * 100 + to.getMonthValue();
    }

    /**
     * Sans période : TOUS les mois calculés du pays, additionnés (avant le 2026-11-09 : le
     * seul dernier mois calculé). Avec une période ({@code from} et/ou {@code to}) : les mois
     * qu'elle couvre. {@code employeeIds} non vide restreint les totaux à ces collaborateurs.
     * {@code periodYear}/{@code periodMonth} du résumé = dernier mois inclus.
     */
    private PayrollResultsSummaryDto summarize(Long paysId, String currency,
                                               LocalDate from, LocalDate to, List<Long> employeeIds,
                                               String displayCurrency) {
        Set<Long> only = employeeIds == null || employeeIds.isEmpty() ? null : new HashSet<>(employeeIds);
        // Bornes absentes = tout l'historique (fromKey(null) = 0, toKey(null) = 999912).
        List<PayrollResult> raw = resultRepo.findByPaysIdAndPeriodKeyBetween(paysId, fromKey(from), toKey(to));
        if (only != null) raw = raw.stream().filter(r -> only.contains(r.getEmployeeId())).toList();
        if (raw.isEmpty()) {
            return new PayrollResultsSummaryDto(paysId, currency, null, null, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0, null);
        }
        // Dernier calcul de chaque collaborateur, MOIS PAR MOIS : un mois relancé ne compte
        // qu'une fois, mais deux mois différents du même collaborateur s'additionnent.
        List<PayrollResult> rows = raw.stream()
            .collect(Collectors.groupingBy(r -> r.getPeriodYear() * 100 + r.getPeriodMonth()))
            .values().stream()
            .flatMap(month -> PayrollResultRepository.latestPerEmployee(month).stream())
            .toList();
        PayrollResult last = rows.stream()
            .max(Comparator.comparingInt(r -> r.getPeriodYear() * 100 + r.getPeriodMonth()))
            .orElseThrow();
        String target = displayCurrency == null || displayCurrency.isBlank() ? null : displayCurrency.trim().toUpperCase();
        if (target != null && currency != null && !target.equalsIgnoreCase(currency)) {
            PayrollResultsSummaryDto converted = convertedSummary(paysId, currency, target, rows, last);
            if (converted != null) return converted;
        }
        return new PayrollResultsSummaryDto(
            paysId, currency, last.getPeriodYear(), last.getPeriodMonth(),
            // Collaborateurs distincts (sur une période de plusieurs mois, chacun une fois).
            (int) rows.stream().map(PayrollResult::getEmployeeId).distinct().count(),
            sum(rows, PayrollResult::getAggregateGross),
            // Net = aggregateNet (brut − cotisations salariales − impôts) : depuis le 2026-11-06
            // la strate 5 porte les impôts, plus le net.
            sum(rows, r -> r.getAggregateNet() != null ? r.getAggregateNet() : r.getStrate5()),
            sum(rows, PayrollResult::getLoadedCost),
            (int) rows.stream().filter(r -> !r.isConvergenceOk()).count(),
            rows.stream().map(PayrollResult::getCalculatedAt).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null));
    }

    /**
     * Totaux convertis dans {@code target} comme les pages finance (2026-12-08) : chaque résultat
     * au taux mensuel moyen de SON mois de paie. Nul si un mois n'a aucun taux : les totaux
     * restent alors dans la devise du pays (jamais de taux deviné).
     */
    private PayrollResultsSummaryDto convertedSummary(Long paysId, String currency, String target,
                                                      List<PayrollResult> rows, PayrollResult last) {
        java.util.Map<java.time.YearMonth, java.util.Optional<com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService.Rate>> rates =
            new java.util.HashMap<>();
        BigDecimal gross = BigDecimal.ZERO, net = BigDecimal.ZERO, loaded = BigDecimal.ZERO;
        boolean approximate = false;
        for (PayrollResult r : rows) {
            java.time.YearMonth ym = java.time.YearMonth.of(r.getPeriodYear(), r.getPeriodMonth());
            var rate = rates.computeIfAbsent(ym, m -> monthlyFx.rate(currency, target, m,
                com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService.RateKind.AVG));
            if (rate.isEmpty()) return null;
            BigDecimal k = rate.get().value();
            approximate |= rate.get().approximate();
            if (r.getAggregateGross() != null) gross = gross.add(r.getAggregateGross().multiply(k));
            BigDecimal n = r.getAggregateNet() != null ? r.getAggregateNet() : r.getStrate5();
            if (n != null) net = net.add(n.multiply(k));
            if (r.getLoadedCost() != null) loaded = loaded.add(r.getLoadedCost().multiply(k));
        }
        java.math.RoundingMode hu = java.math.RoundingMode.HALF_UP;
        return new PayrollResultsSummaryDto(
            paysId, currency, last.getPeriodYear(), last.getPeriodMonth(),
            (int) rows.stream().map(PayrollResult::getEmployeeId).distinct().count(),
            gross.setScale(4, hu), net.setScale(4, hu), loaded.setScale(4, hu),
            (int) rows.stream().filter(r -> !r.isConvergenceOk()).count(),
            rows.stream().map(PayrollResult::getCalculatedAt).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null),
            target, approximate);
    }

    private static BigDecimal sum(List<PayrollResult> rows, Function<PayrollResult, BigDecimal> field) {
        return rows.stream().map(field).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @GetMapping("/results/{employeeId}")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.VIEW_RESULTS + "','"
        + PermissionCatalog.RUN_ENGINE + "')")
    public List<PayrollResult> getResults(@PathVariable Long employeeId) {
        return resultRepo.findByEmployeeIdOrderByPeriodYearDescPeriodMonthDesc(employeeId);
    }

    // ── Rubrique definitions ──────────────────────────────────────────────────

    @GetMapping("/rubriques")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.MANAGE_RUBRIQUES + "','"
        + PermissionCatalog.VIEW_PARAMSET + "')")
    public List<PayrollRubriqueDef> listRubriques(@RequestParam Long paysId) {
        return countryRepo.findByPaysIdAndActiveTrue(paysId)
            .map(c -> rubriqueRepo.findByCountryIdAndActiveTrue(c.getId()))
            .orElse(List.of());
    }

    // ── Parameter set workflow ────────────────────────────────────────────────

    @PostMapping("/param-sets/{id}/submit")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.APPROVE_PARAMSET + "')")
    public PayrollParamSet submit(
            @PathVariable Long id,
            @RequestParam(required = false) String submittedBy) {
        return recordStep("SUBMIT_ENGINE_PARAMS", workflowService.submit(id, submittedBy));
    }

    @PostMapping("/param-sets/{id}/approve-hr")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.APPROVE_PARAMSET + "')")
    public PayrollParamSet approveHr(
            @PathVariable Long id,
            @RequestParam(required = false) String approvedBy) {
        return recordStep("APPROVE_HR_ENGINE_PARAMS", workflowService.approveHr(id, approvedBy));
    }

    @PostMapping("/param-sets/{id}/approve-finance")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.APPROVE_PARAMSET_FAST_TRACK + "')")
    public PayrollParamSet approveFinance(
            @PathVariable Long id,
            @RequestParam(required = false) String approvedBy) {
        return recordStep("APPROVE_FINANCE_ENGINE_PARAMS", workflowService.approveFinance(id, approvedBy));
    }

    @PostMapping("/param-sets/{id}/activate")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.APPROVE_PARAMSET_FAST_TRACK + "')")
    public PayrollParamSet activate(
            @PathVariable Long id,
            @RequestParam(required = false) String activatedBy) {
        return recordStep("ACTIVATE_ENGINE_PARAMS", workflowService.activate(id, activatedBy));
    }

    @GetMapping("/param-sets")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.VIEW_PARAMSET + "')")
    public List<PayrollParamSet> listParamSets(@RequestParam Long paysId) {
        return countryRepo.findByPaysIdAndActiveTrue(paysId)
            .map(c -> workflowService.list(c.getId()))
            .orElse(List.of());
    }

    // ── Calibration ───────────────────────────────────────────────────────────

    @PostMapping("/calibration/open")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.IMPORT_CALIBRATION + "')")
    public CalibrationImport openCalibration(
            @RequestParam Long paysId,
            @RequestParam String period,
            @RequestParam(required = false) Long paramSetId) {
        return calibrationService.openImport(paysId, period, paramSetId);
    }

    @GetMapping("/calibration")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.IMPORT_CALIBRATION + "','"
        + PermissionCatalog.VIEW_PARAMSET + "')")
    public List<CalibrationImport> listCalibrations(@RequestParam Long paysId) {
        return calibrationService.listByCountry(paysId);
    }

    @GetMapping("/calibration/{importId}/lines")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.IMPORT_CALIBRATION + "','"
        + PermissionCatalog.VIEW_PARAMSET + "')")
    public List<CalibrationImportLine> getLines(@PathVariable Long importId) {
        return calibrationService.getLines(importId);
    }

    @GetMapping("/calibration/kpi")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.IMPORT_CALIBRATION + "','"
        + PermissionCatalog.VIEW_PARAMSET + "')")
    public List<PrecisionKpiHistory> kpiHistory(@RequestParam Long paysId) {
        return kpiService.history(paysId);
    }
}

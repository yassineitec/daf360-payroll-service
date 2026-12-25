package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfig;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigRepository;
import com.daf360.payroll.modules.payroll.repository.PayrollResultStamp;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollLeaveSettingsService;
import com.daf360.payroll.modules.payroll.repository.PayrollResultRepository;
import com.daf360.payroll.modules.payroll.variable.HrPayrollInputsClient;
import com.daf360.payroll.modules.payslip.service.PayslipGrossService;
import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.modules.salaryadvance.entity.SalaryAdvance;
import com.daf360.payroll.modules.salaryadvance.entity.SalaryAdvanceInstallment;
import com.daf360.payroll.modules.salaryadvance.repository.SalaryAdvanceInstallmentRepository;
import com.daf360.payroll.modules.salaryadvance.repository.SalaryAdvanceRepository;
import com.daf360.payroll.modules.simulation.client.HrEmployeeClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Checks shown before closing a payroll month (steps 2-3, spec §2). None blocks the close.
 * A source that cannot be read gives {@code UNKNOWN} (count null) — never a false « OK ».
 */
@Slf4j
@Service
public class PeriodChecklistService {

    static final int MAX_DETAILS = 20;

    public static final String WARNING = "WARNING";
    public static final String INFO = "INFO";
    public static final String OK = "OK";
    public static final String ISSUE = "ISSUE";
    public static final String UNKNOWN = "UNKNOWN";

    private final HrEmployeeClient hrEmployees;
    private final HrPayrollInputsClient hrInputs;
    private final PayrollResultRepository results;
    private final EmployeePayrollConfigRepository configs;
    private final SalaryAdvanceInstallmentRepository installments;
    private final SalaryAdvanceRepository advances;
    private final PayslipGrossService payslips;
    private final PayrollLeaveSettingsService leaveSettings;
    private final UsersRefRepository users;

    public PeriodChecklistService(HrEmployeeClient hrEmployees, HrPayrollInputsClient hrInputs,
                                  PayrollResultRepository results, EmployeePayrollConfigRepository configs,
                                  SalaryAdvanceInstallmentRepository installments, SalaryAdvanceRepository advances,
                                  PayslipGrossService payslips, PayrollLeaveSettingsService leaveSettings,
                                  UsersRefRepository users) {
        this.hrEmployees = hrEmployees;
        this.hrInputs = hrInputs;
        this.results = results;
        this.configs = configs;
        this.installments = installments;
        this.advances = advances;
        this.payslips = payslips;
        this.leaveSettings = leaveSettings;
        this.users = users;
    }

    public record Item(String code, String severity, String status, Integer count, String label, List<String> details) {}

    public record Checklist(List<Item> items) {}

    public Checklist checklist(Long paysId, int year, int month) {
        if (paysId == null || paysId <= 0) throw new IllegalArgumentException("Pays obligatoire.");
        if (year < 2000 || year > 2100) throw new IllegalArgumentException("Année invalide.");
        if (month < 1 || month > 12) throw new IllegalArgumentException("Mois invalide (1 à 12).");

        // Read once, shared by the three employee-based checks. null = RH unreachable.
        List<HrEmployeeClient.HrEmployeeDto> active = safe("employés actifs", () -> hrEmployees.fetchActiveEmployeesOrThrow(paysId));
        List<PayrollResultStamp> latest = safe("résultats de paie",
                () -> latestPerEmployee(results.findStampsByPeriod(paysId, year, month)));

        List<Item> items = new ArrayList<>();
        items.add(withoutResult(active, latest));
        items.add(withoutConfig(active));
        items.add(convergence(latest));
        items.add(pendingRequests(paysId, year, month));
        items.add(advancesNotSettled(paysId, year, month));
        items.add(payslipsNotImported(paysId, year, month));
        return new Checklist(items);
    }

    /** Latest run per employee (calculation date, then id) — same rule as PayrollResultRepository.latestPerEmployee. */
    static List<PayrollResultStamp> latestPerEmployee(List<PayrollResultStamp> rows) {
        Comparator<PayrollResultStamp> newest = Comparator
                .comparing(PayrollResultStamp::calculatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(PayrollResultStamp::id, Comparator.nullsFirst(Comparator.naturalOrder()));
        return new ArrayList<>(rows.stream()
                .collect(Collectors.toMap(PayrollResultStamp::employeeId, Function.identity(),
                        BinaryOperator.maxBy(newest), LinkedHashMap::new))
                .values());
    }

    // ── checks ──

    private Item withoutResult(List<HrEmployeeClient.HrEmployeeDto> active, List<PayrollResultStamp> latest) {
        String code = "EMPLOYEES_WITHOUT_RESULT";
        if (active == null || latest == null) return unknown(code, WARNING, "Salariés sans résultat de paie");
        Set<Long> calculated = latest.stream().map(PayrollResultStamp::employeeId).collect(Collectors.toSet());
        List<Long> missing = active.stream().map(HrEmployeeClient.HrEmployeeDto::userId)
                .filter(id -> id != null && !calculated.contains(id)).distinct().toList();
        return build(code, WARNING, missing.size(),
                missing.size() + " salarié(s) actif(s) sans résultat de paie pour ce mois",
                "Tous les salariés actifs ont un résultat de paie", names(missing));
    }

    private Item withoutConfig(List<HrEmployeeClient.HrEmployeeDto> active) {
        String code = "EMPLOYEES_WITHOUT_CONFIG";
        if (active == null) return unknown(code, WARNING, "Salariés sans configuration de paie");
        List<Long> ids = active.stream().map(HrEmployeeClient.HrEmployeeDto::userId).filter(Objects::nonNull).distinct().toList();
        List<Long> missing;
        try {
            Set<Long> configured = ids.isEmpty() ? Set.of() : configs.findByProfileUserIdIn(ids).stream()
                    .map(EmployeePayrollConfig::getProfileUserId).collect(Collectors.toSet());
            missing = ids.stream().filter(id -> !configured.contains(id)).toList();
        } catch (RuntimeException e) {
            log.warn("Checklist: configurations de paie illisibles: {}", e.getMessage());
            return unknown(code, WARNING, "Salariés sans configuration de paie");
        }
        return build(code, WARNING, missing.size(),
                missing.size() + " salarié(s) actif(s) sans configuration de paie",
                "Tous les salariés actifs ont une configuration de paie", names(missing));
    }

    private Item convergence(List<PayrollResultStamp> latest) {
        String code = "CONVERGENCE_FAILURES";
        if (latest == null) return unknown(code, WARNING, "Calculs non convergés");
        List<Long> bad = latest.stream().filter(r -> !r.convergenceOk()).map(PayrollResultStamp::employeeId).distinct().toList();
        return build(code, WARNING, bad.size(),
                bad.size() + " calcul(s) de paie n'ont pas convergé",
                "Tous les calculs de paie ont convergé", names(bad));
    }

    private Item pendingRequests(Long paysId, int year, int month) {
        String code = "PENDING_RH_REQUESTS";
        String unknownLabel = "Demandes RH en attente";
        try {
            var period = leaveSettings.periodFor(paysId, year, month);
            Optional<HrPayrollInputsClient.PendingCounts> p = hrInputs.pending(paysId, period.from(), period.to());
            if (p.isEmpty()) return unknown(code, WARNING, unknownLabel);
            var c = p.get();
            int total = c.absences() + c.autorisations() + c.modifications();
            List<String> details = new ArrayList<>();
            if (c.absences() > 0) details.add(c.absences() + " absence(s) en attente");
            if (c.autorisations() > 0) details.add(c.autorisations() + " autorisation(s) en attente");
            if (c.modifications() > 0) details.add(c.modifications() + " demande(s) de modification en cours");
            return build(code, WARNING, total,
                    total + " demande(s) RH en attente sur la période de paie",
                    "Aucune demande RH en attente sur la période de paie", details);
        } catch (RuntimeException e) {
            log.warn("Checklist: demandes RH en attente illisibles: {}", e.getMessage());
            return unknown(code, WARNING, unknownLabel);
        }
    }

    private Item advancesNotSettled(Long paysId, int year, int month) {
        String code = "ADVANCES_NOT_SETTLED";
        try {
            List<SalaryAdvanceInstallment> planned = installments.findPlannedFor(paysId, year, month);
            Map<Long, Long> userByAdvance = new HashMap<>();
            if (!planned.isEmpty()) {
                advances.findAllById(planned.stream().map(SalaryAdvanceInstallment::getSalaryAdvanceId).distinct().toList())
                        .forEach((SalaryAdvance a) -> userByAdvance.put(a.getId(), a.getProfileUserId()));
            }
            List<Long> userIds = planned.stream().map(i -> userByAdvance.get(i.getSalaryAdvanceId()))
                    .filter(Objects::nonNull).distinct().toList();
            return build(code, INFO, planned.size(),
                    planned.size() + " échéance(s) d'avance encore à pointer pour ce mois",
                    "Toutes les échéances d'avance du mois sont pointées", names(userIds));
        } catch (RuntimeException e) {
            log.warn("Checklist: échéances d'avance illisibles: {}", e.getMessage());
            return unknown(code, INFO, "Échéances d'avance à pointer");
        }
    }

    private Item payslipsNotImported(Long paysId, int year, int month) {
        String code = "PAYSLIPS_NOT_IMPORTED";
        try {
            var g = payslips.monthGross(paysId, year, month);
            boolean none = g == null || g.grossTotal() == null;
            return new Item(code, INFO, none ? ISSUE : OK, none ? 0 : g.employeeCount(),
                    none ? "Aucune fiche de paie importée pour ce mois" : g.employeeCount() + " fiche(s) de paie importée(s)",
                    List.of());
        } catch (RuntimeException e) {
            log.warn("Checklist: fiches de paie illisibles: {}", e.getMessage());
            return unknown(code, INFO, "Fiches de paie importées");
        }
    }

    // ── helpers ──

    private static Item build(String code, String severity, int count, String issueLabel, String okLabel, List<String> details) {
        boolean issue = count > 0;
        List<String> d = issue ? details.stream().limit(MAX_DETAILS).toList() : List.of();
        return new Item(code, severity, issue ? ISSUE : OK, count, issue ? issueLabel : okLabel, d);
    }

    private static Item unknown(String code, String severity, String what) {
        return new Item(code, severity, UNKNOWN, null, what + " : source indisponible, contrôle impossible", List.of());
    }

    /** Full names, in id order, only as many as will be shown. */
    private List<String> names(List<Long> ids) {
        if (ids.isEmpty()) return List.of();
        List<Long> shown = ids.stream().limit(MAX_DETAILS).toList();
        Map<Long, String> byId = new HashMap<>();
        try {
            for (UsersRef u : users.findAllById(shown)) byId.put(u.getId(), u.getFullName());
        } catch (RuntimeException e) {
            log.warn("Checklist: noms illisibles: {}", e.getMessage());
        }
        return shown.stream().map(id -> {
            String n = byId.get(id);
            return n != null && !n.isBlank() ? n : "#" + id;
        }).toList();
    }

    private static <T> T safe(String what, Supplier<T> s) {
        try {
            return s.get();
        } catch (RuntimeException e) {
            log.warn("Checklist: {} illisibles: {}", what, e.getMessage());
            return null;
        }
    }
}

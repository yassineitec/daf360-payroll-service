package com.daf360.payroll.modules.ref.controller;

import com.daf360.payroll.modules.payroll.entity.PayrollCountry;
import com.daf360.payroll.modules.payroll.repository.PayrollCountryRepository;
import com.daf360.payroll.modules.ref.entity.PaysRef;
import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.service.PayrollMonthlyFxService;
import com.daf360.payroll.modules.ref.repository.PaysRefRepository;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.modules.ref.service.ProfileSyncService;
import com.daf360.payroll.security.PermissionCatalog;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/payroll/ref")
public class RefController {

    private final PaysRefRepository paysRefRepository;
    private final UsersRefRepository usersRefRepository;
    private final ProfileSyncService profileSyncService;
    private final PayrollMonthlyFxService monthlyFx;
    private final PayrollCountryRepository payrollCountryRepository;

    public RefController(PaysRefRepository paysRefRepository,
                         UsersRefRepository usersRefRepository,
                         ProfileSyncService profileSyncService,
                         PayrollMonthlyFxService monthlyFx,
                         PayrollCountryRepository payrollCountryRepository) {
        this.paysRefRepository = paysRefRepository;
        this.usersRefRepository = usersRefRepository;
        this.profileSyncService = profileSyncService;
        this.monthlyFx = monthlyFx;
        this.payrollCountryRepository = payrollCountryRepository;
    }

    @GetMapping("/pays")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_PARAMSET + "','" + PermissionCatalog.RUN_SIMULATION + "')")
    public List<PaysRef> listPays() {
        return paysRefRepository.findAll();
    }

    /**
     * Les pays du référentiel configurés et actifs dans le moteur de paie (carte « Pays de
     * paie » de /payroll/admin) — ceux qu'on propose dans les écrans de paie. Ouvert à
     * chaque code qui donne accès à un de ces écrans (résultats, moteur, calibration,
     * budget, configuration salarié, fiches de paie…) : ce ne sont que des libellés de
     * référentiel, pas la configuration elle-même. RH_MANAGE_PAYSLIPS est un code RH,
     * absent du PermissionCatalog (même cas qu'UPDATE_USER sur /sync).
     */
    @GetMapping("/pays/payroll")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.VIEW_PARAMSET + "','"
        + PermissionCatalog.RUN_SIMULATION + "','"
        + PermissionCatalog.VIEW_RESULTS + "','"
        + PermissionCatalog.RUN_ENGINE + "','"
        + PermissionCatalog.RUN_CALIBRATION + "','"
        + PermissionCatalog.VIEW_BUDGET_AGGREGATE + "','"
        + PermissionCatalog.VIEW_AGGREGATE + "','"
        + PermissionCatalog.EXPORT_BUDGET + "','"
        + PermissionCatalog.VIEW_EMPLOYEE_CONFIG + "','"
        + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "','"
        + PermissionCatalog.MANAGE_COUNTRIES + "','"
        + PermissionCatalog.SUPER_ADMIN + "', 'RH_MANAGE_PAYSLIPS')")
    public List<PaysRef> listPayrollPays() {
        Set<Long> active = payrollCountryRepository.findByActiveTrue().stream()
                .map(PayrollCountry::getPaysId)
                .collect(Collectors.toSet());
        return paysRefRepository.findAllById(active).stream()
                .sorted(Comparator.comparing(PaysRef::getFrenchLabel, Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();
    }

    @GetMapping("/users")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_PARAMSET + "','" + PermissionCatalog.RUN_SIMULATION + "')")
    public List<UsersRef> listUsers() {
        // The replica deliberately keeps test and machine accounts (other tables reference
        // users_ref), so this picker is where they are excluded.
        return usersRefRepository.findByIsEmployeeTrueOrderByFullNameAsc();
    }

    /**
     * @param rateToEur           EUR pour 1 unité, taux moyen du mois (flux)
     * @param approximate         taux moyen provisoire (≈)
     * @param monthEndRateToEur   EUR pour 1 unité, taux de fin de mois (soldes), nul si absent
     * @param monthEndApproximate taux de fin de mois provisoire (≈)
     * @param month               mois des taux (AAAA-MM)
     */
    public record FxRateDto(String currencyCode, java.math.BigDecimal rateToEur, boolean approximate,
                            java.math.BigDecimal monthEndRateToEur, boolean monthEndApproximate,
                            String month) {}

    /** Devises proposées par les champs montant (simulateur, config employé) et taux d'affichage :
     *  taux mensuels de la finance (2026-12-08) pour {@code month} (AAAA-MM, absent = mois en
     *  cours), comme les pages finance. Mêmes deux premiers champs qu'avant (currencyCode,
     *  rateToEur), le front actuel continue de fonctionner. */
    @GetMapping("/fx-rates")
    @PreAuthorize("hasAnyAuthority('"
        + PermissionCatalog.VIEW_PARAMSET + "','"
        + PermissionCatalog.RUN_SIMULATION + "','"
        + PermissionCatalog.VIEW_EMPLOYEE_CONFIG + "','"
        + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public List<FxRateDto> listFxRates(@RequestParam(required = false) String month) {
        java.time.YearMonth ym;
        try {
            ym = month == null || month.isBlank() ? monthlyFx.currentMonth() : java.time.YearMonth.parse(month.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "Mois attendu au format AAAA-MM.");
        }
        String m = ym.toString();
        return monthlyFx.ratesForMonth(ym).stream()
                .map(r -> new FxRateDto(r.currencyCode(), r.rateToEur(), r.approximate(),
                        r.monthEndRateToEur(), r.monthEndApproximate(), m))
                .toList();
    }

    @GetMapping("/users/by-pays/{paysId}")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_PARAMSET + "','" + PermissionCatalog.RUN_SIMULATION + "')")
    public List<UsersRef> usersByPays(@PathVariable Long paysId) {
        // Same exclusion as /users. It was missing here, which made this endpoint a way back in
        // for exactly the accounts the other one hides.
        return usersRefRepository.findByPaysIdAndIsEmployeeTrueOrderByFullNameAsc(paysId);
    }

    /**
     * One user by id, unfiltered (unlike {@link #listUsers()} / {@link #usersByPays}: a change
     * log's actor can be a test or machine account, which those two deliberately hide).
     *
     * Added for the audit screen's field-diff view: a raw `*_by` column inside a GENERIC row's
     * JSON snapshot (e.g. `invoices.emitted_by`) is this platform's numeric users_ref id, not a
     * name -- the frontend resolves it through this endpoint the same way it already resolves
     * the audit log's own actor.
     */
    @GetMapping("/users/{id}")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_PARAMSET + "','" + PermissionCatalog.RUN_SIMULATION + "','" + PermissionCatalog.SUPER_ADMIN + "')")
    public UsersRef getUser(@PathVariable Long id) {
        return usersRefRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Utilisateur introuvable : " + id));
    }

    @PostMapping("/sync")
    /*
     * UPDATE_USER accepte en plus de PAYROLL_SUPER_ADMIN, et ce n'est pas un relachement
     * de garde : c'est un rafraichissement de referentiel, idempotent, qui ne fait que
     * relire le RH. Il n'ecrit aucune donnee de paie et n'en expose aucune.
     *
     * Sans cela, la propagation declenchee depuis Administration → Utilisateurs (RH)
     * repondait 403 : un administrateur RH detient UPDATE_USER, pas PAYROLL_SUPER_ADMIN, et
     * lui donner ce dernier pour un resync serait disproportionne — c'est le code qui ouvre
     * toute l'administration de la paie et contourne l'isolation par pays
     * (cf. PaysIsolationInterceptor).
     *
     * UPDATE_USER est un code RH, absent du PermissionCatalog de ce module. C'est volontaire
     * et sans risque : les autorites du jeton sont globales (mintees par le portail depuis
     * RolePermissions), et la regle exprimee est exactement la bonne — qui peut modifier un
     * compte peut pousser cette modification.
     */
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.SUPER_ADMIN + "', 'UPDATE_USER')")
    public ResponseEntity<Void> triggerSync() {
        profileSyncService.sync();
        return ResponseEntity.noContent().build();
    }
}

package com.daf360.payroll.modules.admin.service;

import com.daf360.payroll.modules.admin.dto.AuditEntryDto;
import com.daf360.payroll.modules.admin.dto.PayrollCountryDto;
import com.daf360.payroll.modules.admin.dto.SavePayrollCountryRequest;
import com.daf360.payroll.modules.admin.entity.AuditTrail;
import com.daf360.payroll.modules.admin.repository.AuditTrailRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.security.access.AccessDeniedException;
import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfigHistory;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigHistoryRepository;
import com.daf360.payroll.modules.payroll.entity.PayrollCountry;
import com.daf360.payroll.modules.payroll.repository.PayrollCountryRepository;
import com.daf360.payroll.modules.ref.entity.PaysRef;
import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.PaysRefRepository;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.modules.salaryadvance.entity.SalaryAdvance;
import com.daf360.payroll.modules.salaryadvance.entity.SalaryAdvanceHistory;
import com.daf360.payroll.modules.salaryadvance.repository.SalaryAdvanceHistoryRepository;
import com.daf360.payroll.modules.salaryadvance.repository.SalaryAdvanceRepository;
import com.daf360.payroll.security.PaysScopeContext;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Read-only views behind the payroll administration cards: the engine's per-country set-up
 * (« Pays de paie ») and the change log (« Journal des modifications »).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PayrollAdminService {

    private static final Logger log = LoggerFactory.getLogger(PayrollAdminService.class);

    public static final String SOURCE_EMPLOYEE_CONFIG = "EMPLOYEE_CONFIG";
    public static final String SOURCE_SALARY_ADVANCE  = "SALARY_ADVANCE";
    public static final String SOURCE_GENERIC         = "GENERIC";

    /** Hard cap on the log length, whatever the caller asks. */
    static final int MAX_LIMIT = 500;

    private final PayrollCountryRepository               countryRepo;

    /** Journal « Activité » d'Admin › Pays (optionnel pour les tests construits à la main). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder configHistory;

    private void recordCountry(String action, PayrollCountry c, java.util.Map<String, String> before, PaysRef pays) {
        if (configHistory == null) return;
        configHistory.record(com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.PAYROLL_COUNTRY, c.getId(),
                c.getPaysId(), pays != null ? pays.getFrenchLabel() : null, action,
                com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.diff(before,
                        com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.countrySnapshot(c)),
                null, "CREATE_COUNTRY".equals(action));
    }
    private final PaysRefRepository                      paysRefRepo;
    private final UsersRefRepository                     usersRefRepo;
    private final EmployeePayrollConfigHistoryRepository configHistoryRepo;
    private final SalaryAdvanceHistoryRepository         advanceHistoryRepo;
    private final SalaryAdvanceRepository                advanceRepo;
    private final AuditTrailRepository                   auditTrailRepo;
    private final UserContextService                     userContext;
    private final PlatformTransactionManager              txManager;

    /**
     * Every payroll country in the caller's scope — same scope rule as the advance policies
     * list: the endpoint takes no {@code paysId}, so {@code PaysIsolationInterceptor} does not
     * filter it and the service does.
     */
    public List<PayrollCountryDto> listCountries() {
        PaysScopeContext.PaysScope scope = userContext.getCurrentUserPaysScope();
        Map<Long, PaysRef> pays = paysRefRepo.findAll().stream()
                .collect(Collectors.toMap(PaysRef::getId, Function.identity(), (a, b) -> a));
        return countryRepo.findAll().stream()
                .filter(c -> scope == null || scope.all() || scope.allows(c.getPaysId()))
                .map(c -> toDto(c, pays.get(c.getPaysId())))
                .sorted(Comparator.comparing(PayrollCountryDto::paysLabel, Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();
    }

    /** Configure un nouveau pays dans le moteur. Refusé si le pays l'est déjà (409) ou s'il
     *  est hors du périmètre de l'appelant (403). */
    @Transactional
    public PayrollCountryDto createCountry(SavePayrollCountryRequest req) {
        if (req.paysId() == null) throw new IllegalArgumentException("Pays obligatoire");
        assertInScope(req.paysId());
        PaysRef pays = paysRefRepo.findById(req.paysId())
                .orElseThrow(() -> new IllegalArgumentException("Pays inconnu du référentiel : " + req.paysId()));
        if (countryRepo.findByPaysId(req.paysId()).isPresent())
            throw new IllegalStateException("Ce pays est déjà configuré dans le moteur de paie");
        PayrollCountry c = new PayrollCountry();
        c.setPaysId(req.paysId());
        c.setCurrencyCode(validateCurrency(req.currencyCode()));
        apply(c, req);
        PayrollCountry created = countryRepo.save(c);
        recordCountry("CREATE_COUNTRY", created, java.util.Map.of(), pays);
        return toDto(created, pays);
    }

    /** Modifie la configuration d'un pays (devise, début d'exercice, sources de change,
     *  activation). Le pays lui-même ne change pas. */
    @Transactional
    public PayrollCountryDto updateCountry(Long id, SavePayrollCountryRequest req) {
        PayrollCountry c = countryRepo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Pays de paie introuvable : " + id));
        assertInScope(c.getPaysId());
        java.util.Map<String, String> before = com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.countrySnapshot(c);
        apply(c, req);
        PayrollCountry saved = countryRepo.save(c);
        PaysRef ref = paysRefRepo.findById(c.getPaysId()).orElse(null);
        recordCountry("UPDATE_COUNTRY", saved, before, ref);
        return toDto(saved, ref);
    }

    private void apply(PayrollCountry c, SavePayrollCountryRequest req) {
        int month = req.fiscalYearStartMonth() == null ? 1 : req.fiscalYearStartMonth();
        if (month < 1 || month > 12)
            throw new IllegalArgumentException("Premier mois de l'exercice invalide : 1 à 12");
        if (req.eurRate() != null && req.eurRate().compareTo(BigDecimal.ZERO) <= 0)
            throw new IllegalArgumentException("Taux EUR invalide : doit être strictement positif");
        if (req.usdRate() != null && req.usdRate().compareTo(BigDecimal.ZERO) <= 0)
            throw new IllegalArgumentException("Taux USD invalide : doit être strictement positif");
        if (req.chfRate() != null && req.chfRate().compareTo(BigDecimal.ZERO) <= 0)
            throw new IllegalArgumentException("Taux CHF invalide : doit être strictement positif");
        String forex = req.forexApiSources() == null || req.forexApiSources().isBlank() ? null : req.forexApiSources().trim();
        if (forex != null) {
            try {
                JsonNode node = JSON.readTree(forex);
                if (!node.isArray() && !node.isObject())
                    throw new IllegalArgumentException("Sources de change : tableau ou objet JSON attendu");
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("Sources de change : JSON invalide");
            }
        }
        c.setFiscalYearStartMonth(month);
        c.setForexApiSources(forex);
        c.setActive(req.active() != null && req.active());
        c.setEurRate(req.eurRate());
        c.setUsdRate(req.usdRate());
        c.setChfRate(req.chfRate());
    }

    /** Only called from createCountry() -- a brand-new row needs an initial currency from
     *  somewhere, and for a country with no facturation entity to sync from (not one of the 13
     *  ARX entities) this manual value is the only source there'll ever be. updateCountry()
     *  deliberately never calls this: currency_code is now managed centrally in facturation's
     *  admin screen and kept in sync by ProfileSyncService.syncEntityCurrencies(), so an edit
     *  here would just get silently overwritten at the next 15-minute sync anyway. */
    private String validateCurrency(String raw) {
        String currency = raw == null ? "" : raw.trim().toUpperCase();
        if (!currency.matches("[A-Z]{3}"))
            throw new IllegalArgumentException("Devise invalide : code ISO de 3 lettres attendu (ex. TND)");
        return currency;
    }

    /** Même règle de périmètre que les règles d'avances : le corps de la requête échappe à
     *  `PaysIsolationInterceptor` (qui ne lit que les paramètres d'URL), le service vérifie. */
    private void assertInScope(Long paysId) {
        PaysScopeContext.PaysScope scope = userContext.getCurrentUserPaysScope();
        if (scope != null && !scope.all() && !scope.allows(paysId))
            throw new AccessDeniedException("Ce pays est hors de votre périmètre");
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * The country's latest changes, newest first, merged from the sources the caller may read.
     * {@code paysId} is a request parameter, so {@code PaysIsolationInterceptor} has already
     * refused a country outside the caller's scope.
     */
    public List<AuditEntryDto> audit(Long paysId, int limit, boolean withConfig, boolean withAdvances, boolean withGeneric) {
        return audit(paysId, limit, false, withConfig, withAdvances, withGeneric);
    }

    /**
     * {@code all = true} : le journal ENTIER du pays (chaque source lue par lots de
     * {@link #ALL_BATCH}, jusqu'à {@link #ALL_MAX_PER_SOURCE} lignes par source), pour l'écran
     * Admin › Journal qui cherche, filtre, regroupe et compte côté navigateur — avec les
     * seules {@code limit} dernières entrées, tout ce qui était plus ancien lui échappait.
     */
    public List<AuditEntryDto> audit(Long paysId, int limit, boolean all,
                                     boolean withConfig, boolean withAdvances, boolean withGeneric) {
        int size = Math.max(1, Math.min(limit, MAX_LIMIT));
        PageRequest page = PageRequest.of(0, size);

        List<EmployeePayrollConfigHistory> configs = withConfig
                ? safeList(SOURCE_EMPLOYEE_CONFIG, () -> all
                        ? readAll(SOURCE_EMPLOYEE_CONFIG, p -> configHistoryRepo.findByPaysIdOrderByChangedAtDescIdDesc(paysId, p))
                        : configHistoryRepo.findByPaysIdOrderByChangedAtDesc(paysId, page))
                : List.of();
        List<SalaryAdvanceHistory> advances = withAdvances
                ? safeList(SOURCE_SALARY_ADVANCE, () -> all
                        ? readAll(SOURCE_SALARY_ADVANCE, p -> advanceHistoryRepo.findLatestByPaysId(paysId, p))
                        : advanceHistoryRepo.findLatestByPaysId(paysId, page))
                : List.of();
        List<AuditTrail> generic = withGeneric
                ? safeList(SOURCE_GENERIC, () -> all
                        ? readAll(SOURCE_GENERIC, p -> auditTrailRepo.findByPaysId(paysId, p))
                        : auditTrailRepo.findByPaysId(paysId, page))
                : List.of();

        Map<Long, SalaryAdvance> advanceById = findAllByIdChunked(
                advances.stream().map(SalaryAdvanceHistory::getSalaryAdvanceId).filter(Objects::nonNull).distinct().toList(),
                advanceRepo::findAllById)
                .stream().collect(Collectors.toMap(SalaryAdvance::getId, Function.identity()));

        Set<Long> userIds = new HashSet<>();
        configs.forEach(h -> { userIds.add(h.getChangedBy()); userIds.add(h.getProfileUserId()); });
        advances.forEach(h -> userIds.add(h.getActorUserId()));
        advanceById.values().forEach(a -> userIds.add(a.getProfileUserId()));
        // GENERIC's changed_by is the raw SESSION_CONTEXT('app_user') value -- this platform's
        // JWT principal is the caller's users_ref id, not a username, so it needs the same
        // resolution as every other source's actor instead of reaching the screen as a bare id.
        generic.forEach(g -> { Long id = parseUserId(g.getChangedBy()); if (id != null) userIds.add(id); });
        Map<Long, String> names = names(userIds);

        List<AuditEntryDto> out = new ArrayList<>(configs.size() + advances.size() + generic.size());
        for (EmployeePayrollConfigHistory h : configs) {
            out.add(new AuditEntryDto(
                    SOURCE_EMPLOYEE_CONFIG, h.getId(), h.getChangedAt(), h.getPaysId(),
                    h.getChangedBy(), names.get(h.getChangedBy()),
                    h.getProfileUserId(), names.get(h.getProfileUserId()),
                    h.getReason(), null,
                    h.getCurrentGrossSalary() == null
                            ? h.getContractType()
                            : h.getContractType() + " · " + h.getCurrentGrossSalary().toPlainString(),
                    null, null));
        }
        for (SalaryAdvanceHistory h : advances) {
            SalaryAdvance a = advanceById.get(h.getSalaryAdvanceId());
            Long employee = a == null ? null : a.getProfileUserId();
            out.add(new AuditEntryDto(
                    SOURCE_SALARY_ADVANCE, h.getId(), h.getCreatedAt(), paysId,
                    h.getActorUserId(), names.get(h.getActorUserId()),
                    h.getSalaryAdvanceId(), names.get(employee),
                    h.getToStatus(), h.getFromStatus(), h.getNotes(),
                    null, null));
        }
        for (AuditTrail g : generic) {
            Long actorId = parseUserId(g.getChangedBy());
            // Unresolved (unknown id, or changed_by was never a numeric id to begin with --
            // an ad-hoc script, a test fixture) falls back to the raw value, same as before
            // this method started resolving it: never go from "something" to blank.
            String actorName = actorId != null ? names.getOrDefault(actorId, g.getChangedBy()) : g.getChangedBy();
            out.add(new AuditEntryDto(
                    SOURCE_GENERIC, g.getId(), g.getChangedAt(), paysId,
                    actorId, actorName,
                    null, g.getTableName() + " " + g.getPkJson(),
                    actionLabel(g.getAction()), null, g.getTableName(),
                    g.getOldValue(), g.getNewValue()));
        }
        out.sort(Comparator.comparing(AuditEntryDto::at, Comparator.nullsLast(Comparator.reverseOrder())));
        if (all) return out;
        return out.size() > size ? out.subList(0, size) : out;
    }

    /** Taille des lots de lecture du journal entier. */
    static final int ALL_BATCH = 1000;
    /** Garde-fou du journal entier, par source — au-delà, un avertissement est journalisé. */
    static final int ALL_MAX_PER_SOURCE = 50_000;

    /** Toutes les lignes d'une source, lot après lot, jusqu'à un lot incomplet. */
    private static <T> List<T> readAll(String source, Function<PageRequest, List<T>> pageQuery) {
        List<T> rows = new ArrayList<>();
        for (int p = 0; rows.size() < ALL_MAX_PER_SOURCE; p++) {
            List<T> batch = pageQuery.apply(PageRequest.of(p, ALL_BATCH));
            rows.addAll(batch);
            if (batch.size() < ALL_BATCH) return rows;
        }
        log.warn("Audit source {} truncated at {} rows", source, ALL_MAX_PER_SOURCE);
        return rows;
    }

    /**
     * Runs one source's query in isolation: a source that is unavailable (e.g. a table not yet
     * provisioned in this environment) logs a warning and drops out of the merged log instead of
     * failing the whole {@link #audit} call for every other source too.
     *
     * The query runs in its own {@code REQUIRES_NEW} transaction rather than joining
     * {@code audit()}'s read-only one: a {@link DataAccessException} crossing a transactional
     * proxy boundary marks the transaction it belongs to rollback-only, even once this method
     * catches it. Without this isolation, one failing source still dooms the shared transaction
     * and {@code audit()} fails at commit time with {@code UnexpectedRollbackException} — the
     * very failure this method exists to avoid.
     */
    private <T> List<T> safeList(String source, Supplier<List<T>> query) {
        TransactionTemplate isolated = new TransactionTemplate(txManager);
        isolated.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        isolated.setReadOnly(true);
        try {
            return isolated.execute(status -> query.get());
        } catch (DataAccessException e) {
            log.warn("Audit source {} unavailable, omitting from the merged log: {}", source, e.getMessage());
            return List.of();
        }
    }

    private static String actionLabel(String code) {
        return switch (code) {
            case "I" -> "INSERT";
            case "U" -> "UPDATE";
            case "D" -> "DELETE";
            default -> code;
        };
    }

    /** {@code changed_by} is free-text as far as the trigger is concerned -- null for a
     *  scheduled job, this platform's numeric user id for a real request. Anything else
     *  (never expected, but not worth failing the whole audit call over) is left unresolved. */
    private static Long parseUserId(String raw) {
        if (raw == null) return null;
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<Long, String> names(Collection<Long> ids) {
        List<Long> wanted = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (wanted.isEmpty()) return Map.of();
        return findAllByIdChunked(wanted, usersRefRepo::findAllById).stream()
                .collect(Collectors.toMap(UsersRef::getId, UsersRef::getFullName, (a, b) -> a));
    }

    /** {@code findAllById} par lots de {@link #ALL_BATCH} : SQL Server refuse plus de ~2 100
     *  paramètres dans un {@code IN}, ce que le journal entier peut dépasser. */
    private static <T> List<T> findAllByIdChunked(List<Long> ids, Function<List<Long>, List<T>> finder) {
        List<T> out = new ArrayList<>();
        for (int from = 0; from < ids.size(); from += ALL_BATCH) {
            out.addAll(finder.apply(ids.subList(from, Math.min(ids.size(), from + ALL_BATCH))));
        }
        return out;
    }

    private static PayrollCountryDto toDto(PayrollCountry c, PaysRef p) {
        return new PayrollCountryDto(
                c.getId(), c.getPaysId(),
                p == null ? null : p.getFrenchLabel(),
                p == null ? null : p.getIsoCode(),
                c.getCurrencyCode(), c.getFiscalYearStartMonth(), c.getForexApiSources(),
                c.isActive(), c.getCreatedAt(),
                c.getEurRate(), c.getUsdRate(), c.getChfRate());
    }
}

package com.daf360.payroll.modules.employeeconfig.service;

import com.daf360.payroll.engine.FxSnapshotService;
import com.daf360.payroll.engine.PayrollSimulatorService;
import com.daf360.payroll.modules.employeeconfig.dto.CalculateGrossResponse;
import com.daf360.payroll.modules.employeeconfig.dto.CalculateNetRequest;
import com.daf360.payroll.modules.employeeconfig.dto.CalculationFormValues;
import com.daf360.payroll.modules.employeeconfig.dto.CalculateNetResponse;
import com.daf360.payroll.modules.employeeconfig.dto.EmployeePayrollConfigDto;
import com.daf360.payroll.modules.employeeconfig.dto.EmployeePayrollConfigHistoryDto;
import com.daf360.payroll.modules.employeeconfig.dto.HiringSalaryDto;
import com.daf360.payroll.modules.employeeconfig.dto.HiringSalaryRequest;
import com.daf360.payroll.modules.employeeconfig.dto.UpsertEmployeePayrollConfigRequest;
import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfig;
import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfigHistory;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigHistoryRepository;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigRepository;
import com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.daf360.payroll.modules.parameterset.service.ParameterSetService;
import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.modules.ref.service.FxEntryConversionService;
import com.daf360.payroll.modules.simulation.client.HrEmployeeClient;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Per-employee payroll configuration — the first per-EMPLOYEE (not per-country) scoping
 * anywhere in this service. See
 * docs/superpowers/specs/2026-09-22-employee-payroll-config-design.md and
 * docs/superpowers/specs/2026-09-23-employee-config-enhancements-design.md.
 *
 * <p>Rules since the 2026-11-10 Rémunération audit:
 * <ul>
 *   <li>The net is computed by the simulator engine ({@link PayrollSimulatorService#computeFromGross}),
 *       the same engine and the same inputs (active parameter set, rates, selected benefits,
 *       rubriques, family) as the Simulateur screen and as calculate-gross — so both screens
 *       and both directions agree. On save it is always recomputed server-side from the saved
 *       gross, so a stored gross and net can no longer disagree.</li>
 *   <li>Family situation comes from the RH profile ({@link EmployeeFamilyResolver}); the
 *       request no longer carries it.</li>
 *   <li>The saved net is mirrored into RH's {@code salaire_net_rh} (certificates,
 *       offboarding, Cohort).</li>
 *   <li>Benefits-in-kind stay informational: they do not enter the engine's net.</li>
 * </ul>
 */
@Slf4j
@Service
public class EmployeePayrollConfigService {

    /** Working days used for the calculation — same default as the Simulateur screen. */
    private static final int WORKING_DAYS = 22;

    private final EmployeePayrollConfigRepository repo;
    private final EmployeePayrollConfigHistoryRepository historyRepo;
    private final HrEmployeeClient hrEmployeeClient;
    private final EmployeeFamilyResolver familyResolver;
    private final ObjectMapper objectMapper;
    private final ParameterSetService paramSetService;
    /** The engine for both directions (gross → net and net → gross): the Simulateur screen's. */
    private final PayrollSimulatorService simulatorService;
    private final FxSnapshotService fxService;
    private final FxEntryConversionService fxEntryService;
    private final UsersRefRepository usersRefRepo;

    public EmployeePayrollConfigService(EmployeePayrollConfigRepository repo,
                                         EmployeePayrollConfigHistoryRepository historyRepo,
                                         HrEmployeeClient hrEmployeeClient,
                                         EmployeeFamilyResolver familyResolver,
                                         ObjectMapper objectMapper,
                                         ParameterSetService paramSetService,
                                         PayrollSimulatorService simulatorService,
                                         FxSnapshotService fxService,
                                         FxEntryConversionService fxEntryService,
                                         UsersRefRepository usersRefRepo) {
        this.repo = repo;
        this.historyRepo = historyRepo;
        this.hrEmployeeClient = hrEmployeeClient;
        this.familyResolver = familyResolver;
        this.objectMapper = objectMapper;
        this.paramSetService = paramSetService;
        this.simulatorService = simulatorService;
        this.fxService = fxService;
        this.fxEntryService = fxEntryService;
        this.usersRefRepo = usersRefRepo;
    }

    /**
     * Existing config if one was ever saved, otherwise a not-yet-persisted default — never an
     * error. "Not configured yet" is a normal, expected first-time state, so this always
     * returns 200: it best-effort pre-fills paysId/contractType from the employee's own RH
     * profile via HrEmployeeClient, and falls back to a bare template (null paysId, "CDI")
     * when RH is unreachable. Family situation is always the RH one when RH answers.
     */
    public EmployeePayrollConfigDto getOrDefault(Long profileUserId) {
        Optional<EmployeePayrollConfig> existing = repo.findByProfileUserId(profileUserId);
        Optional<HrEmployeeClient.HrEmployeeDto> hr = hrEmployeeClient.findEmployeeByUserId(profileUserId);
        if (existing.isPresent()) {
            return toDto(existing.get(), familyResolver.resolve(hr, existing.get()));
        }

        Long paysId = hr.map(HrEmployeeClient.HrEmployeeDto::paysId).orElse(null);
        String contractType = ContractTypeCodes.normalize(
                hr.map(HrEmployeeClient.HrEmployeeDto::contractType).orElse(null));
        String workingCurrency = paysId == null ? null : fxService.resolve(paysId).currency();
        EmployeeFamilyResolver.FamilySituation family = familyResolver.resolve(hr, null);
        return new EmployeePayrollConfigDto(profileUserId, paysId, contractType, List.of(), null, null,
                family.married(), family.childrenCount(), null, null, null, null, workingCurrency,
                family.fromHr(), null);
    }

    /**
     * Net for a given gross, WITHOUT saving anything — by the same engine as the Simulateur
     * screen and as {@link #calculateGross} (see class doc). Uses the values the screen is
     * currently showing when the caller sends them (they may not be saved yet):
     * {@code form} first, then the top-level {@code paysId/contractType} (older clients),
     * otherwise the saved/default config; family from RH unless the form overrides it.
     */
    public CalculateNetResponse calculateNet(Long profileUserId, CalculateNetRequest req) {
        CalculationFormValues f = req.form();
        Long paysId = f != null && f.paysId() != null ? f.paysId() : req.paysId();
        String contract = f != null && f.contractType() != null && !f.contractType().isBlank()
                ? f.contractType() : req.contractType();
        CalculationFormValues form = new CalculationFormValues(paysId,
                contract == null || contract.isBlank() ? null : ContractTypeCodes.normalize(contract),
                f == null ? null : f.selectedBenefitCodes(),
                f == null ? null : f.isMarried(),
                f == null ? null : f.childrenCount());
        EngineInputs in = engineInputs(profileUserId, "net", form);
        BigDecimal gross = toWorkingCurrency(in.cfg().paysId(), req.grossSalary(), req.inputCurrency()).amount();
        PayrollSimulatorService.PayrollResult result = simulateFromGross(in, gross);
        // result.gross() is the payslip gross: the base typed in + the country's fixed items.
        return new CalculateNetResponse(result.netInHand(), result.gross(), in.taxMonths(), in.hireDateUsed());
    }

    public CalculateNetResponse calculateNet(Long profileUserId, BigDecimal grossSalary, String inputCurrency) {
        return calculateNet(profileUserId, new CalculateNetRequest(grossSalary, inputCurrency));
    }

    /** {@code form} : valeurs affichées dans le formulaire, prioritaires sur la configuration
     *  enregistrée — calcul possible avant le premier enregistrement. null → configuration
     *  enregistrée seule. */
    public CalculateNetResponse calculateNet(Long profileUserId, BigDecimal grossSalary, String inputCurrency,
                                             CalculationFormValues form) {
        return calculateNet(profileUserId, new CalculateNetRequest(grossSalary, inputCurrency, form));
    }

    public CalculateGrossResponse calculateGross(Long profileUserId, BigDecimal netSalary, String inputCurrency) {
        return calculateGross(profileUserId, netSalary, inputCurrency, null);
    }

    /** Calcul inverse de {@link #calculateNet} : net saisi → brut, par le même moteur que le
     *  simulateur en mode « Net → Brut », avec la même configuration (valeurs du formulaire,
     *  sinon enregistrées). Le net est saisi dans la devise du champ (comme le brut), et le brut
     *  rendu dans cette même devise. */
    public CalculateGrossResponse calculateGross(Long profileUserId, BigDecimal netSalary, String inputCurrency,
                                                 CalculationFormValues form) {
        EngineInputs in = engineInputs(profileUserId, "brut", form);
        BigDecimal net = in.toWorking(netSalary, inputCurrency);
        // Net saisi retrouvé exactement (voir popupOptions) ; période fiscale = mois payés cette année.
        PayrollSimulatorService.PayrollResult result = simulatorService.computeFromNet(
                net, in.ps(), in.rates(), in.benefits(), in.rubriques(),
                in.cfg().contractType(), WORKING_DAYS, in.cfg().isMarried(), in.cfg().childrenCount(),
                popupOptions(in));

        // The gross to type in (base): without the fixed primes and meal voucher the engine adds itself.
        BigDecimal gross = in.isConverted(inputCurrency)
                ? fxEntryService.convert(result.baseGross(), in.cfg().workingCurrency(), inputCurrency)
                : result.baseGross();
        return new CalculateGrossResponse(
                gross.setScale(2, java.math.RoundingMode.HALF_UP), result.netInHand(), result.convergenceOk(),
                result.gross(), in.taxMonths(), in.hireDateUsed());
    }

    /** Ce qu'il faut au moteur pour un collaborateur : sa config (formulaire, sinon enregistrée)
     *  et le jeu de paramètres actif de son pays (taux, avantages retenus, rubriques). */
    private record EngineInputs(EmployeePayrollConfigDto cfg, ParameterSet ps, List<SocialChargeRate> rates,
                                List<BenefitCatalogue> benefits, List<PayrollRubrique> rubriques,
                                FxEntryConversionService fx, int taxMonths, java.time.LocalDate hireDate) {
        /** La date d'embauche seulement quand elle a réduit la période (sinon null : année complète). */
        java.time.LocalDate hireDateUsed() {
            return taxMonths < 12 ? hireDate : null;
        }
        /** Une devise de saisie absente ou « native » du pays ne déclenche aucune conversion. */
        boolean isConverted(String inputCurrency) {
            return inputCurrency != null && !fx.isNativeCurrency(cfg.paysId(), inputCurrency);
        }
        /** Montant saisi → devise de travail (déjà résolue par getOrDefault()). */
        BigDecimal toWorking(BigDecimal amount, String inputCurrency) {
            return isConverted(inputCurrency) ? fx.convert(amount, inputCurrency, cfg.workingCurrency()) : amount;
        }
    }

    private EngineInputs engineInputs(Long profileUserId, String what, CalculationFormValues form) {
        EmployeePayrollConfigDto cfg = withFormValues(getOrDefault(profileUserId), form);
        if (cfg.paysId() == null) {
            throw new IllegalArgumentException(
                    "Impossible de calculer le " + what + " : aucun pays configuré pour cet employé.");
        }
        ParameterSet ps = paramSetService.loadActiveEntity(cfg.paysId());
        List<BenefitCatalogue> benefits = paramSetService.loadBenefits(ps.getId()).stream()
                .filter(b -> cfg.selectedBenefitCodes().contains(b.getBenefitCode()))
                .toList();
        java.time.LocalDate hireDate = hrEmployeeClient.findEmployeeByUserId(profileUserId)
                .map(HrEmployeeClient.HrEmployeeDto::hireDate).orElse(null);
        return new EngineInputs(cfg, ps, paramSetService.loadRates(ps.getId()), benefits,
                paramSetService.loadRubriques(ps.getId()), fxEntryService,
                taxMonthsFor(hireDate, java.time.LocalDate.now()), hireDate);
    }

    /**
     * Mois d'imposition de l'année en cours pour l'IRPP, comme le bulletin Sage : embauché cette
     * année au mois m (février…décembre) → 13 − m mois payés ; embauché avant, en janvier, ou date
     * inconnue/future → année complète (12).
     */
    static int taxMonthsFor(java.time.LocalDate hireDate, java.time.LocalDate today) {
        if (hireDate == null || hireDate.getYear() != today.getYear() || hireDate.getMonthValue() < 2) return 12;
        return 13 - hireDate.getMonthValue();
    }

    /** Config enregistrée (ou par défaut) + valeurs du formulaire : chaque valeur non nulle
     *  remplace l'enregistrée. Un pays différent re-résout la devise de travail. */
    private EmployeePayrollConfigDto withFormValues(EmployeePayrollConfigDto saved, CalculationFormValues form) {
        if (form == null) return saved;
        Long paysId = form.paysId() != null ? form.paysId() : saved.paysId();
        String workingCurrency = java.util.Objects.equals(paysId, saved.paysId()) ? saved.workingCurrency()
                : paysId == null ? null : fxService.resolve(paysId).currency();
        String contractType = form.contractType() != null && !form.contractType().isBlank()
                ? form.contractType() : saved.contractType();
        return new EmployeePayrollConfigDto(
                saved.profileUserId(), paysId, contractType,
                form.selectedBenefitCodes() != null ? form.selectedBenefitCodes() : saved.selectedBenefitCodes(),
                saved.currentGrossSalary(), saved.currentNetSalary(),
                form.isMarried() != null ? form.isMarried() : saved.isMarried(),
                form.childrenCount() != null ? form.childrenCount() : saved.childrenCount(),
                saved.updatedBy(), saved.updatedAt(), saved.inputCurrency(), saved.inputAmountOriginal(),
                workingCurrency, saved.familyFromHr(), saved.effectiveDate());
    }

    /** Contrat de la configuration paie ENREGISTRÉE, par collaborateur — pour la liste
     *  /payroll/employee-config et les écrans de calcul, qui sinon n'affichent que le contrat
     *  de la fiche RH. Les collaborateurs sans configuration enregistrée sont absents de la map. */
    public java.util.Map<Long, String> getSavedContractTypes(java.util.Collection<Long> profileUserIds) {
        if (profileUserIds == null || profileUserIds.isEmpty()) return java.util.Map.of();
        java.util.Map<Long, String> out = new java.util.HashMap<>();
        for (EmployeePayrollConfig c : repo.findByProfileUserIdIn(profileUserIds)) {
            if (c.getContractType() != null) out.put(c.getProfileUserId(), ContractTypeCodes.normalize(c.getContractType()));
        }
        return out;
    }

    /**
     * Salary changes, newest first, each with the values it replaced (the next-older row),
     * the name of who saved it (users_ref) and the benefits priced as they were at save time.
     */
    public List<EmployeePayrollConfigHistoryDto> getHistory(Long profileUserId) {
        List<EmployeePayrollConfigHistory> rows = historyRepo.findByProfileUserIdOrderByChangedAtDesc(profileUserId);
        if (rows.isEmpty()) return List.of();

        Map<Long, String> names = new HashMap<>();
        Set<Long> userIds = new HashSet<>();
        for (EmployeePayrollConfigHistory h : rows) {
            if (h.getChangedBy() != null) userIds.add(h.getChangedBy());
            if (h.getApprovedBy() != null) userIds.add(h.getApprovedBy());
        }
        for (UsersRef u : usersRefRepo.findAllById(userIds)) names.put(u.getId(), u.getFullName());

        Map<Long, String> currencies = new HashMap<>();
        List<EmployeePayrollConfigHistoryDto> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            EmployeePayrollConfigHistory h = rows.get(i);
            EmployeePayrollConfigHistory previous = i + 1 < rows.size() ? rows.get(i + 1) : null;
            String currency = h.getPaysId() == null ? null
                    : currencies.computeIfAbsent(h.getPaysId(), p -> fxService.resolve(p).currency());
            List<String> codes = fromJson(h.getSelectedBenefitCodes());
            out.add(new EmployeePayrollConfigHistoryDto(
                    h.getId(), h.getPaysId(), h.getContractType(), codes, benefitsOf(h, codes),
                    h.getCurrentGrossSalary(), h.getCurrentNetSalary(),
                    previous == null ? null : previous.getCurrentGrossSalary(),
                    previous == null ? null : previous.getCurrentNetSalary(),
                    currency, h.getReason(), h.getChangedBy(), names.get(h.getChangedBy()), h.getChangedAt(),
                    h.getEffectiveDate(), h.getInputCurrency(), h.getInputAmountOriginal(),
                    h.getApprovedBy(), h.getApprovedBy() == null ? null : names.get(h.getApprovedBy()), h.getApprovedAt()));
        }
        return out;
    }

    /** Who approved a change applied through {@link #applyApproved}. */
    public record Approval(Long requestId, Long approvedBy, OffsetDateTime approvedAt) {}

    /**
     * Direct save (PUT). Since V38 a change of salary, contract or benefits on an employee who
     * already HAS a saved salary is refused here: it must be submitted for approval
     * ({@link SalaryChangeRequestService}). The first salary of an employee is saved directly —
     * a new hire's figure was already approved as a candidate cost.
     */
    public EmployeePayrollConfigDto upsert(Long profileUserId, UpsertEmployeePayrollConfigRequest req, Long actingUserId) {
        repo.findByProfileUserId(profileUserId).ifPresent(existing -> {
            if (existing.getUpdatedAt() != null && existing.getCurrentGrossSalary() != null
                    && changesSalary(existing, req)) {
                throw new IllegalStateException("Ce collaborateur a déjà une rémunération : une modification du "
                        + "salaire, du contrat ou des avantages doit être soumise à approbation (« Soumettre à approbation »).");
            }
        });
        return doUpsert(profileUserId, req, actingUserId, null);
    }

    /** Reason shown in the salary history for the salary agreed at hiring. */
    static final String HIRING_REASON = "Salaire convenu à l'embauche";

    /** What {@link #saveHiringSalary} would record — nothing saved. */
    @Transactional(readOnly = true)
    public HiringSalaryDto previewHiringSalary(Long profileUserId, HiringSalaryRequest req) {
        return repo.findByProfileUserId(profileUserId).filter(EmployeePayrollConfigService::hasSalary)
                .map(this::existingSalary)
                .orElseGet(() -> hiringSalary(req, false));
    }

    /**
     * Records the net agreed at hiring as the employee's FIRST salary. An existing salary is
     * never touched: a change goes through {@link SalaryChangeRequestService}.
     *
     * <p>The gross is worked out as the offer costing did (full year, no benefit, no family) and
     * not as {@link #calculateGross} does: that one spreads the tax over the months left in the
     * hire year, so a December hire would get a lower gross than the one finance approved. The
     * agreed net is stored as is, for the same reason. RH already holds it, so it is not pushed back.
     */
    @Transactional
    public HiringSalaryDto saveHiringSalary(Long profileUserId, HiringSalaryRequest req, Long actingUserId) {
        if (actingUserId == null) throw new IllegalArgumentException("Auteur de l'enregistrement inconnu.");
        Optional<EmployeePayrollConfig> found = repo.findByProfileUserId(profileUserId);
        if (found.filter(EmployeePayrollConfigService::hasSalary).isPresent()) return existingSalary(found.get());

        HiringSalaryDto salary = hiringSalary(req, true);
        OffsetDateTime now = OffsetDateTime.now();
        EmployeePayrollConfig entity = found.orElseGet(() -> {
            EmployeePayrollConfig created = new EmployeePayrollConfig();
            created.setProfileUserId(profileUserId);
            created.setCreatedAt(now);
            return created;
        });
        EmployeeFamilyResolver.FamilySituation family = familyResolver.resolve(profileUserId, found.orElse(null));
        if (family.fromHr()) {
            entity.setIsMarried(family.married());
            entity.setChildrenCount(family.childrenCount());
        }
        entity.setPaysId(req.paysId());
        entity.setContractType(salary.contractType());
        entity.setSelectedBenefitCodes(null);
        entity.setCurrentGrossSalary(salary.grossSalary());
        entity.setCurrentNetSalary(salary.netSalary());
        entity.setInputCurrency(null);
        entity.setInputAmountOriginal(null);
        entity.setEffectiveDate(salary.effectiveDate());
        entity.setUpdatedBy(actingUserId);
        entity.setUpdatedAt(now);
        repo.save(entity);

        EmployeePayrollConfigHistory history = new EmployeePayrollConfigHistory();
        history.setProfileUserId(profileUserId);
        history.setPaysId(req.paysId());
        history.setContractType(salary.contractType());
        history.setCurrentGrossSalary(salary.grossSalary());
        history.setCurrentNetSalary(salary.netSalary());
        history.setReason(HIRING_REASON);
        history.setChangedBy(actingUserId);
        history.setChangedAt(now);
        history.setEffectiveDate(salary.effectiveDate());
        historyRepo.save(history);
        return salary;
    }

    private static boolean hasSalary(EmployeePayrollConfig c) {
        return c.getCurrentGrossSalary() != null;
    }

    private HiringSalaryDto existingSalary(EmployeePayrollConfig c) {
        return new HiringSalaryDto(c.getCurrentNetSalary(), c.getCurrentGrossSalary(),
                c.getPaysId() == null ? null : fxService.resolve(c.getPaysId()).currency(),
                c.getContractType(), c.getEffectiveDate(), false, true);
    }

    private HiringSalaryDto hiringSalary(HiringSalaryRequest req, boolean saved) {
        String contract = ContractTypeCodes.normalize(req.contractType());
        ParameterSet ps = paramSetService.loadActiveEntity(req.paysId());   // no active rules → refused
        requirePricedContract(req.paysId(), contract);
        PayrollSimulatorService.PayrollResult r = simulatorService.computeFromNet(
                req.netSalary(), ps, paramSetService.loadRates(ps.getId()), List.of(),
                paramSetService.loadRubriques(ps.getId()), contract, WORKING_DAYS, null, null);
        if (!r.convergenceOk()) {
            throw new IllegalArgumentException("Le brut correspondant au net convenu n'a pas pu être calculé.");
        }
        return new HiringSalaryDto(req.netSalary(), r.baseGross().setScale(2, java.math.RoundingMode.HALF_UP),
                fxService.resolve(req.paysId()).currency(), contract, req.effectiveDate(), saved, false);
    }

    /** Applies a change the country director approved — same code path as a save, no guard. */
    public EmployeePayrollConfigDto applyApproved(Long profileUserId, UpsertEmployeePayrollConfigRequest req,
                                                  Long submittedBy, Approval approval) {
        return doUpsert(profileUserId, req, submittedBy, approval);
    }

    /** Does this request change what the employee is paid (gross, contract, benefits)? */
    boolean changesSalary(EmployeePayrollConfig existing, UpsertEmployeePayrollConfigRequest req) {
        if (!ContractTypeCodes.normalize(existing.getContractType()).equals(ContractTypeCodes.normalize(req.contractType()))) return true;
        if (!java.util.Objects.equals(existing.getPaysId(), req.paysId())) return true;
        java.util.Set<String> before = new java.util.HashSet<>(fromJson(existing.getSelectedBenefitCodes()));
        java.util.Set<String> after = new java.util.HashSet<>(req.selectedBenefitCodes() != null ? req.selectedBenefitCodes() : List.of());
        if (!before.equals(after)) return true;
        if (req.currentGrossSalary() == null) return false;
        BigDecimal gross = isStaleConvertedEcho(existing, req)
                ? existing.getCurrentGrossSalary()
                : toWorkingCurrency(req.paysId(), req.currentGrossSalary(), req.inputCurrency()).amount();
        return gross == null || gross.compareTo(existing.getCurrentGrossSalary()) != 0;
    }

    private EmployeePayrollConfigDto doUpsert(Long profileUserId, UpsertEmployeePayrollConfigRequest req,
                                              Long actingUserId, Approval approval) {
        OffsetDateTime now = OffsetDateTime.now();
        LocalDate effectiveDate = req.effectiveDate() != null ? req.effectiveDate() : now.toLocalDate();
        String benefitCodesJson = toJson(req.selectedBenefitCodes());
        String contract = ContractTypeCodes.normalize(req.contractType());
        requirePricedContract(req.paysId(), contract);

        Optional<EmployeePayrollConfig> found = repo.findByProfileUserId(profileUserId);
        EmployeePayrollConfig entity = found.orElseGet(() -> {
            EmployeePayrollConfig created = new EmployeePayrollConfig();
            created.setProfileUserId(profileUserId);
            created.setCreatedAt(now);
            return created;
        });

        Converted gross = isStaleConvertedEcho(found.orElse(null), req)
                // An older client showed the STORED (already converted) gross next to the
                // original currency and sent that back: converting it again would multiply
                // the salary by the exchange rate on every save. Keep what is stored.
                ? new Converted(entity.getCurrentGrossSalary(), entity.getInputCurrency(), entity.getInputAmountOriginal())
                : toWorkingCurrency(req.paysId(), req.currentGrossSalary(), req.inputCurrency());

        // The net is the simulator engine's (same as the Simulateur screen), from the gross,
        // country, contract and benefits being saved — never a client-side value that may have
        // been computed with other inputs. Kept from the request only when the engine cannot
        // compute (no gross, or no active parameter set for the country).
        BigDecimal net = req.currentNetSalary();
        if (gross.amount() != null && gross.amount().signum() > 0) {
            try {
                EngineInputs in = engineInputs(profileUserId, "net",
                        new CalculationFormValues(req.paysId(), contract,
                                req.selectedBenefitCodes() != null ? req.selectedBenefitCodes() : List.of(), null, null));
                net = simulateFromGross(in, gross.amount()).netInHand();
            } catch (RuntimeException ex) {
                log.warn("upsert: net non recalculé pour l'employé {} ({}), valeur transmise conservée",
                        profileUserId, ex.getMessage());
            }
        }

        EmployeeFamilyResolver.FamilySituation family = familyResolver.resolve(profileUserId, found.orElse(null));
        if (family.fromHr()) {
            entity.setIsMarried(family.married());
            entity.setChildrenCount(family.childrenCount());
        }

        entity.setPaysId(req.paysId());
        entity.setContractType(contract);
        entity.setSelectedBenefitCodes(benefitCodesJson);
        entity.setCurrentGrossSalary(gross.amount());
        entity.setCurrentNetSalary(net);
        entity.setInputCurrency(gross.inputCurrency());
        entity.setInputAmountOriginal(gross.inputAmount());
        entity.setEffectiveDate(effectiveDate);
        entity.setUpdatedBy(actingUserId);
        entity.setUpdatedAt(now);
        entity = repo.save(entity);

        EmployeePayrollConfigHistory history = new EmployeePayrollConfigHistory();
        history.setProfileUserId(profileUserId);
        history.setPaysId(req.paysId());
        history.setContractType(contract);
        history.setSelectedBenefitCodes(benefitCodesJson);
        history.setCurrentGrossSalary(gross.amount());
        history.setCurrentNetSalary(net);
        history.setReason(req.reason());
        history.setChangedBy(actingUserId);
        history.setChangedAt(now);
        history.setInputCurrency(gross.inputCurrency());
        history.setInputAmountOriginal(gross.inputAmount());
        history.setEffectiveDate(effectiveDate);
        history.setBenefitsSnapshot(benefitsSnapshotJson(req.paysId(), req.selectedBenefitCodes()));
        if (approval != null) {
            history.setApprovedBy(approval.approvedBy());
            history.setApprovedAt(approval.approvedAt());
            history.setSalaryChangeRequestId(approval.requestId());
        }
        historyRepo.save(history);

        if (net != null) hrEmployeeClient.pushCurrentNetSalary(profileUserId, net);

        return toDto(entity, family);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** An amount typed in {@code currency} (null = working currency), in the country's working
     *  currency — the same conversion as a save. Used by the Rémunération simulation preview. */
    public BigDecimal toWorkingCurrencyAmount(Long paysId, BigDecimal typed, String currency) {
        return toWorkingCurrency(paysId, typed, currency).amount();
    }

    /** Gross in the country's working currency, plus what to store about the typed entry
     *  (both null when it was typed in the working/native currency). */
    private record Converted(BigDecimal amount, String inputCurrency, BigDecimal inputAmount) {}

    private Converted toWorkingCurrency(Long paysId, BigDecimal typed, String inputCurrency) {
        if (typed == null || inputCurrency == null || inputCurrency.isBlank()) return new Converted(typed, null, null);
        String code = inputCurrency.trim().toUpperCase(java.util.Locale.ROOT);
        String working = fxService.resolve(paysId).currency();
        boolean foreign = !code.equalsIgnoreCase(working) && !fxEntryService.isNativeCurrency(paysId, code);
        if (!foreign) return new Converted(typed, null, null);
        return new Converted(fxEntryService.convert(typed, code, working), code, typed);
    }

    /** The stored converted gross sent back with the stored input currency (and it is not
     *  also the originally typed amount) — the double-conversion signature. */
    private static boolean isStaleConvertedEcho(EmployeePayrollConfig existing, UpsertEmployeePayrollConfigRequest req) {
        if (existing == null || req.currentGrossSalary() == null || req.inputCurrency() == null) return false;
        if (existing.getInputCurrency() == null || existing.getCurrentGrossSalary() == null
                || existing.getInputAmountOriginal() == null) return false;
        return existing.getInputCurrency().equalsIgnoreCase(req.inputCurrency())
                && java.util.Objects.equals(existing.getPaysId(), req.paysId())
                && existing.getCurrentGrossSalary().compareTo(req.currentGrossSalary()) == 0
                && existing.getInputAmountOriginal().compareTo(req.currentGrossSalary()) != 0;
    }

    /** Gross (the base gross typed in, in the working currency) → payslip result (net in
     *  hand, payslip gross), by the
     *  simulator: the inverse of {@link #calculateGross}'s computeFromNet, same defaults
     *  (default rules; tax period = months paid this year from the RH hire date, see
     *  {@link #taxMonthsFor}), same engine as the Simulateur screen. */
    private PayrollSimulatorService.PayrollResult simulateFromGross(EngineInputs in, BigDecimal grossInWorkingCurrency) {
        return simulatorService.computeFromGross(
                grossInWorkingCurrency, in.ps(), in.rates(), in.benefits(), in.rubriques(),
                in.cfg().contractType(), WORKING_DAYS, in.cfg().isMarried(), in.cfg().childrenCount(),
                popupOptions(in));
    }

    /**
     * Options du calcul de la configuration de paie (pop-up et enregistrement) : période fiscale du
     * collaborateur (mois payés cette année, 12 = année pleine) et grossissement EXACT des tickets
     * restaurant. La règle Sage par défaut (NET_CONTRACTUEL) s'arrête « juste sous le net, à moins
     * d'un dinar » : un net saisi de 1250 redonnait 1249,25. En EXACT, les tickets ne changent pas
     * le net en espèces et le solveur vise le net au centime : le net saisi est celui obtenu, dans
     * les deux sens (net → base, base → net). Sans ticket restaurant, rien ne change. Le
     * simulateur, les cohortes et la paie gardent la règle du jeu de paramètres.
     */
    private static PayrollSimulatorService.TaxOptions popupOptions(EngineInputs in) {
        Integer months = in.taxMonths() >= 12 ? 12 : in.taxMonths();
        return new PayrollSimulatorService.TaxOptions(months, null, null,
                PayrollSimulatorService.GrossUpMethod.EXACT);
    }

    /**
     * Same rule the payroll screen already applied client-side: a contract the country's
     * active payroll rules don't price (no social_charge_rates row) cannot be saved — it would
     * give a net and a payslip without charges. Skipped when the country has no active rules
     * at all (nothing to check against).
     */
    private void requirePricedContract(Long paysId, String contract) {
        ParameterSet ps;
        try {
            ps = paramSetService.loadActiveEntity(paysId);
        } catch (NoSuchElementException ex) {
            return;
        }
        Set<String> priced = new TreeSet<>();
        for (SocialChargeRate r : paramSetService.loadRates(ps.getId())) {
            if (r.getContractType() != null && !r.getContractType().isBlank()) {
                priced.add(ContractTypeCodes.normalize(r.getContractType()));
            }
        }
        if (!priced.isEmpty() && !priced.contains(contract)) {
            throw new IllegalArgumentException("Le contrat « " + contract
                    + " » n'a pas de règles de paie dans ce pays (contrats tarifés : "
                    + String.join(", ", priced) + "). Ajoutez-les dans les règles de paie, ou corrigez le contrat.");
        }
    }

    private EmployeePayrollConfigDto toDto(EmployeePayrollConfig e, EmployeeFamilyResolver.FamilySituation family) {
        String workingCurrency = e.getPaysId() == null ? null : fxService.resolve(e.getPaysId()).currency();
        return new EmployeePayrollConfigDto(
                e.getProfileUserId(), e.getPaysId(), e.getContractType(),
                fromJson(e.getSelectedBenefitCodes()), e.getCurrentGrossSalary(), e.getCurrentNetSalary(),
                family.married(), family.childrenCount(),
                e.getUpdatedBy(), e.getUpdatedAt(),
                e.getInputCurrency(), e.getInputAmountOriginal(), workingCurrency,
                family.fromHr(), e.getEffectiveDate());
    }

    /**
     * Selected benefits priced from the country's ACTIVE rules, as JSON for the history row —
     * so the history keeps showing what they were worth that day. Null when nothing is
     * selected; codes alone (no amount) when the country has no active rules.
     */
    private String benefitsSnapshotJson(Long paysId, List<String> codes) {
        if (codes == null || codes.isEmpty()) return null;
        Map<String, BenefitCatalogue> catalogue = new HashMap<>();
        try {
            ParameterSet ps = paramSetService.loadActiveEntity(paysId);
            for (BenefitCatalogue b : paramSetService.loadBenefits(ps.getId())) catalogue.put(b.getBenefitCode(), b);
        } catch (RuntimeException ex) {
            log.warn("upsert: avantages non valorisés pour le pays {} ({})", paysId, ex.getMessage());
        }
        List<EmployeePayrollConfigHistoryDto.BenefitSnapshot> snapshot = codes.stream().map(code -> {
            BenefitCatalogue b = catalogue.get(code);
            return b == null
                    ? new EmployeePayrollConfigHistoryDto.BenefitSnapshot(code, null, null, null, null)
                    : new EmployeePayrollConfigHistoryDto.BenefitSnapshot(code, b.getBenefitLabelFr(),
                            b.getBenefitLabelEn(), b.getMonthlyValue(), b.getIsTaxable());
        }).toList();
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            return null;
        }
    }

    /** The row's snapshot when it has one (V37+), otherwise its codes without amounts. */
    private List<EmployeePayrollConfigHistoryDto.BenefitSnapshot> benefitsOf(EmployeePayrollConfigHistory h, List<String> codes) {
        if (h.getBenefitsSnapshot() != null && !h.getBenefitsSnapshot().isBlank()) {
            try {
                return objectMapper.readValue(h.getBenefitsSnapshot(), new TypeReference<>() {});
            } catch (Exception ignored) {
                // fall through to the codes
            }
        }
        return codes.stream()
                .map(c -> new EmployeePayrollConfigHistoryDto.BenefitSnapshot(c, null, null, null, null))
                .toList();
    }

    private String toJson(List<String> codes) {
        if (codes == null || codes.isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(codes);
        } catch (Exception e) {
            throw new IllegalArgumentException("Codes d'avantages invalides", e);
        }
    }

    private List<String> fromJson(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}

package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.modules.calibration.event.ParameterSetActivatedEvent;
import com.daf360.payroll.modules.parameterset.dto.*;
import com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.daf360.payroll.modules.parameterset.repository.BenefitCatalogueRepository;
import com.daf360.payroll.modules.parameterset.repository.ParameterSetRepository;
import com.daf360.payroll.modules.parameterset.repository.PayrollRubriqueRepository;
import com.daf360.payroll.modules.parameterset.repository.SocialChargeRateRepository;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.Change;
import com.daf360.payroll.modules.confighistory.ConfigHistoryService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@Service
public class ParameterSetService {

    private final ParameterSetRepository    paramSetRepo;
    private final SocialChargeRateRepository rateRepo;
    private final BenefitCatalogueRepository benefitRepo;
    private final PayrollRubriqueRepository  rubriqueRepo;
    private final ApplicationEventPublisher  eventPublisher;
    /** Every change, before → after, for the set's « Historique » tab (payroll_config_history). */
    private final ConfigHistoryRecorder      history;
    private final ConfigHistoryService       historyReader;

    public ParameterSetService(ParameterSetRepository paramSetRepo,
                                SocialChargeRateRepository rateRepo,
                                BenefitCatalogueRepository benefitRepo,
                                PayrollRubriqueRepository rubriqueRepo,
                                ApplicationEventPublisher eventPublisher,
                                ConfigHistoryRecorder history,
                                ConfigHistoryService historyReader) {
        this.paramSetRepo   = paramSetRepo;
        this.rateRepo       = rateRepo;
        this.benefitRepo    = benefitRepo;
        this.rubriqueRepo   = rubriqueRepo;
        this.eventPublisher = eventPublisher;
        this.history        = history;
        this.historyReader  = historyReader;
    }

    public List<ParameterSetDto> listByPays(Long paysId) {
        return paramSetRepo.findByPaysIdOrderByVersionDesc(paysId).stream()
                .map(this::toDto)
                .toList();
    }

    public ParameterSetDto getActiveByPays(Long paysId) {
        ParameterSet ps = paramSetRepo
                .findFirstByPaysIdAndStatusOrderByVersionDesc(paysId, "ACTIVE")
                .orElseThrow(() -> new NoSuchElementException(
                        "No ACTIVE parameter set for paysId=" + paysId));
        return toDto(ps);
    }

    public ParameterSetDto getById(Long id) {
        return toDto(findOrThrow(id));
    }

    @Transactional
    public ParameterSetDto create(CreateParameterSetRequest req, Long createdBy) {
        // Un barème illisible passerait la création et ferait échouer le calcul d'IRPP plus
        // tard (IrppCalculatorService) : on le refuse ici, avec un message exploitable.
        validateIrppBrackets(req.irppBrackets());
        if (req.fiscalYear() < 2000 || req.fiscalYear() > 2100)
            throw new IllegalArgumentException("Année fiscale invalide : 2000 à 2100");
        if (req.maxConvergenceIterations() != null && req.maxConvergenceIterations() < 1)
            throw new IllegalArgumentException("Nombre maximal d'itérations : au moins 1");
        if (req.convergenceTolerance() != null && req.convergenceTolerance().signum() <= 0)
            throw new IllegalArgumentException("Tolérance de convergence : strictement positive");
        if (req.calibrationThresholdPct() != null && req.calibrationThresholdPct().signum() < 0)
            throw new IllegalArgumentException("Seuil de calibration : positif ou nul");
        Integer nextVersion = paramSetRepo
                .findTopByPaysIdOrderByVersionDesc(req.paysId())
                .map(p -> p.getVersion() + 1)
                .orElse(1);

        ParameterSet ps = new ParameterSet();
        ps.setPaysId(req.paysId());
        ps.setVersion(nextVersion);
        ps.setFiscalYear(req.fiscalYear());
        ps.setIrppBrackets(req.irppBrackets());
        ps.setStatus("DRAFT");
        ps.setChangeRationale(req.changeRationale());
        ps.setCreatedBy(createdBy);

        if (req.convergenceTolerance() != null) ps.setConvergenceTolerance(req.convergenceTolerance());
        if (req.maxConvergenceIterations() != null) ps.setMaxConvergenceIterations(req.maxConvergenceIterations());
        if (req.calibrationThresholdPct() != null) ps.setCalibrationThresholdPct(req.calibrationThresholdPct());
        if (req.abattementRatePct() != null) ps.setAbattementRatePct(req.abattementRatePct());
        ps.setAbattementAnnualCap(req.abattementAnnualCap());
        if (req.familyDeductionMarriedAmount() != null) ps.setFamilyDeductionMarriedAmount(req.familyDeductionMarriedAmount());
        if (req.familyDeductionPerChildAmount() != null) ps.setFamilyDeductionPerChildAmount(req.familyDeductionPerChildAmount());
        if (req.familyDeductionMaxChildren() != null) ps.setFamilyDeductionMaxChildren(req.familyDeductionMaxChildren());
        ps.setIrppBaseRoundingStep(req.irppBaseRoundingStep());
        ps.setIrppBaseRoundingMode(req.irppBaseRoundingMode());

        ps = paramSetRepo.save(ps);

        if (req.socialChargeRates() != null) saveRates(ps.getId(), req.socialChargeRates());
        if (req.benefits() != null) saveBenefits(ps.getId(), req.benefits());
        if (req.rubriques() != null) saveRubriques(ps.getId(), req.rubriques());

        List<Change> created = new java.util.ArrayList<>();
        created.add(new Change("fiscalYear", null, null, String.valueOf(ps.getFiscalYear())));
        created.add(new Change("version", null, null, String.valueOf(ps.getVersion())));
        created.add(new Change("ratesCount", null, null, String.valueOf(rateRepo.findByParameterSetId(ps.getId()).size())));
        created.add(new Change("benefitsCount", null, null, String.valueOf(benefitRepo.findByParameterSetId(ps.getId()).size())));
        created.add(new Change("rubriquesCount", null, null, String.valueOf(rubriqueRepo.findByParameterSetId(ps.getId()).size())));
        record(ps, "CREATE", created, ps.getChangeRationale(), true);
        return toDto(ps);
    }

    /**
     * Updates a DRAFT's top-level fields in place (409 if not DRAFT) — same guard as
     * {@link #updateSocialChargeRates}, {@link #updateBenefits}, {@link #updateRubriques}.
     */
    @Transactional
    public ParameterSetDto updateFields(Long id, UpdateParameterSetFieldsRequest req) {
        // Modifiable quel que soit le statut, comme les charges (voir updateSocialChargeRates) :
        // un jeu ACTIF modifié s'applique aux prochains calculs.
        ParameterSet ps = findOrThrow(id);
        validateIrppBrackets(req.irppBrackets());
        if (req.maxConvergenceIterations() != null && req.maxConvergenceIterations() < 1)
            throw new IllegalArgumentException("Nombre maximal d'itérations : au moins 1");
        if (req.convergenceTolerance() != null && req.convergenceTolerance().signum() <= 0)
            throw new IllegalArgumentException("Tolérance de convergence : strictement positive");
        if (req.calibrationThresholdPct() != null && req.calibrationThresholdPct().signum() < 0)
            throw new IllegalArgumentException("Seuil de calibration : positif ou nul");
        if (isNegative(req.abattementRatePct()))
            throw new IllegalArgumentException("Taux d'abattement : positif ou nul");
        if (isNegative(req.abattementAnnualCap()))
            throw new IllegalArgumentException("Plafond d'abattement : positif ou nul");
        if (isNegative(req.familyDeductionMarriedAmount()) || isNegative(req.familyDeductionPerChildAmount()))
            throw new IllegalArgumentException("Déductions familiales : montants positifs ou nuls");
        if (req.familyDeductionMaxChildren() != null && req.familyDeductionMaxChildren() < 0)
            throw new IllegalArgumentException("Nombre d'enfants maximum : positif ou nul");
        if (req.irppBaseRoundingStep() != null && req.irppBaseRoundingStep().signum() <= 0)
            throw new IllegalArgumentException("Arrondi de la base imposable : pas strictement positif");
        if (req.irppBaseRoundingMode() != null && !java.util.Set.of("CEILING", "FLOOR").contains(req.irppBaseRoundingMode()))
            throw new IllegalArgumentException("Arrondi de la base imposable : CEILING ou FLOOR");

        Map<String, String> fieldsBefore = fieldsSnapshot(ps);
        List<Map<String, String>> bracketsBefore = brackets(ps.getIrppBrackets());

        ps.setIrppBrackets(req.irppBrackets());
        if (req.convergenceTolerance() != null) ps.setConvergenceTolerance(req.convergenceTolerance());
        if (req.maxConvergenceIterations() != null) ps.setMaxConvergenceIterations(req.maxConvergenceIterations());
        if (req.calibrationThresholdPct() != null) ps.setCalibrationThresholdPct(req.calibrationThresholdPct());
        ps.setAbattementRatePct(req.abattementRatePct() != null ? req.abattementRatePct() : BigDecimal.ZERO);
        ps.setAbattementAnnualCap(req.abattementAnnualCap());
        ps.setFamilyDeductionMarriedAmount(req.familyDeductionMarriedAmount() != null ? req.familyDeductionMarriedAmount() : BigDecimal.ZERO);
        ps.setFamilyDeductionPerChildAmount(req.familyDeductionPerChildAmount() != null ? req.familyDeductionPerChildAmount() : BigDecimal.ZERO);
        ps.setFamilyDeductionMaxChildren(req.familyDeductionMaxChildren() != null ? req.familyDeductionMaxChildren() : 0);
        if (req.irppBaseRoundingStep() != null) ps.setIrppBaseRoundingStep(req.irppBaseRoundingStep());
        if (req.irppBaseRoundingMode() != null) ps.setIrppBaseRoundingMode(req.irppBaseRoundingMode());

        ParameterSet saved = paramSetRepo.save(ps);
        List<Change> changes = new java.util.ArrayList<>(ConfigHistoryRecorder.diff(fieldsBefore, fieldsSnapshot(saved)));
        changes.addAll(ConfigHistoryRecorder.diffRows(bracketsBefore, brackets(saved.getIrppBrackets()),
                m -> m.get("_key"), m -> m.get("_label"), ParameterSetService::visible));
        record(saved, "UPDATE_FIELDS", changes, null, false);
        return toDto(saved);
    }

    @Transactional
    public ParameterSetDto submitForApproval(Long id) {
        ParameterSet ps = findOrThrow(id);
        assertStatus(ps, "DRAFT");
        ps.setStatus("PENDING_FINANCE");
        ParameterSet saved = paramSetRepo.save(ps);
        record(saved, "SUBMIT", List.of(new Change("status", null, "DRAFT", "PENDING_FINANCE")), null, true);
        return toDto(saved);
    }

    @Transactional
    public ParameterSetDto approveHr(Long id, Long approverUserId) {
        ParameterSet ps = findOrThrow(id);
        assertStatus(ps, "PENDING_FINANCE");
        ps.setApprovedByHr(approverUserId);
        record(ps, "APPROVE_HR", List.of(), null, true);
        if (ps.getApprovedByFinance() != null) activate(ps);
        return toDto(paramSetRepo.save(ps));
    }

    @Transactional
    public ParameterSetDto updateSocialChargeRates(Long id, List<SocialChargeRateDto> rates) {
        // Modifiable quel que soit le statut (brouillon, soumis, actif, archivé) : choix
        // métier du 2026-11-10 — l'édition directe depuis /payroll/admin prime sur le
        // circuit d'approbation. Un jeu ACTIF modifié s'applique aux prochains calculs.
        ParameterSet ps = findOrThrow(id);
        List<Map<String, String>> before = rateRows(rateRepo.findByParameterSetId(id));
        saveRates(id, rates);
        record(ps, "UPDATE_RATES", ConfigHistoryRecorder.diffRows(before, rateRows(rateRepo.findByParameterSetId(id)),
                m -> m.get("_key"), m -> m.get("_label"), ParameterSetService::visible), null, false);
        return toDto(findOrThrow(id));
    }

    /**
     * Remplace les avantages en nature d'un jeu, quel que soit son statut (brouillon, soumis,
     * actif, archivé) — choix métier du 2026-11-10 : l'édition directe depuis /payroll/admin
     * prime sur le circuit d'approbation. Un jeu ACTIF modifié s'applique aux prochains calculs.
     */
    @Transactional
    public ParameterSetDto updateBenefits(Long id, List<BenefitCatalogueDto> benefits) {
        ParameterSet ps = findOrThrow(id);
        List<Map<String, String>> before = benefitRows(benefitRepo.findByParameterSetId(id));
        List<BenefitCatalogueDto> list = benefits == null ? List.of() : benefits;
        java.util.Set<String> codes = new java.util.HashSet<>();
        for (BenefitCatalogueDto b : list) {
            if (b.benefitCode() == null || b.benefitCode().isBlank())
                throw new IllegalArgumentException("Code d'avantage obligatoire");
            if (!codes.add(b.benefitCode().trim().toUpperCase()))
                throw new IllegalArgumentException("Code d'avantage en double : " + b.benefitCode().trim());
            if (b.benefitLabelFr() == null || b.benefitLabelFr().isBlank())
                throw new IllegalArgumentException("Libellé obligatoire pour l'avantage " + b.benefitCode().trim());
            if (isNegative(b.monthlyValue()) || isNegative(b.employeeShare()) || isNegative(b.employerShare()))
                throw new IllegalArgumentException("Montants négatifs interdits pour l'avantage " + b.benefitCode().trim());
            if (b.valuationMethod() != null && !VALUATION_METHODS.contains(b.valuationMethod()))
                throw new IllegalArgumentException("Méthode de valorisation inconnue : " + b.valuationMethod());
        }
        saveBenefits(id, list);
        record(ps, "UPDATE_BENEFITS", ConfigHistoryRecorder.diffRows(before, benefitRows(benefitRepo.findByParameterSetId(id)),
                m -> m.get("_key"), m -> m.get("_label"), ParameterSetService::visible), null, false);
        return toDto(findOrThrow(id));
    }

    private static final java.util.Set<String> VALUATION_METHODS = java.util.Set.of("TAX_AUTHORITY", "ACTUAL_COST");

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * Barème IRPP au format lu par {@code IrppCalculatorService} : tableau non vide de tranches
     * {@code {lower, upper, rate}} ({@code min}/{@code max} acceptés), {@code upper} null pour la
     * dernière, taux ≥ 0 (0,26 ou 26), tranches croissantes et sans chevauchement.
     */
    static void validateIrppBrackets(String raw) {
        com.fasterxml.jackson.databind.JsonNode root;
        try {
            root = JSON.readTree(raw == null ? "" : raw);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException("Barème IRPP : JSON invalide");
        }
        if (root == null || !root.isArray() || root.isEmpty())
            throw new IllegalArgumentException("Barème IRPP : un tableau d'au moins une tranche est attendu");
        BigDecimal previousUpper = null;
        int n = 0;
        for (com.fasterxml.jackson.databind.JsonNode b : root) {
            n++;
            com.fasterxml.jackson.databind.JsonNode lower = b.has("lower") ? b.get("lower") : b.get("min");
            com.fasterxml.jackson.databind.JsonNode upper = b.has("upper") ? b.get("upper") : b.get("max");
            com.fasterxml.jackson.databind.JsonNode rate = b.get("rate");
            if (!b.isObject() || lower == null || !lower.isNumber() || rate == null || !rate.isNumber())
                throw new IllegalArgumentException("Barème IRPP, tranche " + n + " : « lower » et « rate » numériques obligatoires");
            if (rate.decimalValue().signum() < 0)
                throw new IllegalArgumentException("Barème IRPP, tranche " + n + " : taux négatif");
            if (upper != null && !upper.isNull()) {
                if (!upper.isNumber())
                    throw new IllegalArgumentException("Barème IRPP, tranche " + n + " : « upper » doit être un nombre ou null");
                if (upper.decimalValue().compareTo(lower.decimalValue()) <= 0)
                    throw new IllegalArgumentException("Barème IRPP, tranche " + n + " : « upper » doit dépasser « lower »");
            } else if (n < root.size()) {
                throw new IllegalArgumentException("Barème IRPP, tranche " + n + " : seule la dernière tranche peut être sans limite");
            }
            if (previousUpper != null && lower.decimalValue().compareTo(previousUpper) < 0)
                throw new IllegalArgumentException("Barème IRPP, tranche " + n + " : chevauche la tranche précédente");
            previousUpper = upper == null || upper.isNull() ? null : upper.decimalValue();
        }
    }

    private static boolean isNegative(java.math.BigDecimal v) {
        return v != null && v.signum() < 0;
    }

    @Transactional
    public ParameterSetDto updateRubriques(Long id, List<SavePayrollRubriqueRequest> rubriques) {
        // Modifiable quel que soit le statut (voir updateSocialChargeRates).
        ParameterSet ps = findOrThrow(id);
        List<Map<String, String>> before = rubriqueRows(rubriqueRepo.findByParameterSetId(id));
        saveRubriques(id, rubriques);
        record(ps, "UPDATE_RUBRIQUES", ConfigHistoryRecorder.diffRows(before, rubriqueRows(rubriqueRepo.findByParameterSetId(id)),
                m -> m.get("_key"), m -> m.get("_label"), ParameterSetService::visible), null, false);
        return toDto(findOrThrow(id));
    }

    @Transactional
    public ParameterSetDto approveFinance(Long id, Long approverUserId) {
        ParameterSet ps = findOrThrow(id);
        assertStatus(ps, "PENDING_FINANCE");
        ps.setApprovedByFinance(approverUserId);
        record(ps, "APPROVE_FINANCE", List.of(), null, true);
        if (ps.getApprovedByHr() != null) activate(ps);
        return toDto(paramSetRepo.save(ps));
    }

    private void activate(ParameterSet ps) {
        paramSetRepo
                .findFirstByPaysIdAndStatusOrderByVersionDesc(ps.getPaysId(), "ACTIVE")
                .ifPresent(old -> {
                    old.setStatus("ARCHIVED");
                    paramSetRepo.save(old);
                    record(old, "ARCHIVE", List.of(new Change("status", null, "ACTIVE", "ARCHIVED")),
                            "v" + ps.getVersion(), true);
                });

        record(ps, "ACTIVATE", List.of(new Change("status", null, ps.getStatus(), "ACTIVE")), null, true);
        ps.setStatus("ACTIVE");
        ps.setApprovedAt(OffsetDateTime.now());
        ps.setActivatedAt(OffsetDateTime.now());
        ps.setPreviousVersionId(
                paramSetRepo.findFirstByPaysIdAndStatusOrderByVersionDesc(ps.getPaysId(), "ARCHIVED")
                        .map(ParameterSet::getId).orElse(null));

        // Trigger F.04 + F.07 finance output generation after this transaction commits.
        eventPublisher.publishEvent(new ParameterSetActivatedEvent(ps));
    }

    // -----------------------------------------------------------------------
    //  Entity loading helpers used by SimulationModule
    // -----------------------------------------------------------------------

    public ParameterSet loadActiveEntity(Long paysId) {
        return paramSetRepo
                .findFirstByPaysIdAndStatusOrderByVersionDesc(paysId, "ACTIVE")
                .orElseThrow(() -> new NoSuchElementException(
                        "No ACTIVE parameter set for paysId=" + paysId));
    }

    public List<SocialChargeRate> loadRates(Long parameterSetId) {
        return rateRepo.findByParameterSetId(parameterSetId);
    }

    public List<BenefitCatalogue> loadBenefits(Long parameterSetId) {
        return benefitRepo.findByParameterSetId(parameterSetId);
    }

    public List<PayrollRubrique> loadRubriques(Long parameterSetId) {
        return rubriqueRepo.findByParameterSetIdAndIsActiveTrue(parameterSetId);
    }

    // -----------------------------------------------------------------------
    //  Historique (onglet de la fiche d'un jeu)
    // -----------------------------------------------------------------------

    /**
     * Every change of a set, newest first. A set older than the journal gets its creation and
     * activation rebuilt from its own columns.
     */
    public List<ConfigHistoryService.Entry> history(Long id) {
        ParameterSet ps = findOrThrow(id);
        String ref = reference(ps);
        List<ConfigHistoryService.Entry> rebuilt = new java.util.ArrayList<>();
        if (ps.getCreatedAt() != null) {
            rebuilt.add(new ConfigHistoryService.Entry("R-C" + id, "CYCLE", "CREATE", ps.getCreatedAt(),
                    ps.getCreatedBy(), null, ref, ps.getChangeRationale(), List.of()));
        }
        if (ps.getActivatedAt() != null) {
            rebuilt.add(new ConfigHistoryService.Entry("R-A" + id, "CYCLE", "ACTIVATE", ps.getActivatedAt(),
                    ps.getApprovedByFinance(), null, ref, null,
                    List.of(new Change("status", null, "PENDING_FINANCE", "ACTIVE"))));
        }
        return historyReader.history(ConfigHistoryRecorder.PARAMETER_SET, id, rebuilt);
    }

    public Long paysOf(Long id) {
        return findOrThrow(id).getPaysId();
    }

    private void record(ParameterSet ps, String action, List<Change> changes, String comment, boolean always) {
        history.record(ConfigHistoryRecorder.PARAMETER_SET, ps.getId(), ps.getPaysId(), reference(ps),
                action, changes, comment, always);
    }

    private static String reference(ParameterSet ps) {
        return "v" + ps.getVersion() + " · " + ps.getFiscalYear();
    }

    /** The set's own fields (the IRPP brackets are diffed apart, bracket by bracket). */
    private static Map<String, String> fieldsSnapshot(ParameterSet ps) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("convergenceTolerance",          ConfigHistoryRecorder.num(ps.getConvergenceTolerance()));
        m.put("maxConvergenceIterations",      ConfigHistoryRecorder.str(ps.getMaxConvergenceIterations()));
        m.put("calibrationThresholdPct",       ConfigHistoryRecorder.num(ps.getCalibrationThresholdPct()));
        m.put("abattementRatePct",             ConfigHistoryRecorder.num(ps.getAbattementRatePct()));
        m.put("abattementAnnualCap",           ConfigHistoryRecorder.num(ps.getAbattementAnnualCap()));
        m.put("familyDeductionMarriedAmount",  ConfigHistoryRecorder.num(ps.getFamilyDeductionMarriedAmount()));
        m.put("familyDeductionPerChildAmount", ConfigHistoryRecorder.num(ps.getFamilyDeductionPerChildAmount()));
        m.put("familyDeductionMaxChildren",    ConfigHistoryRecorder.str(ps.getFamilyDeductionMaxChildren()));
        m.put("irppBaseRoundingStep",          ConfigHistoryRecorder.num(ps.getIrppBaseRoundingStep()));
        m.put("irppBaseRoundingMode",          ConfigHistoryRecorder.str(ps.getIrppBaseRoundingMode()));
        return m;
    }

    /** IRPP brackets as rows « Tranche n » {lower, upper, rate}. Unreadable JSON → no row. */
    static List<Map<String, String>> brackets(String raw) {
        List<Map<String, String>> out = new java.util.ArrayList<>();
        try {
            com.fasterxml.jackson.databind.JsonNode root = JSON.readTree(raw == null ? "[]" : raw);
            int n = 0;
            for (com.fasterxml.jackson.databind.JsonNode b : root) {
                n++;
                com.fasterxml.jackson.databind.JsonNode lower = b.has("lower") ? b.get("lower") : b.get("min");
                com.fasterxml.jackson.databind.JsonNode upper = b.has("upper") ? b.get("upper") : b.get("max");
                Map<String, String> m = new java.util.LinkedHashMap<>();
                m.put("_key", String.valueOf(n));
                m.put("_label", "#" + n);
                m.put("bracketLower", lower == null || lower.isNull() ? null : ConfigHistoryRecorder.num(lower.decimalValue()));
                m.put("bracketUpper", upper == null || upper.isNull() ? null : ConfigHistoryRecorder.num(upper.decimalValue()));
                m.put("bracketRate", b.get("rate") == null ? null : ConfigHistoryRecorder.num(b.get("rate").decimalValue()));
                out.add(m);
            }
        } catch (Exception e) {
            // a malformed scale is refused upstream; nothing to diff here
        }
        return out;
    }

    private static List<Map<String, String>> rateRows(List<SocialChargeRate> rates) {
        return rates.stream().map(r -> {
            Map<String, String> m = new java.util.LinkedHashMap<>();
            m.put("_key", r.getContractType() + "|" + r.getChargeCode());
            m.put("_label", (r.getChargeLabel() != null && !r.getChargeLabel().isBlank() ? r.getChargeLabel() : r.getChargeCode())
                    + (r.getContractType() != null && !r.getContractType().isBlank() ? " (" + r.getContractType() + ")" : ""));
            m.put("chargeLabel",     ConfigHistoryRecorder.str(r.getChargeLabel()));
            m.put("employeeRate",    ConfigHistoryRecorder.num(r.getEmployeeRate()));
            m.put("employerRate",    ConfigHistoryRecorder.num(r.getEmployerRate()));
            m.put("baseCalculation", ConfigHistoryRecorder.str(r.getBaseCalculation()));
            m.put("capAmount",       ConfigHistoryRecorder.num(r.getCapAmount()));
            m.put("formulaEe",       ConfigHistoryRecorder.str(r.getFormulaEe()));
            m.put("formulaEr",       ConfigHistoryRecorder.str(r.getFormulaEr()));
            m.put("evalOrder",       ConfigHistoryRecorder.str(r.getEvalOrder()));
            return m;
        }).toList();
    }

    private static List<Map<String, String>> benefitRows(List<BenefitCatalogue> benefits) {
        return benefits.stream().map(b -> {
            Map<String, String> m = new java.util.LinkedHashMap<>();
            m.put("_key", b.getBenefitCode() == null ? "" : b.getBenefitCode().trim().toUpperCase());
            m.put("_label", b.getBenefitLabelFr() != null ? b.getBenefitLabelFr() : b.getBenefitCode());
            m.put("benefitLabelFr",  ConfigHistoryRecorder.str(b.getBenefitLabelFr()));
            m.put("benefitLabelEn",  ConfigHistoryRecorder.str(b.getBenefitLabelEn()));
            m.put("valuationMethod", ConfigHistoryRecorder.str(b.getValuationMethod()));
            m.put("monthlyValue",    ConfigHistoryRecorder.num(b.getMonthlyValue()));
            m.put("employeeShare",   ConfigHistoryRecorder.num(b.getEmployeeShare()));
            m.put("employerShare",   ConfigHistoryRecorder.num(b.getEmployerShare()));
            m.put("isTaxable",       ConfigHistoryRecorder.str(b.getIsTaxable()));
            return m;
        }).toList();
    }

    private static List<Map<String, String>> rubriqueRows(List<PayrollRubrique> rubriques) {
        return rubriques.stream().map(r -> {
            Map<String, String> m = new java.util.LinkedHashMap<>();
            m.put("_key", r.getCode() == null ? "" : r.getCode().trim().toUpperCase());
            m.put("_label", (r.getLabelFr() != null ? r.getLabelFr() : r.getCode()) + " (" + r.getCode() + ")");
            m.put("labelFr",                  ConfigHistoryRecorder.str(r.getLabelFr()));
            m.put("labelEn",                  ConfigHistoryRecorder.str(r.getLabelEn()));
            m.put("nature",                   ConfigHistoryRecorder.str(r.getNature()));
            m.put("calcMode",                 ConfigHistoryRecorder.str(r.getCalcMode()));
            m.put("amount",                   ConfigHistoryRecorder.num(r.getAmount()));
            m.put("rate",                     ConfigHistoryRecorder.num(r.getRate()));
            m.put("capAmount",                ConfigHistoryRecorder.num(r.getCapAmount()));
            m.put("employerSharePct",         ConfigHistoryRecorder.num(r.getEmployerSharePct()));
            m.put("employeeSharePct",         ConfigHistoryRecorder.num(r.getEmployeeSharePct()));
            m.put("isSubjectToSocialCharges", ConfigHistoryRecorder.str(r.getIsSubjectToSocialCharges()));
            m.put("isSubjectToIrpp",          ConfigHistoryRecorder.str(r.getIsSubjectToIrpp()));
            m.put("direction",                ConfigHistoryRecorder.str(r.getDirection()));
            m.put("contractTypes",            ConfigHistoryRecorder.str(r.getContractTypes()));
            m.put("isActive",                 ConfigHistoryRecorder.str(r.getIsActive()));
            m.put("formulaExpression",        ConfigHistoryRecorder.str(r.getFormulaExpression()));
            m.put("displayOrder",             ConfigHistoryRecorder.str(r.getDisplayOrder()));
            return m;
        }).toList();
    }

    /** A row snapshot without its key / label entries. */
    private static Map<String, String> visible(Map<String, String> row) {
        Map<String, String> m = new java.util.LinkedHashMap<>(row);
        m.keySet().removeIf(k -> k.startsWith("_"));
        return m;
    }

    // -----------------------------------------------------------------------
    //  Private helpers
    // -----------------------------------------------------------------------

    private void saveRates(Long psId, List<SocialChargeRateDto> dtos) {
        rateRepo.deleteByParameterSetId(psId);
        rateRepo.flush(); // voir saveRubriques
        List<SocialChargeRate> entities = dtos.stream().map(d -> {
            SocialChargeRate r = new SocialChargeRate();
            r.setParameterSetId(psId);
            r.setContractType(d.contractType());
            r.setChargeCode(d.chargeCode());
            r.setChargeLabel(d.chargeLabel());
            r.setEmployeeRate(d.employeeRate() != null ? d.employeeRate() : java.math.BigDecimal.ZERO);
            r.setEmployerRate(d.employerRate() != null ? d.employerRate() : java.math.BigDecimal.ZERO);
            r.setBaseCalculation(d.baseCalculation() != null ? d.baseCalculation() : "GROSS");
            r.setCapAmount(d.capAmount());
            // V19 formula fields
            r.setFormulaEe(d.formulaEe() != null && !d.formulaEe().isBlank() ? d.formulaEe().trim() : null);
            r.setFormulaEr(d.formulaEr() != null && !d.formulaEr().isBlank() ? d.formulaEr().trim() : null);
            r.setEvalOrder(d.evalOrder() != null ? d.evalOrder() : 0);
            return r;
        }).toList();
        rateRepo.saveAll(entities);
    }

    private void saveBenefits(Long psId, List<BenefitCatalogueDto> dtos) {
        benefitRepo.deleteByParameterSetId(psId);
        benefitRepo.flush(); // voir saveRubriques
        List<BenefitCatalogue> entities = dtos.stream().map(d -> {
            BenefitCatalogue b = new BenefitCatalogue();
            b.setParameterSetId(psId);
            b.setBenefitCode(d.benefitCode() == null ? null : d.benefitCode().trim());
            b.setBenefitLabelFr(d.benefitLabelFr() == null ? null : d.benefitLabelFr().trim());
            b.setBenefitLabelEn(d.benefitLabelEn() == null || d.benefitLabelEn().isBlank() ? null : d.benefitLabelEn().trim());
            b.setValuationMethod(d.valuationMethod() != null ? d.valuationMethod() : "TAX_AUTHORITY");
            // Colonnes NOT NULL : un montant non saisi vaut 0 (défaut de l'entité).
            b.setMonthlyValue(d.monthlyValue() != null ? d.monthlyValue() : java.math.BigDecimal.ZERO);
            b.setEmployeeShare(d.employeeShare() != null ? d.employeeShare() : java.math.BigDecimal.ZERO);
            b.setEmployerShare(d.employerShare() != null ? d.employerShare() : java.math.BigDecimal.ZERO);
            b.setIsTaxable(d.isTaxable() != null ? d.isTaxable() : true);
            return b;
        }).toList();
        benefitRepo.saveAll(entities);
    }

    private void saveRubriques(Long psId, List<SavePayrollRubriqueRequest> dtos) {
        rubriqueRepo.deleteByParameterSetId(psId);
        // Les DELETE dérivés sont différés au flush, alors que les INSERT (id IDENTITY) partent
        // tout de suite : sans ce flush, réenregistrer un code existant viole UX_rubrique_ps_code.
        rubriqueRepo.flush();
        List<PayrollRubrique> entities = dtos.stream().map(d -> {
            PayrollRubrique r = new PayrollRubrique();
            r.setParameterSetId(psId);
            r.setCode(d.code());
            r.setLabelFr(d.labelFr());
            r.setLabelEn(d.labelEn());
            r.setNature(d.nature());
            r.setCalcMode(d.calcMode());
            r.setAmount(d.amount());
            r.setRate(d.rate());
            r.setCapAmount(d.capAmount());
            r.setEmployerSharePct(d.employerSharePct() != null ? d.employerSharePct() : BigDecimal.ZERO);
            r.setEmployeeSharePct(d.employeeSharePct() != null ? d.employeeSharePct() : BigDecimal.ZERO);
            r.setIsSubjectToSocialCharges(d.isSubjectToSocialCharges() != null ? d.isSubjectToSocialCharges() : false);
            r.setIsSubjectToIrpp(d.isSubjectToIrpp() != null ? d.isSubjectToIrpp() : true);
            r.setDirection(d.direction() != null ? d.direction() : "CREDIT");
            r.setContractTypes(d.contractTypes());
            r.setIsActive(d.isActive() != null ? d.isActive() : true);
            r.setFormulaExpression(d.formulaExpression());
            r.setDisplayOrder(d.displayOrder() != null ? d.displayOrder() : 0);
            return r;
        }).toList();
        rubriqueRepo.saveAll(entities);
    }

    private ParameterSet findOrThrow(Long id) {
        return paramSetRepo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Jeu de paramètres introuvable : " + id));
    }

    private void assertStatus(ParameterSet ps, String expected) {
        if (!expected.equals(ps.getStatus())) {
            throw new IllegalStateException(
                    "Expected status " + expected + " but was " + ps.getStatus());
        }
    }

    private ParameterSetDto toDto(ParameterSet ps) {
        List<SocialChargeRateDto> rates = rateRepo.findByParameterSetId(ps.getId()).stream()
                .map(r -> new SocialChargeRateDto(r.getId(), r.getContractType(),
                        r.getChargeCode(), r.getChargeLabel(),
                        r.getEmployeeRate(), r.getEmployerRate(),
                        r.getBaseCalculation(), r.getCapAmount(),
                        r.getFormulaEe(), r.getFormulaEr(), r.getEvalOrder()))
                .toList();

        List<BenefitCatalogueDto> benefits = benefitRepo.findByParameterSetId(ps.getId()).stream()
                .map(b -> new BenefitCatalogueDto(b.getId(), b.getBenefitCode(),
                        b.getBenefitLabelFr(), b.getBenefitLabelEn(),
                        b.getValuationMethod(), b.getMonthlyValue(),
                        b.getEmployeeShare(), b.getEmployerShare(), b.getIsTaxable()))
                .toList();

        List<PayrollRubriqueDto> rubriques = rubriqueRepo.findByParameterSetId(ps.getId()).stream()
                .map(r -> new PayrollRubriqueDto(r.getId(), r.getCode(),
                        r.getLabelFr(), r.getLabelEn(), r.getNature(), r.getCalcMode(),
                        r.getAmount(), r.getRate(), r.getCapAmount(),
                        r.getEmployerSharePct(), r.getEmployeeSharePct(),
                        r.getIsSubjectToSocialCharges(), r.getIsSubjectToIrpp(),
                        r.getDirection(), r.getContractTypes(), r.getIsActive(),
                        r.getFormulaExpression(), r.getDisplayOrder(), r.getCreatedAt()))
                .toList();

        return new ParameterSetDto(
                ps.getId(), ps.getPaysId(), ps.getVersion(), ps.getFiscalYear(),
                ps.getStatus(), ps.getIrppBrackets(), ps.getConvergenceTolerance(),
                ps.getMaxConvergenceIterations(), ps.getCalibrationThresholdPct(),
                ps.getAbattementRatePct(), ps.getAbattementAnnualCap(),
                ps.getFamilyDeductionMarriedAmount(), ps.getFamilyDeductionPerChildAmount(),
                ps.getFamilyDeductionMaxChildren(),
                ps.getIrppBaseRoundingStep(), ps.getIrppBaseRoundingMode(),
                ps.getApprovedByHr(), ps.getApprovedByFinance(),
                ps.getApprovedAt(), ps.getActivatedAt(), ps.getChangeRationale(),
                ps.getPreviousVersionId(), ps.getCreatedAt(),
                rates, benefits, rubriques);
    }
}

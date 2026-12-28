package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.engine.PayrollSimulatorService;
import com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.daf360.payroll.engine.formula.AssemblyFormulas;
import com.daf360.payroll.engine.formula.TrFormulas;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollFormulaDtos.*;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.TrSettingsValues;
import com.daf360.payroll.modules.parameterset.entity.PayrollFormula;
import com.daf360.payroll.modules.parameterset.entity.PayrollTrSettings;
import com.daf360.payroll.modules.parameterset.repository.ParameterSetRepository;
import com.daf360.payroll.modules.parameterset.repository.PayrollFormulaRepository;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/** Formules d'assemblage d'un jeu de paramètres : lecture, enregistrement (tout statut), aperçu. */
@Service
public class PayrollFormulaService {

    private final ParameterSetRepository paramSetRepo;
    private final PayrollFormulaRepository formulaRepo;
    private final ConfigHistoryRecorder history;
    private final ParameterSetService parameterSetService;
    private final PayrollSimulatorService simulator;

    public PayrollFormulaService(ParameterSetRepository paramSetRepo, PayrollFormulaRepository formulaRepo,
                                 ConfigHistoryRecorder history, ParameterSetService parameterSetService,
                                 PayrollSimulatorService simulator) {
        this.paramSetRepo = paramSetRepo; this.formulaRepo = formulaRepo; this.history = history;
        this.parameterSetService = parameterSetService; this.simulator = simulator;
    }

    @Transactional(readOnly = true)
    public FormulasResponse get(Long parameterSetId) {
        ParameterSet ps = find(parameterSetId);
        Map<String, String> stored = storedMap(parameterSetId);
        List<FormulaView> formulas = allCodes().stream().map(code -> {
            String custom = stored.get(code);
            String def = defaultOf(code, ps);
            List<String> allowed = List.copyOf(isTr(code) ? TrFormulas.allowedNames(code) : AssemblyFormulas.allowedNames(code));
            return new FormulaView(code, custom != null ? custom : def, def, custom != null, allowed, isTr(code) ? "TR" : "ASSEMBLY");
        }).toList();
        List<VariableView> variables = new ArrayList<>();
        AssemblyFormulas.VARIABLES.forEach(v -> variables.add(new VariableView(v.code(), v.labelFr(), v.labelEn(), v.definitionFr(), v.configLink(), "ASSEMBLY")));
        TrFormulas.VARIABLES.forEach(v -> variables.add(new VariableView(v.code(), v.labelFr(), v.labelEn(), v.definitionFr(), v.configLink(), "TR")));
        return new FormulasResponse(ps.getId(), ps.getStatus(), formulas, variables);
    }

    @Transactional
    public FormulasResponse save(Long parameterSetId, Long userId, List<FormulaInput> inputs) {
        ParameterSet ps = find(parameterSetId);
        List<String> errors = new ArrayList<>();
        Map<String, String> wanted = new LinkedHashMap<>();
        for (FormulaInput in : inputs == null ? List.<FormulaInput>of() : inputs) {
            if (in == null || in.code() == null || !known(in.code()))
                throw new AssemblyFormulaException("Formule inconnue : " + (in == null ? null : in.code()));
            String e = in.expression() == null ? "" : in.expression().trim();
            // « égale au défaut » : défaut de la méthode TR en vigueur (celle enregistrée)
            if (e.isEmpty() || e.equals(defaultOf(in.code(), ps))) { wanted.put(in.code(), null); continue; }
            for (String err : validate(in.code(), e)) errors.add(in.code() + " : " + err);
            wanted.put(in.code(), e);
        }
        if (!errors.isEmpty()) throw new AssemblyFormulaException(String.join(" ; ", errors));

        List<PayrollFormula> current = formulaRepo.findByParameterSetId(parameterSetId);
        Map<String, PayrollFormula> byCode = new HashMap<>();
        current.forEach(f -> byCode.put(f.getCode(), f));
        Map<String, String> before = snapshot(current, ps);
        List<PayrollFormula> toSave = new ArrayList<>();
        List<PayrollFormula> toDelete = new ArrayList<>();
        wanted.forEach((code, expr) -> {
            PayrollFormula f = byCode.get(code);
            if (expr == null) { if (f != null) toDelete.add(f); return; }
            if (f == null) { f = new PayrollFormula(); f.setParameterSetId(parameterSetId); f.setCode(code); }
            if (expr.equals(f.getExpression())) return;
            f.setExpression(expr); f.setUpdatedBy(userId); f.setUpdatedAt(OffsetDateTime.now());
            toSave.add(f);
        });
        // Le jeu chargé porte ses formules (association EAGER) : garder sa collection alignée, sinon
        // Hibernate refuse le flush (instance supprimée encore référencée par le jeu).
        if (!toDelete.isEmpty()) {
            if (ps.getFormulas() != null) ps.getFormulas().removeIf(f -> toDelete.stream().anyMatch(d -> d.getCode().equals(f.getCode())));
            formulaRepo.deleteAll(toDelete);
        }
        if (!toSave.isEmpty()) {
            List<PayrollFormula> saved = formulaRepo.saveAll(toSave);
            if (ps.getFormulas() != null && saved != null)
                for (PayrollFormula f : saved) if (!ps.getFormulas().contains(f)) ps.getFormulas().add(f);
        }

        Map<String, String> after = new LinkedHashMap<>(before);
        wanted.forEach((code, expr) -> after.put(code, expr == null ? defaultOf(code, ps) : expr));
        history.record(ConfigHistoryRecorder.PARAMETER_SET, ps.getId(), ps.getPaysId(),
                "v" + ps.getVersion() + " · " + ps.getFiscalYear(), "UPDATE_FORMULAS",
                ConfigHistoryRecorder.diff(before, after), null, false);
        return get(parameterSetId);
    }

    @Transactional(readOnly = true)
    public List<PreviewResult> preview(Long parameterSetId, PreviewRequest req) {
        ParameterSet stored = find(parameterSetId);
        Map<String, String> proposed = new LinkedHashMap<>(stored.customFormulas());
        proposed.putAll(stored.customTrFormulas());   // les formules TR enregistrées restent des deux côtés
        TrSettingsValues trIn = req.trSettings();
        // méthode en vigueur côté candidat : proposée si des réglages sont fournis, sinon enregistrée
        String proposedMethod = trIn != null ? trIn.grossUpMethod() : method(stored);
        List<String> errors = new ArrayList<>();
        for (FormulaInput in : req.formulas() == null ? List.<FormulaInput>of() : req.formulas()) {
            if (in == null || in.code() == null || !known(in.code()))
                throw new AssemblyFormulaException("Formule inconnue : " + (in == null ? null : in.code()));
            String e = in.expression() == null ? "" : in.expression().trim();
            String def = isTr(in.code()) ? TrFormulas.defaultOf(in.code(), proposedMethod) : AssemblyFormulas.defaultOf(in.code());
            if (e.isEmpty() || e.equals(def)) proposed.remove(in.code());
            else {
                for (String err : validate(in.code(), e)) errors.add(in.code() + " : " + err);
                proposed.put(in.code(), e);
            }
        }
        if (trIn != null) errors.addAll(PayrollTrSettingsService.validate(trIn));
        if (!errors.isEmpty()) throw new AssemblyFormulaException(String.join(" ; ", errors));
        ParameterSet candidate = detachedWith(stored, proposed, trIn);
        List<PreviewResult> out = new ArrayList<>();
        for (PreviewCase c : req.cases() == null ? List.<PreviewCase>of() : req.cases()) {
            PreviewSide before;
            try { before = side(run(stored, c)); }
            catch (RuntimeException e) { out.add(new PreviewResult(c.label(), null, null, e.getMessage())); continue; }
            try { out.add(new PreviewResult(c.label(), before, side(run(candidate, c)), null)); }
            catch (RuntimeException e) { out.add(new PreviewResult(c.label(), before, null, e.getMessage())); }
        }
        return out;
    }

    private PayrollResult run(ParameterSet ps, PreviewCase c) {
        String contract = c.contractType() == null ? "CDI" : c.contractType();
        var rates = parameterSetService.loadRates(ps.getId());
        var benefits = List.<com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue>of();
        var rubriques = parameterSetService.loadRubriques(ps.getId());
        boolean married = Boolean.TRUE.equals(c.married());
        int children = c.children() == null ? 0 : c.children();
        return "NET_TO_BRUT".equals(c.direction())
                ? simulator.computeFromNet(c.amount(), ps, rates, benefits, rubriques, contract, 22, married, children,
                        PayrollSimulatorService.TaxOptions.DEFAULT)
                : simulator.computeFromGross(c.amount(), ps, rates, benefits, rubriques, contract, 22, married, children,
                        PayrollSimulatorService.TaxOptions.DEFAULT);
    }

    private static PreviewSide side(PayrollResult r) {
        List<TrLineSide> tr = r.netGarantiLines() == null ? List.of() : r.netGarantiLines().stream()
                .map(l -> new TrLineSide(l.rubrique() == null ? null : l.rubrique().getCode(), l.variables(), l.irppPart(), l.cssPart(),
                        l.cnssExcessEmployee(), l.cnssExcessEmployer()))
                .toList();
        return new PreviewSide(r.formulaVariables(), r.gross(), r.taxableBase(), r.netInHand(), r.loadedCost(), r.baseGross(), tr);
    }

    /** Copie non gérée par JPA du jeu, avec les formules proposées : rien n'est jamais écrit. */
    private static ParameterSet detachedWith(ParameterSet stored, Map<String, String> formulas, TrSettingsValues trIn) {
        ParameterSet copy = new ParameterSet();
        BeanUtils.copyProperties(stored, copy, "formulas", "trSettingsRows");
        List<PayrollFormula> list = new ArrayList<>();
        formulas.forEach((code, expr) -> {
            PayrollFormula f = new PayrollFormula();
            f.setParameterSetId(stored.getId()); f.setCode(code); f.setExpression(expr);
            list.add(f);
        });
        copy.setFormulas(list);
        Set<PayrollTrSettings> tr = new HashSet<>();
        if (trIn == null) { if (stored.trSettings() != null) tr.add(stored.trSettings()); }
        else if (!trIn.allNull()) {
            PayrollTrSettings s = new PayrollTrSettings();
            s.setParameterSetId(stored.getId()); s.setGrossUpMethod(trIn.grossUpMethod()); s.setFullMonthDays(trIn.fullMonthDays());
            s.setFaceValuePerDay(trIn.faceValuePerDay()); s.setCnssExemptPerDay(trIn.cnssExemptPerDay());
            s.setCnssExcessMode(trIn.cnssExcessMode()); s.setSettleCnssInDecember(trIn.settleCnssInDecember());
            tr.add(s);
        }
        copy.setTrSettingsRows(tr);
        return copy;
    }

    private Map<String, String> storedMap(Long id) {
        Map<String, String> m = new LinkedHashMap<>();
        formulaRepo.findByParameterSetId(id).forEach(f -> m.put(f.getCode(), f.getExpression()));
        Map<String, String> out = new LinkedHashMap<>(AssemblyFormulas.custom(m));
        out.putAll(TrFormulas.custom(m));
        return out;
    }

    private static Map<String, String> snapshot(List<PayrollFormula> current, ParameterSet ps) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String code : allCodes()) m.put(code, defaultOf(code, ps));
        current.forEach(f -> m.put(f.getCode(), f.getExpression()));
        return m;
    }

    private static boolean isTr(String code) { return TrFormulas.CODES.contains(code); }
    private static boolean known(String code) { return AssemblyFormulas.CODES.contains(code) || isTr(code); }
    private static String method(ParameterSet ps) { return ps.trSettings() == null ? null : ps.trSettings().getGrossUpMethod(); }
    private static String defaultOf(String code, ParameterSet ps) {
        return isTr(code) ? TrFormulas.defaultOf(code, method(ps)) : AssemblyFormulas.defaultOf(code);
    }
    private static List<String> validate(String code, String e) {
        return isTr(code) ? TrFormulas.validate(code, e) : AssemblyFormulas.validate(code, e);
    }
    private static List<String> allCodes() {
        List<String> l = new ArrayList<>(AssemblyFormulas.CODES); l.addAll(TrFormulas.CODES); return l;
    }

    private ParameterSet find(Long id) {
        return paramSetRepo.findById(id).orElseThrow(() -> new NoSuchElementException("Jeu de paramètres introuvable : " + id));
    }
}

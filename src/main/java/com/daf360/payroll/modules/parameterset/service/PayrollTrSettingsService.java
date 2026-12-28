package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.engine.PayrollSimulatorService;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.*;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollTrSettings;
import com.daf360.payroll.modules.parameterset.repository.ParameterSetRepository;
import com.daf360.payroll.modules.parameterset.repository.PayrollTrSettingsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/** Réglages du ticket restaurant d'un jeu de paramètres : lecture, enregistrement (tout statut, historisé). */
@Service
public class PayrollTrSettingsService {

    public static final List<String> METHODS = List.of("NET_CONTRACTUEL", "EXACT", "ONE_PASS");
    public static final List<String> CNSS_MODES = List.of("NONE", "MONTHLY", "ACCRUED_YEAR_END");
    /** Défauts du moteur (PayrollSimulatorService) ; faceValuePerDay null = montant ÷ jours d'un mois complet. */
    public static final TrSettingsValues DEFAULTS = new TrSettingsValues("NET_CONTRACTUEL",
            PayrollSimulatorService.FULL_VOUCHER_DAYS, null, PayrollSimulatorService.DEFAULT_CNSS_EXEMPT_PER_DAY,
            "ACCRUED_YEAR_END", false);

    private final ParameterSetRepository sets;
    private final PayrollTrSettingsRepository repo;
    private final ConfigHistoryRecorder history;
    private final ParameterSetService parameterSetService;

    public PayrollTrSettingsService(ParameterSetRepository sets, PayrollTrSettingsRepository repo,
                                    ConfigHistoryRecorder history, ParameterSetService parameterSetService) {
        this.sets = sets; this.repo = repo; this.history = history; this.parameterSetService = parameterSetService;
    }

    @Transactional(readOnly = true)
    public TrSettingsResponse get(Long parameterSetId) {
        find(parameterSetId);
        TrSettingsValues saved = repo.findByParameterSetId(parameterSetId).map(PayrollTrSettingsService::values)
                .orElse(new TrSettingsValues(null, null, null, null, null, null));
        boolean hasVoucher = parameterSetService.loadRubriques(parameterSetId).stream()
                .anyMatch(r -> "NET_GARANTI".equals(r.getCalcMode()) && !Boolean.FALSE.equals(r.getIsActive()));
        return new TrSettingsResponse(parameterSetId, saved, effective(saved), DEFAULTS, METHODS, CNSS_MODES, hasVoucher);
    }

    @Transactional
    public TrSettingsResponse save(Long parameterSetId, Long userId, TrSettingsValues in) {
        ParameterSet ps = find(parameterSetId);
        TrSettingsValues v = in == null ? new TrSettingsValues(null, null, null, null, null, null) : in;
        List<String> errors = validate(v);
        if (!errors.isEmpty()) throw new AssemblyFormulaException(String.join(" ; ", errors));

        Optional<PayrollTrSettings> current = repo.findByParameterSetId(parameterSetId);
        Map<String, String> before = asMap(effective(current.map(PayrollTrSettingsService::values)
                .orElse(new TrSettingsValues(null, null, null, null, null, null))));
        if (v.allNull()) {
            current.ifPresent(row -> {
                if (ps.getTrSettingsRows() != null) ps.getTrSettingsRows().clear();   // keep the EAGER collection in sync
                repo.delete(row);
            });
        } else {
            PayrollTrSettings row = current.orElseGet(() -> { PayrollTrSettings n = new PayrollTrSettings(); n.setParameterSetId(parameterSetId); return n; });
            row.setGrossUpMethod(v.grossUpMethod()); row.setFullMonthDays(v.fullMonthDays());
            row.setFaceValuePerDay(v.faceValuePerDay()); row.setCnssExemptPerDay(v.cnssExemptPerDay());
            row.setCnssExcessMode(v.cnssExcessMode()); row.setSettleCnssInDecember(v.settleCnssInDecember());
            row.setUpdatedBy(userId); row.setUpdatedAt(OffsetDateTime.now());
            PayrollTrSettings saved = repo.save(row);
            if (ps.getTrSettingsRows() == null) ps.setTrSettingsRows(new HashSet<>());
            ps.getTrSettingsRows().clear();
            ps.getTrSettingsRows().add(saved);
        }
        history.record(ConfigHistoryRecorder.PARAMETER_SET, ps.getId(), ps.getPaysId(),
                "v" + ps.getVersion() + " · " + ps.getFiscalYear(), "UPDATE_TR_SETTINGS",
                ConfigHistoryRecorder.diff(before, asMap(effective(v))), null, false);
        return get(parameterSetId);
    }

    public static List<String> validate(TrSettingsValues v) {
        List<String> e = new ArrayList<>();
        if (v.grossUpMethod() != null && !METHODS.contains(v.grossUpMethod()))
            e.add("Méthode de calcul du brut TR inconnue : " + v.grossUpMethod());
        if (v.fullMonthDays() != null && (v.fullMonthDays() < 1 || v.fullMonthDays() > 31))
            e.add("Les jours d'un mois complet doivent être entre 1 et 31");
        if (v.faceValuePerDay() != null && v.faceValuePerDay().signum() < 0) e.add("La valeur faciale ne peut pas être négative");
        if (v.cnssExemptPerDay() != null && v.cnssExemptPerDay().signum() < 0) e.add("La part exonérée ne peut pas être négative");
        if (v.cnssExcessMode() != null && !CNSS_MODES.contains(v.cnssExcessMode()))
            e.add("Mode CNSS sur l'excédent inconnu : " + v.cnssExcessMode());
        return e;
    }

    /** Valeurs appliquées : enregistrées, sinon défauts. */
    public static TrSettingsValues effective(TrSettingsValues s) {
        return new TrSettingsValues(
                s.grossUpMethod() != null ? s.grossUpMethod() : DEFAULTS.grossUpMethod(),
                s.fullMonthDays() != null ? s.fullMonthDays() : DEFAULTS.fullMonthDays(),
                s.faceValuePerDay(),
                s.cnssExemptPerDay() != null ? s.cnssExemptPerDay() : DEFAULTS.cnssExemptPerDay(),
                s.cnssExcessMode() != null ? s.cnssExcessMode() : DEFAULTS.cnssExcessMode(),
                s.settleCnssInDecember() != null ? s.settleCnssInDecember() : DEFAULTS.settleCnssInDecember());
    }

    public static TrSettingsValues values(PayrollTrSettings s) {
        return new TrSettingsValues(s.getGrossUpMethod(), s.getFullMonthDays(), s.getFaceValuePerDay(),
                s.getCnssExemptPerDay(), s.getCnssExcessMode(), s.getSettleCnssInDecember());
    }

    private static Map<String, String> asMap(TrSettingsValues v) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Méthode brut TR", v.grossUpMethod());
        m.put("Jours mois complet", String.valueOf(v.fullMonthDays()));
        m.put("Valeur faciale / jour", v.faceValuePerDay() == null ? "auto" : v.faceValuePerDay().stripTrailingZeros().toPlainString());
        m.put("Part exonérée CNSS / jour", v.cnssExemptPerDay() == null ? null : v.cnssExemptPerDay().stripTrailingZeros().toPlainString());
        m.put("CNSS excédent", v.cnssExcessMode());
        m.put("Régularisation décembre", String.valueOf(v.settleCnssInDecember()));
        return m;
    }

    private ParameterSet find(Long id) {
        return sets.findById(id).orElseThrow(() -> new NoSuchElementException("Jeu de paramètres introuvable : " + id));
    }
}

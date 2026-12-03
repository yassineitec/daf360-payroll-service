package com.daf360.payroll.modules.confighistory;

import com.daf360.payroll.modules.ref.service.UserContextService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;

/**
 * ONE way every payroll configuration screen records its changes (payroll_config_history):
 * what changed, before → after, who, when — for the « Historique » of a parameter set, of an
 * advance rule…
 *
 * <p>Values are written readable (labels, plain numbers), only the ones that changed. The author
 * is the caller of the request ({@link UserContextService#currentUserId()}), so the services do
 * not have to pass it around. Never throws: a history line that cannot be written must not undo
 * the change it describes.
 */
@Slf4j
@Component
public class ConfigHistoryRecorder {

    public static final String PARAMETER_SET  = "PARAMETER_SET";
    public static final String ADVANCE_POLICY = "ADVANCE_POLICY";
    public static final String PAYROLL_COUNTRY  = "PAYROLL_COUNTRY";
    public static final String ENGINE_PARAM_SET = "ENGINE_PARAM_SET";
    public static final String ENGINE_RUBRIQUE  = "ENGINE_RUBRIQUE";

    /** A payroll country as Admin › Pays compares it. */
    public static java.util.Map<String, String> countrySnapshot(com.daf360.payroll.modules.payroll.entity.PayrollCountry c) {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("currencyCode", c.getCurrencyCode());
        m.put("eurRate", num(c.getEurRate()));
        m.put("usdRate", num(c.getUsdRate()));
        m.put("chfRate", num(c.getChfRate()));
        m.put("fiscalYearStartMonth", String.valueOf(c.getFiscalYearStartMonth()));
        m.put("forexApiSources", c.getForexApiSources());
        m.put("active", String.valueOf(c.isActive()));
        return m;
    }

    /** An engine parameter set: status, effective date, and each parameter of its JSON. */
    public static java.util.Map<String, String> engineParamSetSnapshot(com.daf360.payroll.modules.payroll.entity.PayrollParamSet p) {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("status", p.getStatus());
        m.put("effectiveDate", p.getEffectiveDate() != null ? p.getEffectiveDate().toString() : null);
        try {
            if (p.getParameters() != null && p.getParameters().trim().startsWith("{")) {
                JSON.readTree(p.getParameters()).fields().forEachRemaining(e ->
                        m.put(e.getKey(), e.getValue().isValueNode() ? e.getValue().asText() : e.getValue().toString()));
            }
        } catch (Exception ignored) {
            m.put("parameters", p.getParameters());
        }
        return m;
    }

    /** An engine rubrique as Admin › Rubriques compares it. */
    public static java.util.Map<String, String> engineRubriqueSnapshot(com.daf360.payroll.modules.payroll.entity.PayrollRubriqueDef r) {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("code", r.getCode());
        m.put("labelFr", r.getLabelFr());
        m.put("labelEn", r.getLabelEn());
        m.put("strate", String.valueOf(r.getStrate()));
        m.put("nature", r.getNature());
        m.put("modeCalcul", r.getModeCalcul());
        m.put("assietteCode", r.getAssietteCode());
        m.put("paramKeyTaux", r.getParamKeyTaux());
        m.put("paramKeyPlafond", r.getParamKeyPlafond());
        m.put("paramKeyBareme", r.getParamKeyBareme());
        m.put("formulaExpression", r.getFormulaExpression());
        m.put("contractTypeFilter", r.getContractTypeFilter());
        m.put("periodicite", r.getPeriodicite());
        m.put("prorataApplicable", String.valueOf(r.isProrataApplicable()));
        m.put("displayOrder", String.valueOf(r.getDisplayOrder()));
        m.put("active", String.valueOf(r.isActive()));
        m.put("payer", r.getPayer());
        return m;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /** One changed value. {@code item} names the row it belongs to (« CNSS (CDI) »), or null. */
    public record Change(String field, String item, String before, String after) {}

    private final ConfigHistoryRepository repository;
    private final UserContextService      userContext;

    public ConfigHistoryRecorder(ConfigHistoryRepository repository, UserContextService userContext) {
        this.repository  = repository;
        this.userContext = userContext;
    }

    /** Writes one step. A modification with no change at all writes nothing. */
    public void record(String domain, Long entityId, Long paysId, String reference, String action,
                       List<Change> changes, String comment, boolean evenWithoutChange) {
        try {
            if (!evenWithoutChange && (changes == null || changes.isEmpty())) return;
            ConfigHistory h = new ConfigHistory();
            h.setDomain(domain);
            h.setEntityId(entityId);
            h.setPaysId(paysId);
            h.setReference(reference);
            h.setAction(action);
            h.setActorUserId(currentUser());
            h.setChanges(changes == null || changes.isEmpty() ? null : JSON.writeValueAsString(changes));
            h.setComment(comment == null || comment.isBlank() ? null
                    : comment.length() > 1000 ? comment.substring(0, 1000) : comment.trim());
            repository.save(h);
        } catch (Exception e) {
            log.warn("Configuration history not written ({} {} #{}): {}", action, domain, entityId, e.getMessage());
        }
    }

    private Long currentUser() {
        try {
            return userContext.currentUserId();
        } catch (Exception e) {
            return null;
        }
    }

    // ── Diff helpers ────────────────────────────────────────────────────────

    /** Two flat snapshots (field → value) → the fields whose value differs. */
    public static List<Change> diff(Map<String, String> before, Map<String, String> after) {
        Set<String> keys = new LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        List<Change> out = new ArrayList<>();
        for (String k : keys) {
            String b = before.get(k), a = after.get(k);
            if (!Objects.equals(b, a)) out.add(new Change(k, null, b, a));
        }
        return out;
    }

    /**
     * Two lists of rows (charges, benefits, rubriques…) → rows added, removed, and the fields
     * changed in the rows kept. {@code key} identifies a row across the save (its code);
     * {@code label} names it in the history; {@code fields} is its readable snapshot.
     */
    public static <T> List<Change> diffRows(List<T> before, List<T> after, Function<T, String> key,
                                            Function<T, String> label, Function<T, Map<String, String>> fields) {
        Map<String, T> old = new LinkedHashMap<>();
        before.forEach(r -> old.put(key.apply(r), r));
        Map<String, T> now = new LinkedHashMap<>();
        after.forEach(r -> now.put(key.apply(r), r));

        List<Change> out = new ArrayList<>();
        for (var e : now.entrySet()) {
            T was = old.get(e.getKey());
            if (was == null) {
                out.add(new Change("ROW_ADDED", label.apply(e.getValue()), null, summary(fields.apply(e.getValue()))));
            } else {
                for (Change c : diff(fields.apply(was), fields.apply(e.getValue()))) {
                    out.add(new Change(c.field(), label.apply(e.getValue()), c.before(), c.after()));
                }
            }
        }
        for (var e : old.entrySet()) {
            if (!now.containsKey(e.getKey())) {
                out.add(new Change("ROW_REMOVED", label.apply(e.getValue()), summary(fields.apply(e.getValue())), null));
            }
        }
        return out;
    }

    /**
     * The whole row, for an added or removed one, as a JSON object {field: value} (empty values
     * left out): the screen translates each field label, as for a single change.
     */
    private static String summary(Map<String, String> fields) {
        Map<String, String> kept = new LinkedHashMap<>();
        fields.forEach((k, v) -> { if (v != null) kept.put(k, v); });
        try {
            return JSON.writeValueAsString(kept);
        } catch (Exception e) {
            return kept.toString();
        }
    }

    /** A number without trailing zeros (9.180 → 9.18), null kept. */
    public static String num(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    public static String str(Object v) {
        if (v == null) return null;
        String s = v.toString();
        return s.isBlank() ? null : s;
    }
}

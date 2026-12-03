package com.daf360.payroll.modules.confighistory;

import com.daf360.payroll.common.export.ExportLang;
import com.daf360.payroll.common.export.XlsxExport;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.Change;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Reads the payroll configuration history of one object (a parameter set, an advance rule…) in
 * the shape every « Historique » table of the platform uses, and writes its Excel export.
 *
 * <p>The caller checks access BEFORE calling (same rule as reading the object itself) and may
 * add steps rebuilt from the object's own columns for what predates the journal.
 */
@Service
@Transactional(readOnly = true)
public class ConfigHistoryService {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Area of a step, for the filter and the badge. */
    private static final Map<String, String> CATEGORY = Map.ofEntries(
            Map.entry("UPDATE_FIELDS",    "PARAMETRES"),
            Map.entry("UPDATE_RATES",     "CHARGES"),
            Map.entry("UPDATE_BENEFITS",  "AVANTAGES"),
            Map.entry("UPDATE_RUBRIQUES", "RUBRIQUES"),
            Map.entry("CREATE_POLICY",    "REGLES"),
            Map.entry("UPDATE_POLICY",    "REGLES"),
            Map.entry("CREATE_COUNTRY",   "PAYS"),
            Map.entry("UPDATE_COUNTRY",   "PAYS"),
            Map.entry("CREATE_ENGINE_PARAMS", "PARAMETRES"),
            Map.entry("UPDATE_ENGINE_PARAMS", "PARAMETRES"),
            Map.entry("CREATE_ENGINE_RUBRIQUE", "RUBRIQUES"),
            Map.entry("UPDATE_ENGINE_RUBRIQUE", "RUBRIQUES"));

    public record Entry(String id, String category, String eventType, OffsetDateTime performedAt,
                        Long userId, String userName, String reference, String comment, List<Change> changes) {}

    private final ConfigHistoryRepository repository;
    private final UsersRefRepository      usersRefRepo;

    public ConfigHistoryService(ConfigHistoryRepository repository, UsersRefRepository usersRefRepo) {
        this.repository   = repository;
        this.usersRefRepo = usersRefRepo;
    }

    public static String categoryOf(String action) {
        return CATEGORY.getOrDefault(action, "CYCLE");
    }

    /**
     * The journal of one object, plus {@code rebuilt} steps for what it does not hold (kept only
     * when the journal has no step of the same action), newest first.
     */
    public List<Entry> history(String domain, Long entityId, List<Entry> rebuilt) {
        List<Entry> out = new ArrayList<>();
        for (ConfigHistory h : repository.findByDomainAndEntityIdOrderByCreatedAtAscIdAsc(domain, entityId)) {
            out.add(new Entry("H-" + h.getId(), categoryOf(h.getAction()), h.getAction(), h.getCreatedAt(),
                    h.getActorUserId(), null, h.getReference(), h.getComment(), parse(h.getChanges())));
        }
        Set<String> logged = out.stream().map(Entry::eventType).collect(Collectors.toSet());
        if (rebuilt != null) rebuilt.stream().filter(e -> !logged.contains(e.eventType())).forEach(out::add);

        Set<Long> ids = out.stream().map(Entry::userId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = new HashMap<>();
        if (!ids.isEmpty()) usersRefRepo.findAllById(ids).forEach(u -> names.put(u.getId(), u.getFullName()));

        return out.stream()
                .map(e -> new Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .sorted(Comparator.comparing(Entry::performedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Entry::id, Comparator.reverseOrder()))
                .toList();
    }

    /**
     * « Activité » of one Admin section, for one country (or every country for Admin › Pays):
     * countries, engine parameters (with their approval circuit), engine rubriques, or the
     * benefits of the parameter sets. Newest first, each line naming its object.
     */
    public List<Entry> section(String section, Long paysId) {
        List<String> domains;
        java.util.function.Predicate<ConfigHistory> keep = h -> true;
        switch (section == null ? "" : section) {
            case "countries"     -> domains = List.of(ConfigHistoryRecorder.PAYROLL_COUNTRY);
            case "engine-params" -> domains = List.of(ConfigHistoryRecorder.ENGINE_PARAM_SET);
            case "rubriques"     -> domains = List.of(ConfigHistoryRecorder.ENGINE_RUBRIQUE);
            case "benefits"      -> {
                domains = List.of(ConfigHistoryRecorder.PARAMETER_SET);
                keep = h -> "UPDATE_BENEFITS".equals(h.getAction());
            }
            default -> { return List.of(); }
        }
        List<ConfigHistory> rows = paysId == null
                ? repository.findTop1000ByDomainInOrderByCreatedAtDescIdDesc(domains)
                : repository.findTop1000ByDomainInAndPaysIdOrderByCreatedAtDescIdDesc(domains, paysId);
        List<Entry> out = new ArrayList<>();
        for (ConfigHistory h : rows) {
            if (!keep.test(h)) continue;
            out.add(new Entry("H-" + h.getId(), categoryOf(h.getAction()), h.getAction(), h.getCreatedAt(),
                    h.getActorUserId(), null, h.getReference(), h.getComment(), parse(h.getChanges())));
        }
        Set<Long> ids = out.stream().map(Entry::userId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = new HashMap<>();
        if (!ids.isEmpty()) usersRefRepo.findAllById(ids).forEach(u -> names.put(u.getId(), u.getFullName()));
        return out.stream()
                .map(e -> new Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .toList();
    }

    private static List<Change> parse(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return JSON.readValue(json, new TypeReference<List<Change>>() {});
        } catch (Exception e) {
            return List.of(new Change("detail", null, null, json));
        }
    }

    // ── Excel export ────────────────────────────────────────────────────────

    /** One line as the tab shows it — labels already translated by the screen. */
    public record ExportRow(String id, String date, String category, String event,
                            String user, String details) {}

    /**
     * The tab's rows in screen order. Only the rows of THIS object's history are written — an
     * unknown id is dropped, so the file never carries lines the caller could not read.
     */
    public ResponseEntity<byte[]> export(List<Entry> history, List<ExportRow> rows, String fileStem, ExportLang lang) {
        List<ExportRow> requested = rows == null ? List.of() : rows;
        if (requested.size() > 50_000) throw new IllegalArgumentException("Trop de lignes à exporter");
        Set<String> known = history.stream().map(Entry::id).collect(Collectors.toSet());
        List<List<Object>> sheet = requested.stream()
                .filter(r -> r != null && r.id() != null && known.contains(r.id()))
                .map(r -> Arrays.<Object>asList(cell(r.date()), cell(r.category()), cell(r.event()),
                        cell(r.user()), cell(r.details())))
                .toList();
        byte[] bytes = XlsxExport.write(List.of(new XlsxExport.SheetData(
                lang.pick("Historique", "History"),
                List.of(lang.pick("Date", "Date"), lang.pick("Domaine", "Area"), lang.pick("Événement", "Event"),
                        lang.pick("Par", "By"), lang.pick("Détail", "Details")),
                sheet)));
        return XlsxExport.attachment(bytes, lang.pick("Historique_", "History_") + fileStem + ".xlsx");
    }

    private static String cell(String v) {
        if (v == null || v.isBlank()) return "—";
        return v.length() > 32_000 ? v.substring(0, 32_000) : v;
    }
}

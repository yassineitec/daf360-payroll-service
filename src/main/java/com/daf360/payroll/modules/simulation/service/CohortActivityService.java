package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * « Activité » of /payroll/cohort. Cohort simulations stay out of the database on purpose (they
 * carry real employees' pay): this journal keeps only WHO ran or exported WHAT — country,
 * filters, simulated change, number of employees — never an amount.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CohortActivityService {

    public record Change(String field, String before, String after) {}

    public record Entry(String id, String category, String eventType, OffsetDateTime performedAt,
                        Long userId, String userName, String reference, String comment, List<Change> changes) {}

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate       jdbc;
    private final UsersRefRepository users;

    /** One line — never fails the run or export it describes. */
    public void record(String action, Long paysId, Long actorId, Map<String, String> scope, Integer headcount) {
        record(action, paysId, actorId, scope, headcount, null);
    }

    /** {@code ref} : référence de LA simulation (générée par l'écran, gardée dans son historique). */
    public void record(String action, Long paysId, Long actorId, Map<String, String> scope, Integer headcount, String ref) {
        try {
            Map<String, String> clean = new LinkedHashMap<>();
            if (scope != null) scope.forEach((k, v) -> { if (v != null && !v.isBlank()) clean.put(k, v); });
            String r = ref == null || ref.isBlank() ? null : ref.trim().length() > 64 ? ref.trim().substring(0, 64) : ref.trim();
            jdbc.update("INSERT INTO cohort_activity (pays_id, action, actor_id, scope, headcount, ref, at)"
                            + " VALUES (?, ?, ?, ?, ?, ?, SYSDATETIMEOFFSET())",
                    paysId, action, actorId, clean.isEmpty() ? null : JSON.writeValueAsString(clean), headcount, r);
        } catch (Exception e) {
            log.warn("Cohort activity {} not recorded: {}", action, e.getMessage());
        }
    }

    /** The lines of ONE cohort simulation (its reference): the run, then its exports. */
    public List<Entry> activity(String ref) {
        List<Entry> out = new ArrayList<>();
        if (ref == null || ref.isBlank()) return out;
        try {
            jdbc.query("SELECT id, pays_id, action, actor_id, scope, headcount, at FROM cohort_activity WHERE ref = ?",
                    rs -> {
                        String action = rs.getString("action");
                        List<Change> changes = new ArrayList<>();
                        Map<String, String> scope = parse(rs.getString("scope"));
                        String title = scope.remove("title");
                        scope.forEach((k, v) -> changes.add(new Change(k, null, v)));
                        Object hc = rs.getObject("headcount");
                        if (hc != null) changes.add(new Change("headcount", null, String.valueOf(hc)));
                        out.add(new Entry("C-" + rs.getLong("id"), action.startsWith("EXPORT") ? "EXPORT" : "SIMULATION",
                                action, rs.getObject("at", OffsetDateTime.class),
                                rs.getObject("actor_id") != null ? rs.getLong("actor_id") : null, null, title, null, changes));
                    }, ref.trim());
        } catch (Exception e) {
            log.debug("cohort_activity unreadable: {}", e.getMessage());
        }
        Set<Long> ids = out.stream().map(Entry::userId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = users.findAllById(ids).stream()
                .collect(Collectors.toMap(UsersRef::getId, u -> Objects.toString(u.getFullName(), "#" + u.getId()), (a, b) -> a));
        return out.stream()
                .map(e -> new Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .sorted(Comparator.comparing(Entry::performedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    private static Map<String, String> parse(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            return JSON.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }
}

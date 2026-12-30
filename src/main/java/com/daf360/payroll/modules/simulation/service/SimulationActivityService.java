package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * « Activité » of a saved simulation (/payroll/simulator/:id). A simulation is never updated:
 * « Modifier » saves a new one, linked back through {@code source_simulation_id}. The panel
 * shows its creation (who, when, inputs and result), the version it was edited from, every
 * newer version made from it (inputs before → after), and its Excel / PDF exports
 * ({@code simulation_activity}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SimulationActivityService {

    public record Change(String field, String before, String after) {}

    public record Entry(String id, String category, String eventType, OffsetDateTime performedAt,
                        Long userId, String userName, String reference, String comment, List<Change> changes) {}

    private record Sim(long id, Long by, OffsetDateTime at, Long source, Map<String, String> facts) {}

    private static final String COLS = "id, simulated_by, simulated_at, source_simulation_id, input_net, gross, loaded_cost,"
            + " local_currency, contract_type, mode, candidate_label, poste";

    private final JdbcTemplate       jdbc;
    private final UsersRefRepository users;

    /** Links a new simulation to the one it was edited from (same country only). */
    @Transactional
    public void linkSource(Long simulationId, Long sourceId) {
        if (simulationId == null || sourceId == null || simulationId.equals(sourceId)) return;
        try {
            jdbc.update("UPDATE s SET source_simulation_id = ? FROM simulation_results s"
                    + " JOIN simulation_results p ON p.id = ? AND p.pays_id = s.pays_id WHERE s.id = ?",
                    sourceId, sourceId, simulationId);
        } catch (Exception e) {
            log.warn("Simulation {} not linked to {}: {}", simulationId, sourceId, e.getMessage());
        }
    }

    /** One export (EXPORT_XLSX / EXPORT_PDF) — never fails the export it describes. */
    public void record(Long simulationId, String action, Long actorId) {
        try {
            jdbc.update("INSERT INTO simulation_activity (simulation_id, action, actor_id, at) VALUES (?, ?, ?, SYSDATETIMEOFFSET())",
                    simulationId, action, actorId);
        } catch (Exception e) {
            log.warn("Simulation {} activity {} not recorded: {}", simulationId, action, e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<Entry> activity(Long id) {
        List<Sim> self = jdbc.query("SELECT " + COLS + " FROM simulation_results WHERE id = ?", (rs, i) -> sim(rs), id);
        if (self.isEmpty()) return List.of();
        Sim s = self.get(0);
        List<Entry> out = new ArrayList<>();

        List<Change> created = new ArrayList<>();
        s.facts().forEach((k, v) -> { if (v != null) created.add(new Change(k, null, v)); });
        out.add(new Entry("C-" + s.id(), "CREATION", s.source() != null ? "CREATED_FROM_EDIT" : "CREATED", s.at(),
                s.by(), null, s.source() != null ? "#" + s.source() : null, null, created));

        for (Sim child : jdbc.query("SELECT " + COLS + " FROM simulation_results WHERE source_simulation_id = ? AND is_saved = 1 ORDER BY simulated_at",
                (rs, i) -> sim(rs), id)) {
            List<Change> diff = new ArrayList<>();
            child.facts().forEach((k, v) -> {
                String before = s.facts().get(k);
                if (!Objects.equals(before, v)) diff.add(new Change(k, before, v));
            });
            out.add(new Entry("M-" + child.id(), "MODIFICATION", "EDITED", child.at(), child.by(), null,
                    "#" + child.id(), null, diff));
        }

        try {
            jdbc.query("SELECT id, action, actor_id, at FROM simulation_activity WHERE simulation_id = ?", rs -> {
                out.add(new Entry("X-" + rs.getLong("id"), "EXPORT", rs.getString("action"),
                        rs.getObject("at", OffsetDateTime.class),
                        rs.getObject("actor_id") != null ? rs.getLong("actor_id") : null, null, null, null, List.of()));
            }, id);
        } catch (Exception e) {
            log.debug("simulation_activity unreadable: {}", e.getMessage());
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

    private static Sim sim(java.sql.ResultSet rs) throws java.sql.SQLException {
        String cur = rs.getString("local_currency");
        Map<String, String> f = new LinkedHashMap<>();
        f.put("subject", blank(rs.getString("candidate_label")));
        f.put("poste", blank(rs.getString("poste")));
        f.put("contractType", blank(rs.getString("contract_type")));
        f.put("mode", blank(rs.getString("mode")));
        f.put("inputNet", money(rs.getBigDecimal("input_net"), cur));
        f.put("gross", money(rs.getBigDecimal("gross"), cur));
        f.put("loadedCost", money(rs.getBigDecimal("loaded_cost"), cur));
        return new Sim(rs.getLong("id"), rs.getObject("simulated_by") != null ? rs.getLong("simulated_by") : null,
                rs.getObject("simulated_at", OffsetDateTime.class),
                rs.getObject("source_simulation_id") != null ? rs.getLong("source_simulation_id") : null, f);
    }

    private static String money(BigDecimal v, String cur) {
        if (v == null) return null;
        String n = v.setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
        return cur != null && !cur.isBlank() ? n + " " + cur : n;
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v;
    }
}

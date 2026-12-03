package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.common.export.ExportFile;
import com.daf360.payroll.common.export.ExportLang;
import com.daf360.payroll.common.export.ExportRows;
import com.daf360.payroll.common.export.XlsxExport;
import com.daf360.payroll.common.export.XlsxExport.SheetData;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Export Excel du tableau « Employés » d'une simulation cohorte ({@code /payroll/cohort/:id}).
 * <p>
 * Les simulations cohorte ne sont pas enregistrées côté serveur (historique du navigateur) et
 * les noms viennent de l'annuaire RH : le front envoie donc les lignes affichées — recherche et
 * tri appliqués — et le serveur les met en forme. Aucun calcul ici, aucune lecture en base.
 */
@Service
public class CohortEmployeesExportService {

    /** Garde-fou : une cohorte compte au plus quelques centaines d'employés. */
    private static final int MAX_ROWS = 10_000;

    public record Row(String name, String contract,
                      BigDecimal netBefore, BigDecimal netAfter,
                      BigDecimal grossBefore, BigDecimal grossAfter,
                      BigDecimal costBefore, BigDecimal costAfter,
                      BigDecimal delta, BigDecimal deltaPct, String flags) {}

    /** {@code scope} : « BC1 · Génie civil · CDI » ; {@code change} : « +5 % du net ». */
    public record Request(String scope, String change, String currency, List<Row> rows) {}

    public ExportFile exportXlsx(Request req, ExportLang lang) {
        List<Row> source = req != null && req.rows() != null ? req.rows() : List.of();
        if (source.size() > MAX_ROWS) source = source.subList(0, MAX_ROWS);
        String currency = req != null && req.currency() != null ? req.currency() : "";

        List<List<Object>> rows = new ArrayList<>(source.size());
        for (Row r : source) {
            rows.add(Arrays.asList(
                    r.name(), r.contract(), currency,
                    s2(r.netBefore()), s2(r.netAfter()),
                    s2(r.grossBefore()), s2(r.grossAfter()),
                    s2(r.costBefore()), s2(r.costAfter()),
                    s2(r.delta()), s2(r.deltaPct()), r.flags()));
        }

        List<String> headers = List.of(
                lang.pick("Employé", "Employee"),
                lang.pick("Contrat", "Contract"),
                lang.pick("Devise", "Currency"),
                lang.pick("Net actuel", "Current net"),
                lang.pick("Net nouveau", "New net"),
                lang.pick("Brut actuel", "Current gross"),
                lang.pick("Brut nouveau", "New gross"),
                lang.pick("Coût chargé actuel", "Current loaded cost"),
                lang.pick("Coût chargé nouveau", "New loaded cost"),
                lang.pick("Δ coût mensuel", "Δ monthly cost"),
                lang.pick("Δ %", "Δ %"),
                lang.pick("Indicateurs", "Flags"));

        // Feuille « Simulation » : le périmètre et la révision, pour qu'un fichier transmis se lise seul.
        List<List<Object>> info = new ArrayList<>();
        if (req != null && req.scope() != null) info.add(Arrays.asList(lang.pick("Périmètre", "Scope"), req.scope()));
        if (req != null && req.change() != null) info.add(Arrays.asList(lang.pick("Révision", "Change"), req.change()));
        info.add(Arrays.asList(lang.pick("Employés", "Employees"), source.size()));
        info.add(Arrays.asList(lang.pick("Exporté le", "Exported on"), LocalDate.now().toString()));

        byte[] bytes = XlsxExport.write(List.of(
                new SheetData(lang.pick("Employés", "Employees"), headers, rows),
                new SheetData(lang.pick("Simulation", "Simulation"),
                        List.of(lang.pick("Élément", "Item"), lang.pick("Valeur", "Value")), info)));
        String scopePart = req != null && req.scope() != null ? "_" + ExportRows.safeFilePart(req.scope()) : "";
        return ExportFile.xlsx(lang.pick("Simulation_cohorte", "Cohort_simulation") + scopePart
                + "_" + LocalDate.now() + ".xlsx", bytes);
    }

    private static BigDecimal s2(BigDecimal v) {
        return v == null ? null : v.setScale(2, RoundingMode.HALF_UP);
    }
}

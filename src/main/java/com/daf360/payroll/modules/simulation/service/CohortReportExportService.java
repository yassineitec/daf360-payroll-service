package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.common.export.ExportFile;
import com.daf360.payroll.common.export.ExportLang;
import com.daf360.payroll.common.export.ExportRows;
import com.daf360.payroll.common.export.PdfRenderClient;
import com.daf360.payroll.common.export.XlsxExport;
import com.daf360.payroll.common.export.XlsxExport.SheetData;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Export Excel / PDF de la fiche d'une simulation cohorte ({@code /payroll/cohort/:id}).
 * <p>
 * Les simulations cohorte ne sont pas enregistrées côté serveur (historique du navigateur) et
 * les noms d'employés viennent de l'annuaire RH : le front envoie donc la fiche telle qu'elle
 * est affichée, en sections (synthèse, détails, moyennes ou strates, employés, devises) — libellés
 * déjà traduits, montants en nombres. Le serveur ne calcule rien et ne lit rien en base : il met
 * en forme. Excel : une feuille par section. PDF : un tableau par section (pdf-service).
 */
@Service
@RequiredArgsConstructor
public class CohortReportExportService {

    private static final int MAX_SECTIONS = 20;
    private static final int MAX_ROWS = 10_000;

    private final PdfRenderClient pdfClient;

    /** Un tableau de la fiche. Cellules : texte ou nombre (un nombre est aligné à droite). */
    public record Section(String title, List<String> headers, List<List<Object>> rows) {}

    /** {@code title} : « Simulation cohorte — BC1 · Génie civil · CDI » ; {@code subtitle} : la révision. */
    public record Request(String title, String subtitle, List<Section> sections) {}

    public ExportFile exportXlsx(Request req, ExportLang lang) {
        List<Section> sections = sections(req);
        List<SheetData> sheets = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Section s : sections) {
            List<List<Object>> rows = new ArrayList<>();
            for (List<Object> r : rows(s)) {
                List<Object> line = new ArrayList<>(r.size());
                for (Object c : r) line.add(c instanceof Number n ? scale2(n) : c);
                rows.add(line);
            }
            sheets.add(new SheetData(uniqueSheetName(s.title(), used), headers(s), rows));
        }
        if (sheets.isEmpty()) {
            sheets.add(new SheetData(lang.pick("Simulation", "Simulation"),
                    List.of(lang.pick("Élément", "Item")), List.of()));
        }
        return ExportFile.xlsx(fileName(req, lang, "xlsx"), XlsxExport.write(sheets));
    }

    public ExportFile exportPdf(Request req, ExportLang lang) {
        NumberFormat money = NumberFormat.getNumberInstance(lang.locale());
        money.setMinimumFractionDigits(2);
        money.setMaximumFractionDigits(2);

        StringBuilder body = new StringBuilder();
        for (Section s : sections(req)) {
            List<List<Object>> rows = rows(s);
            List<String> headers = headers(s);
            boolean[] numeric = numericColumns(headers.size(), rows);
            body.append("<h2>").append(escape(s.title())).append("</h2><table><thead><tr>");
            for (int i = 0; i < headers.size(); i++) {
                body.append(numeric[i] ? "<th class=\"num\">" : "<th>").append(escape(headers.get(i))).append("</th>");
            }
            body.append("</tr></thead><tbody>");
            for (List<Object> r : rows) {
                body.append("<tr>");
                for (int i = 0; i < headers.size(); i++) {
                    Object c = i < r.size() ? r.get(i) : null;
                    String text = c == null ? "—" : c instanceof Number n ? money.format(scale2(n)) : escape(String.valueOf(c));
                    body.append(numeric[i] ? "<td class=\"num\">" : "<td>").append(text).append("</td>");
                }
                body.append("</tr>");
            }
            if (rows.isEmpty()) {
                body.append("<tr><td colspan=\"").append(Math.max(1, headers.size())).append("\" class=\"empty\">")
                        .append(lang.pick("Aucune donnée.", "No data.")).append("</td></tr>");
            }
            body.append("</tbody></table>");
        }

        String title = req != null && req.title() != null ? req.title() : lang.pick("Simulation cohorte", "Cohort simulation");
        String subtitle = req != null && req.subtitle() != null ? req.subtitle() : "";
        String html = """
                <!DOCTYPE html>
                <html lang="%s">
                <head>
                <meta charset="UTF-8"/>
                <title>%s</title>
                <style>
                  @page { size: A4 landscape; margin: 14mm 12mm; }
                  body { font-family: Arial, sans-serif; font-size: 11px; color: #191c1e; margin: 0; }
                  h1 { font-size: 17px; margin: 0 0 4px; }
                  h2 { font-size: 12px; margin: 18px 0 6px; text-transform: uppercase; letter-spacing: .04em; color: #00897b; }
                  .sub { font-size: 11px; color: #5f6368; margin-bottom: 8px; }
                  table { width: 100%%; border-collapse: collapse; }
                  th, td { padding: 6px 8px; border-bottom: 1px solid #e5e7eb; text-align: left; }
                  th { background: #f3f4f6; font-weight: 600; font-size: 10px; text-transform: uppercase; letter-spacing: .03em; }
                  thead { display: table-header-group; }
                  tr { page-break-inside: avoid; }
                  .num { text-align: right; font-variant-numeric: tabular-nums; white-space: nowrap; }
                  .empty { text-align: center; color: #5f6368; padding: 16px; }
                </style>
                </head>
                <body>
                <h1>%s</h1>
                <div class="sub">%s · %s</div>
                %s
                </body>
                </html>
                """.formatted(
                lang == ExportLang.EN ? "en" : "fr",
                escape(title), escape(title), escape(subtitle),
                lang.pick("Exporté le ", "Exported on ") + LocalDate.now(),
                body);
        String filename = fileName(req, lang, "pdf");
        return ExportFile.pdf(filename, pdfClient.render(html, filename));
    }

    // ── helpers ───────────────────────────────────────────────────────────────────

    private static List<Section> sections(Request req) {
        if (req == null || req.sections() == null) return List.of();
        List<Section> all = req.sections().stream().filter(s -> s != null && s.title() != null).toList();
        return all.size() > MAX_SECTIONS ? all.subList(0, MAX_SECTIONS) : all;
    }

    private static List<String> headers(Section s) {
        return s.headers() != null ? s.headers() : List.of();
    }

    private static List<List<Object>> rows(Section s) {
        if (s.rows() == null) return List.of();
        List<List<Object>> rows = s.rows().stream().map(r -> r != null ? r : List.<Object>of()).toList();
        return rows.size() > MAX_ROWS ? rows.subList(0, MAX_ROWS) : rows;
    }

    /** Une colonne est numérique quand toutes ses cellules non vides sont des nombres. */
    private static boolean[] numericColumns(int n, List<List<Object>> rows) {
        boolean[] numeric = new boolean[n];
        boolean[] seen = new boolean[n];
        java.util.Arrays.fill(numeric, true);
        for (List<Object> r : rows) {
            for (int i = 0; i < n && i < r.size(); i++) {
                Object c = r.get(i);
                if (c == null) continue;
                seen[i] = true;
                if (!(c instanceof Number)) numeric[i] = false;
            }
        }
        for (int i = 0; i < n; i++) numeric[i] = numeric[i] && seen[i];
        return numeric;
    }

    /** Excel : 31 caractères au plus, sans doublon (POI refuse deux feuilles du même nom). */
    private static String uniqueSheetName(String title, Set<String> used) {
        String base = title.replaceAll("[\\\\/?*\\[\\]:]", " ").trim();
        if (base.isEmpty()) base = "Section";
        if (base.length() > 28) base = base.substring(0, 28).trim();
        String name = base;
        for (int i = 2; !used.add(name.toLowerCase()); i++) name = base + " " + i;
        return name;
    }

    private static String fileName(Request req, ExportLang lang, String ext) {
        String scope = req != null && req.title() != null ? "_" + ExportRows.safeFilePart(req.title()) : "";
        if (scope.length() > 60) scope = scope.substring(0, 60);
        return lang.pick("Simulation_cohorte", "Cohort_simulation") + scope + "_" + LocalDate.now() + "." + ext;
    }

    private static BigDecimal scale2(Number n) {
        return new BigDecimal(n.toString()).setScale(2, RoundingMode.HALF_UP);
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}

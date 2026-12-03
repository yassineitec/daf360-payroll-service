package com.daf360.payroll.modules.simulation.controller;

import com.daf360.payroll.common.export.ExportLang;
import com.daf360.payroll.modules.simulation.service.CohortEmployeesExportService;
import com.daf360.payroll.modules.simulation.service.CohortReportExportService;
import com.daf360.payroll.security.PermissionCatalog;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exports de {@code /payroll/cohort/:id} — le serveur ne garde pas les simulations cohorte,
 * le front envoie ce qu'il affiche et le serveur met en forme :
 * <ul>
 *   <li>tableau « Employés » en Excel ({@link CohortEmployeesExportService}) — vue individuelle
 *       seulement (A2), ce sont des chiffres d'employés nommés ;</li>
 *   <li>fiche entière en Excel / PDF ({@link CohortReportExportService}) — mêmes droits que le
 *       calcul de groupe ; le détail par employé n'y figure que si le front l'a reçu, donc pour
 *       la vue individuelle seulement.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/payroll/simulations/cohort")
@RequiredArgsConstructor
public class CohortEmployeesExportController {

    private static final String CAN_RUN_COHORT = "hasAnyAuthority('" + PermissionCatalog.RUN_SIMULATION + "','"
            + PermissionCatalog.VIEW_AGGREGATE + "','" + PermissionCatalog.VIEW_INDIVIDUAL + "','"
            + PermissionCatalog.SUPER_ADMIN + "')";

    private final CohortEmployeesExportService exportService;
    private final CohortReportExportService reportService;

    /** « Activité » de /payroll/cohort (optionnels pour les tests construits à la main). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.daf360.payroll.modules.simulation.service.CohortActivityService cohortActivity;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.daf360.payroll.modules.ref.service.UserContextService userContext;

    private void logExport(String action, String title, String detail, String ref) {
        if (cohortActivity == null) return;
        java.util.Map<String, String> scope = new java.util.LinkedHashMap<>();
        scope.put("title", title);
        scope.put("detail", detail);
        cohortActivity.record(action, null, userContext != null ? userContext.currentUserId() : null, scope, null, ref);
    }

    @PostMapping("/employees/export.xlsx")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_INDIVIDUAL + "','" + PermissionCatalog.SUPER_ADMIN + "')")
    public ResponseEntity<byte[]> exportXlsx(@RequestBody(required = false) CohortEmployeesExportService.Request req,
                                             @RequestParam(required = false) String lang,
                                             @RequestParam(required = false) String ref) {
        logExport("EXPORT_EMPLOYEES_XLSX", req != null ? req.scope() : null, req != null ? req.change() : null, ref);
        return exportService.exportXlsx(req, ExportLang.of(lang)).toResponse();
    }

    @PostMapping("/report/export.xlsx")
    @PreAuthorize(CAN_RUN_COHORT)
    public ResponseEntity<byte[]> exportReportXlsx(@RequestBody(required = false) CohortReportExportService.Request req,
                                                   @RequestParam(required = false) String lang,
                                                   @RequestParam(required = false) String ref) {
        logExport("EXPORT_REPORT_XLSX", req != null ? req.title() : null, req != null ? req.subtitle() : null, ref);
        return reportService.exportXlsx(req, ExportLang.of(lang)).toResponse();
    }

    @PostMapping("/report/export.pdf")
    @PreAuthorize(CAN_RUN_COHORT)
    public ResponseEntity<byte[]> exportReportPdf(@RequestBody(required = false) CohortReportExportService.Request req,
                                                  @RequestParam(required = false) String lang,
                                                  @RequestParam(required = false) String ref) {
        logExport("EXPORT_REPORT_PDF", req != null ? req.title() : null, req != null ? req.subtitle() : null, ref);
        return reportService.exportPdf(req, ExportLang.of(lang)).toResponse();
    }
}

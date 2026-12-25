package com.daf360.payroll.modules.payslip.controller;

import com.daf360.payroll.modules.payslip.dto.PayslipBatchDtos.BatchDto;
import com.daf360.payroll.modules.payslip.dto.PayslipBatchDtos.SaveBatchRequest;
import com.daf360.payroll.modules.payslip.service.PayslipBatchRecordService;
import com.daf360.payroll.security.PermissionCatalog;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Lots de fiches de paie de /payroll/payslips, gardés dans la base payroll.
 *
 * <p>Le front traite le PDF auprès de daf360-rh-service (POST /api/hr/payslips/process-batch)
 * puis enregistre ici le résultat reçu. RH_MANAGE_PAYSLIPS est un code RH, le même que celui
 * qui ouvre l'écran (voir RefController#listPayrollPays).
 */
@RestController
@RequestMapping("/api/payroll/payslip-batches")
@PreAuthorize("hasAnyAuthority('RH_MANAGE_PAYSLIPS','" + PermissionCatalog.SUPER_ADMIN + "')")
public class PayslipBatchRecordController {

    private final PayslipBatchRecordService service;

    public PayslipBatchRecordController(PayslipBatchRecordService service) {
        this.service = service;
    }

    @GetMapping
    public List<BatchDto> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    public BatchDto get(@PathVariable Long id) {
        return service.get(id);
    }

    /** Lot remplacé : le remet en cours. Lot supprimé : le remet là où il était. Base seulement. */
    @PostMapping("/{id}/restore")
    public BatchDto restore(@PathVariable Long id) {
        return service.restore(id);
    }

    /** Suppression logique : le lot est gardé dans l'audit et reste restaurable. */
    @DeleteMapping("/{id}")
    public BatchDto delete(@PathVariable Long id) {
        return service.delete(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BatchDto save(@Valid @RequestBody SaveBatchRequest request) {
        return service.save(request);
    }
}

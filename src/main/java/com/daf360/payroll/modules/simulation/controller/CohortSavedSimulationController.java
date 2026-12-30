package com.daf360.payroll.modules.simulation.controller;

import com.daf360.payroll.modules.simulation.service.CohortSavedSimulationService;
import com.daf360.payroll.modules.simulation.service.CohortSavedSimulationService.Item;
import com.daf360.payroll.modules.simulation.service.CohortSavedSimulationService.SaveRequest;
import com.daf360.payroll.security.PermissionCatalog;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Simulations cohorte enregistrées (V36) — l'onglet « Cohorte » de l'historique des
 * simulations, et « Enregistrer » à la fin d'un calcul sur /payroll/cohort. Pas de `paysId`
 * en paramètre : la liste rend tout le périmètre pays de l'utilisateur, le front filtre selon
 * les drapeaux de la barre.
 */
@RestController
@RequestMapping("/api/payroll/simulations/cohort/saved")
public class CohortSavedSimulationController {

    private final CohortSavedSimulationService service;

    public CohortSavedSimulationController(CohortSavedSimulationService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.RUN_SIMULATION + "','" + PermissionCatalog.VIEW_AGGREGATE
            + "','" + PermissionCatalog.VIEW_INDIVIDUAL + "','" + PermissionCatalog.SUPER_ADMIN + "')")
    public List<Item> list() {
        return service.list();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('" + PermissionCatalog.RUN_SIMULATION + "')")
    public ResponseEntity<Item> save(@RequestBody SaveRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.save(req));
    }

    @PostMapping("/{id:\\d+}/coverage-ack")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.RUN_SIMULATION + "')")
    public Item acknowledgeCoverage(@PathVariable Long id) {
        return service.acknowledgeCoverage(id);
    }

    /** `all=true` : la simulation entière (toutes ses versions) ; sinon cette version seule. */
    @DeleteMapping("/{id:\\d+}")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.RUN_SIMULATION + "')")
    public ResponseEntity<Void> delete(@PathVariable Long id,
                                       @RequestParam(defaultValue = "false") boolean all) {
        service.delete(id, all);
        return ResponseEntity.noContent().build();
    }
}

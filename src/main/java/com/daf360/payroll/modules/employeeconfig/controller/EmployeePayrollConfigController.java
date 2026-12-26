package com.daf360.payroll.modules.employeeconfig.controller;

import com.daf360.payroll.modules.employeeconfig.dto.CalculateGrossRequest;
import com.daf360.payroll.modules.employeeconfig.dto.CalculateGrossResponse;
import com.daf360.payroll.modules.employeeconfig.dto.CalculateNetRequest;
import com.daf360.payroll.modules.employeeconfig.dto.CalculateNetResponse;
import com.daf360.payroll.modules.employeeconfig.dto.EmployeePayrollConfigDto;
import com.daf360.payroll.modules.employeeconfig.dto.EmployeePayrollConfigHistoryDto;
import com.daf360.payroll.modules.employeeconfig.dto.HiringSalaryDto;
import com.daf360.payroll.modules.employeeconfig.dto.HiringSalaryRequest;
import com.daf360.payroll.modules.employeeconfig.dto.UpsertEmployeePayrollConfigRequest;
import com.daf360.payroll.modules.employeeconfig.dto.RemunerationSimulationDto;
import com.daf360.payroll.modules.employeeconfig.dto.RemunerationSimulationRequest;
import com.daf360.payroll.modules.employeeconfig.service.EmployeePayrollConfigService;
import com.daf360.payroll.modules.employeeconfig.service.RemunerationSimulationService;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PermissionCatalog;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/payroll/employee-configs")
public class EmployeePayrollConfigController {

    private final EmployeePayrollConfigService service;
    private final UserContextService userContext;
    private final RemunerationSimulationService remunerationSimulation;

    public EmployeePayrollConfigController(EmployeePayrollConfigService service, UserContextService userContext,
                                           RemunerationSimulationService remunerationSimulation) {
        this.service = service;
        this.userContext = userContext;
        this.remunerationSimulation = remunerationSimulation;
    }

    /** userId → contrat de la config paie enregistrée (liste /payroll/employee-config).
     *  Déclaré avant `/{profileUserId}` pour la lisibilité ; le segment littéral l'emporte. */
    @GetMapping("/contract-types")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_EMPLOYEE_CONFIG + "','" + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public java.util.Map<Long, String> contractTypes(@RequestParam List<Long> userIds) {
        return service.getSavedContractTypes(userIds);
    }

    // ── Self-service (shell « Mon profil », 2026-12-10) ───────────────────────────────────
    // The employee reads THEIR OWN pay: the id comes from the token, never from the URL.
    // What they see: current gross/net, currency, effective date, contract, benefits, and the
    // dated history of their salary — not who typed or approved it, nor the internal reason.

    public record MyRemunerationDto(String contractType, java.math.BigDecimal currentGrossSalary,
                                    java.math.BigDecimal currentNetSalary, String workingCurrency,
                                    java.time.LocalDate effectiveDate, List<String> selectedBenefitCodes,
                                    boolean configured) {}

    public record MySalaryChangeDto(Long id, java.time.LocalDate effectiveDate, java.time.OffsetDateTime changedAt,
                                    String contractType,
                                    java.math.BigDecimal currentGrossSalary, java.math.BigDecimal currentNetSalary,
                                    java.math.BigDecimal previousGrossSalary, java.math.BigDecimal previousNetSalary,
                                    String workingCurrency,
                                    List<EmployeePayrollConfigHistoryDto.BenefitSnapshot> benefits) {}

    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    public MyRemunerationDto me() {
        Long me = requireMe();
        EmployeePayrollConfigDto c = service.getOrDefault(me);
        return new MyRemunerationDto(c.contractType(), c.currentGrossSalary(), c.currentNetSalary(),
                c.workingCurrency(), c.effectiveDate(), c.selectedBenefitCodes(), c.updatedAt() != null);
    }

    @GetMapping("/me/history")
    @PreAuthorize("isAuthenticated()")
    public List<MySalaryChangeDto> myHistory() {
        return service.getHistory(requireMe()).stream()
                .map(h -> new MySalaryChangeDto(h.id(), h.effectiveDate(), h.changedAt(), h.contractType(),
                        h.currentGrossSalary(), h.currentNetSalary(),
                        h.previousGrossSalary(), h.previousNetSalary(),
                        h.workingCurrency(), h.benefits()))
                .toList();
    }

    private Long requireMe() {
        Long me = userContext.currentUserId();
        if (me == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.UNAUTHORIZED, "Utilisateur non identifié");
        }
        return me;
    }

    @GetMapping("/{profileUserId}")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_EMPLOYEE_CONFIG + "','" + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public EmployeePayrollConfigDto get(@PathVariable Long profileUserId) {
        return service.getOrDefault(profileUserId);
    }

    @GetMapping("/{profileUserId}/history")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_EMPLOYEE_CONFIG + "','" + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public List<EmployeePayrollConfigHistoryDto> history(@PathVariable Long profileUserId) {
        return service.getHistory(profileUserId);
    }

    @PutMapping("/{profileUserId}")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public EmployeePayrollConfigDto upsert(@PathVariable Long profileUserId,
                                            @Valid @RequestBody UpsertEmployeePayrollConfigRequest req) {
        return service.upsert(profileUserId, req, userContext.currentUserId());
    }

    /** Salary agreed at hiring, for an employee who has none yet: {@code preview=true} (the
     *  default) only works out the gross, {@code preview=false} records it as the first salary. */
    @PostMapping("/{profileUserId}/hiring-salary")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public HiringSalaryDto hiringSalary(@PathVariable Long profileUserId,
                                        @RequestParam(defaultValue = "true") boolean preview,
                                        @Valid @RequestBody HiringSalaryRequest req) {
        return preview ? service.previewHiringSalary(profileUserId, req)
                : service.saveHiringSalary(profileUserId, req, userContext.currentUserId());
    }

    /** « Nouvelle rémunération » form: the simulation engine's breakdown (benefits, the
     *  month's bonuses) for the salary being typed — nothing saved. */
    @PostMapping("/{profileUserId}/simulate")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public RemunerationSimulationDto simulate(@PathVariable Long profileUserId,
                                              @Valid @RequestBody RemunerationSimulationRequest req) {
        return remunerationSimulation.simulate(profileUserId, req);
    }

    @PostMapping("/{profileUserId}/calculate-net")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public CalculateNetResponse calculateNet(@PathVariable Long profileUserId,
                                              @Valid @RequestBody CalculateNetRequest req) {
        return service.calculateNet(profileUserId, req);
    }

    /** Calcul inverse : net saisi → brut (champ « Salaire net » de la configuration de paie). */
    @PostMapping("/{profileUserId}/calculate-gross")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.MANAGE_EMPLOYEE_CONFIG + "')")
    public CalculateGrossResponse calculateGross(@PathVariable Long profileUserId,
                                                  @Valid @RequestBody CalculateGrossRequest req) {
        return service.calculateGross(profileUserId, req.netSalary(), req.inputCurrency(), req.form());
    }
}

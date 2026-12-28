package com.daf360.payroll.modules.parameterset.controller;

import com.daf360.payroll.modules.parameterset.dto.PayrollFormulaDtos.*;
import com.daf360.payroll.modules.parameterset.service.ParameterSetService;
import com.daf360.payroll.modules.parameterset.service.PayrollFormulaService;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeContext;
import com.daf360.payroll.security.PermissionCatalog;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/payroll/parameter-sets/{id}/formulas")
public class PayrollFormulaController {

    private final PayrollFormulaService service;
    private final ParameterSetService parameterSets;
    private final UserContextService userContext;

    public PayrollFormulaController(PayrollFormulaService service, ParameterSetService parameterSets,
                                    UserContextService userContext) {
        this.service = service; this.parameterSets = parameterSets; this.userContext = userContext;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET + "')")
    public FormulasResponse get(@PathVariable Long id) {
        assertInScope(id);
        return service.get(id);
    }

    @PutMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.APPROVE_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET_FAST_TRACK + "')")
    public FormulasResponse save(@PathVariable Long id, @RequestBody List<FormulaInput> formulas) {
        assertInScope(id);
        return service.save(id, userContext.currentUserId(), formulas);
    }

    @PostMapping("/preview")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.APPROVE_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET_FAST_TRACK + "')")
    public List<PreviewResult> preview(@PathVariable Long id, @RequestBody PreviewRequest req) {
        assertInScope(id);
        return service.preview(id, req);
    }

    /** Même règle que ParameterSetController.getById : hors super-admin, le pays du jeu doit être dans le périmètre. */
    private void assertInScope(Long id) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean superAdmin = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "PAYROLL_SUPER_ADMIN".equals(a.getAuthority()));
        if (superAdmin) return;
        Long paysId = parameterSets.paysOf(id);
        PaysScopeContext.PaysScope scope = userContext.getCurrentUserPaysScope();
        if (paysId == null || scope == null || !scope.allows(paysId))
            throw new AccessDeniedException("Jeu de paramètres hors de votre périmètre pays");
    }
}

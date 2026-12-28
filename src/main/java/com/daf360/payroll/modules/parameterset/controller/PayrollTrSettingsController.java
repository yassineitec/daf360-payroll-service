package com.daf360.payroll.modules.parameterset.controller;

import com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.*;
import com.daf360.payroll.modules.parameterset.service.ParameterSetService;
import com.daf360.payroll.modules.parameterset.service.PayrollTrSettingsService;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeContext;
import com.daf360.payroll.security.PermissionCatalog;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payroll/parameter-sets/{id}/tr-settings")
public class PayrollTrSettingsController {
    private final PayrollTrSettingsService service;
    private final ParameterSetService parameterSets;
    private final UserContextService userContext;

    public PayrollTrSettingsController(PayrollTrSettingsService service, ParameterSetService parameterSets,
                                       UserContextService userContext) {
        this.service = service; this.parameterSets = parameterSets; this.userContext = userContext;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET + "')")
    public TrSettingsResponse get(@PathVariable Long id) { assertInScope(id); return service.get(id); }

    @PutMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.APPROVE_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET_FAST_TRACK + "')")
    public TrSettingsResponse save(@PathVariable Long id, @RequestBody TrSettingsValues values) {
        assertInScope(id);
        return service.save(id, userContext.currentUserId(), values);
    }

    /** Même règle que PayrollFormulaController. */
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

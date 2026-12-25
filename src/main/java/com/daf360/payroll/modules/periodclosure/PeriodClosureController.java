package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeGuard;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * Paie › Clôture de paie (V46): per country, the 12 months of a year with their closing
 * state; close, reopen (reason required) and the month's own closing date.
 * The country is a path variable, so the scope is checked here (PaysScopeGuard); the
 * ?paysId= of the list is also covered by PaysIsolationInterceptor.
 */
@RestController
@RequestMapping("/api/payroll/period-closures")
public class PeriodClosureController {

    static final String READ = "hasAnyAuthority('PAYROLL_VIEW_RESULTS','PAYROLL_RUN_ENGINE',"
            + "'PAYROLL_CLOSE_PERIOD','PAYROLL_REOPEN_PERIOD','PAYROLL_SUPER_ADMIN')";
    static final String CLOSE = "hasAnyAuthority('PAYROLL_CLOSE_PERIOD','PAYROLL_SUPER_ADMIN')";
    static final String REOPEN = "hasAnyAuthority('PAYROLL_REOPEN_PERIOD','PAYROLL_SUPER_ADMIN')";

    private final PeriodClosureService service;
    private final UserContextService userContext;
    private final PaysScopeGuard scope;
    private final PeriodChecklistService checklist;

    public PeriodClosureController(PeriodClosureService service, UserContextService userContext, PaysScopeGuard scope,
                                   PeriodChecklistService checklist) {
        this.service = service;
        this.userContext = userContext;
        this.scope = scope;
        this.checklist = checklist;
    }

    @GetMapping
    @PreAuthorize(READ)
    public List<PeriodClosureService.MonthView> year(@RequestParam Long paysId, @RequestParam int year) {
        scope.requireInScope(paysId);
        return service.year(paysId, year);
    }

    @GetMapping("/{paysId}/{year}/{month}/events")
    @PreAuthorize(READ)
    public List<PeriodClosureService.EventView> events(@PathVariable Long paysId, @PathVariable int year,
                                                       @PathVariable int month) {
        scope.requireInScope(paysId);
        return service.events(paysId, year, month);
    }

    @GetMapping("/{paysId}/{year}/{month}/checklist")
    @PreAuthorize(READ)
    public PeriodChecklistService.Checklist checklist(@PathVariable Long paysId, @PathVariable int year,
                                                      @PathVariable int month) {
        scope.requireInScope(paysId);
        return checklist.checklist(paysId, year, month);
    }

    @PostMapping("/{paysId}/{year}/{month}/close")
    @PreAuthorize(CLOSE)
    public PeriodClosureService.MonthView close(@PathVariable Long paysId, @PathVariable int year,
                                                @PathVariable int month, @RequestBody(required = false) CloseRequest body) {
        scope.requireInScope(paysId);
        boolean confirm = body != null && Boolean.TRUE.equals(body.confirmNoResults());
        return service.close(paysId, year, month, confirm, userContext.currentUserId());
    }

    @PostMapping("/{paysId}/{year}/{month}/reopen")
    @PreAuthorize(REOPEN)
    public PeriodClosureService.MonthView reopen(@PathVariable Long paysId, @PathVariable int year,
                                                 @PathVariable int month, @RequestBody ReopenRequest body) {
        scope.requireInScope(paysId);
        return service.reopen(paysId, year, month, body != null ? body.reason() : null, userContext.currentUserId());
    }

    @PutMapping("/{paysId}/{year}/{month}/closing-date")
    @PreAuthorize(CLOSE)
    public PeriodClosureService.MonthView setClosingDate(@PathVariable Long paysId, @PathVariable int year,
                                                         @PathVariable int month, @RequestBody DateRequest body) {
        scope.requireInScope(paysId);
        return service.setClosingDate(paysId, year, month, body != null ? body.date() : null, userContext.currentUserId());
    }

    public record CloseRequest(Boolean confirmNoResults) {}
    public record ReopenRequest(String reason) {}
    public record DateRequest(LocalDate date) {}
}

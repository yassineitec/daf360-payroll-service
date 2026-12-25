package com.daf360.payroll.modules.payroll.orchestrator;

import com.daf360.payroll.modules.payroll.dto.RunPayrollRequest;
import com.daf360.payroll.modules.periodclosure.PeriodClosureService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class PayrollOrchestratorPeriodLockTest {

    @Test
    void runOnAClosedMonthIsRefusedBeforeAnyComputation() throws Exception {
        PayrollOrchestrator orchestrator = mockConstructed();
        PeriodClosureService lock = mock(PeriodClosureService.class);
        doThrow(new IllegalStateException("Le mois 10/2026 est clôturé — rouvrez-le pour recalculer."))
                .when(lock).requireOpenForRun(179L, 2026, 10);
        orchestrator.setPeriodLock(lock);

        RunPayrollRequest req = new RunPayrollRequest();
        req.setEmployeeId(1L);
        req.setPaysId(179L);
        req.setPeriodYear(2026);
        req.setPeriodMonth(10);

        assertThatThrownBy(() -> orchestrator.run(req))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("clôturé");
    }

    @Test
    void dryRunNeverConsultsTheLock() throws Exception {
        PayrollOrchestrator orchestrator = mockConstructed();
        PeriodClosureService lock = mock(PeriodClosureService.class);
        orchestrator.setPeriodLock(lock);

        RunPayrollRequest req = new RunPayrollRequest();
        req.setEmployeeId(1L);
        req.setPaysId(179L);
        req.setPeriodYear(2026);
        req.setPeriodMonth(10);

        try {
            orchestrator.dryRun(req);
        } catch (Exception e) {
            // bare mocks may fail later in compute(); the only thing that matters is the lock
        }
        verify(lock, never()).requireOpenForRun(anyLong(), anyInt(), anyInt());
    }

    /** Every collaborator is a bare mock: the lock must fire before any of them is used.
     *  Built through the shortest public constructor so this test does not depend on its
     *  exact parameter list. */
    private static PayrollOrchestrator mockConstructed() {
        java.lang.reflect.Constructor<?> shortest = java.util.Arrays.stream(PayrollOrchestrator.class.getConstructors())
                .min(java.util.Comparator.comparingInt(java.lang.reflect.Constructor::getParameterCount))
                .orElseThrow();
        Object[] args = java.util.Arrays.stream(shortest.getParameterTypes())
                .map(type -> (Object) mock(type))
                .toArray();
        try {
            return (PayrollOrchestrator) shortest.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}

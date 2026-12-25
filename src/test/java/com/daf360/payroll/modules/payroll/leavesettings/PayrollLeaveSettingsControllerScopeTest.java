package com.daf360.payroll.modules.payroll.leavesettings;

import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeGuard;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PayrollLeaveSettingsControllerScopeTest {

    @Test
    void saveClosingRefusesACountryOutsideTheCallerScope() {
        PayrollLeaveSettingsService service = mock(PayrollLeaveSettingsService.class);
        PaysScopeGuard guard = mock(PaysScopeGuard.class);
        doThrow(new AccessDeniedException("hors périmètre")).when(guard).requireInScope(63L);
        PayrollLeaveSettingsController controller =
                new PayrollLeaveSettingsController(service, mock(UserContextService.class), guard);

        assertThatThrownBy(() -> controller.saveClosing(63L, new PayrollLeaveSettingsController.ClosingRequest(25, 5, null, null)))
                .isInstanceOf(AccessDeniedException.class);
        verify(service, never()).saveClosing(any(), any(), any(), any(), any(), any());
    }

    @Test
    void viewIsReadableByWhoeverCanEditTheClosingRule() throws Exception {
        Method m = Arrays.stream(PayrollLeaveSettingsController.class.getDeclaredMethods())
                .filter(x -> x.getName().equals("view")).findFirst().orElseThrow();
        assertThat(m.getAnnotation(PreAuthorize.class).value()).contains("PAYROLL_CLOSE_PERIOD");
    }

    @Test
    void viewSavePeriodAndSaveRuleRefuseACountryOutsideTheCallerScope() {
        PayrollLeaveSettingsService service = mock(PayrollLeaveSettingsService.class);
        PaysScopeGuard guard = mock(PaysScopeGuard.class);
        doThrow(new AccessDeniedException("hors périmètre")).when(guard).requireInScope(63L);
        PayrollLeaveSettingsController controller =
                new PayrollLeaveSettingsController(service, mock(UserContextService.class), guard);

        assertThatThrownBy(() -> controller.view(63L)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.savePeriod(63L, new PayrollLeaveSettingsController.PeriodRequest(21, 20)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.saveRule(63L, "CP", new PayrollLeaveSettingsController.RuleRequest(true)))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }
}

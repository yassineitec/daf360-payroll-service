package com.daf360.payroll.modules.payroll.leavesettings;

import com.daf360.payroll.modules.payroll.variable.HrPayrollInputsClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LeaveSettingsClosingTest {

    private final PayrollPeriodSettingRepository periodRepo = mock(PayrollPeriodSettingRepository.class);
    private final PayrollLeaveDeductionRuleRepository ruleRepo = mock(PayrollLeaveDeductionRuleRepository.class);
    private final HrPayrollInputsClient hr = mock(HrPayrollInputsClient.class);
    private final PayrollLeaveSettingsService service = new PayrollLeaveSettingsService(periodRepo, ruleRepo, hr);
    /** What the « database » holds for country 179 — read back by findById after save. */
    private final java.util.concurrent.atomic.AtomicReference<PayrollPeriodSetting> stored =
            new java.util.concurrent.atomic.AtomicReference<>();

    {
        when(hr.absenceTypes()).thenReturn(Optional.of(List.of()));
        when(ruleRepo.findByPaysId(any())).thenReturn(List.of());
        when(periodRepo.findById(179L)).thenAnswer(inv -> Optional.ofNullable(stored.get()));
        when(periodRepo.save(any())).thenAnswer(inv -> {
            PayrollPeriodSetting s = inv.getArgument(0);
            stored.set(s);
            return s;
        });
    }

    @Test void savesDayAndDelayAndShowsThem() {
        var view = service.saveClosing(179L, 25, 5, 10L);
        assertThat(view.closingDay()).isEqualTo(25);
        assertThat(view.autoCloseDelayDays()).isEqualTo(5);
        assertThat(view.periodStartDay()).as("a new row keeps the calendar month").isEqualTo(1);
    }

    @Test void blanksAreAllowed() {
        var view = service.saveClosing(179L, null, null, 10L);
        assertThat(view.closingDay()).isNull();
        assertThat(view.autoCloseDelayDays()).isNull();
    }

    @Test void outOfRangeValuesAreRefused() {
        assertThatThrownBy(() -> service.saveClosing(179L, 0, null, 10L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveClosing(179L, 32, null, 10L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveClosing(179L, 25, -1, 10L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveClosing(179L, 25, 61, 10L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void aDelayWithoutADayIsRefused() {
        assertThatThrownBy(() -> service.saveClosing(179L, null, 5, 10L))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("jour de clôture");
    }
}

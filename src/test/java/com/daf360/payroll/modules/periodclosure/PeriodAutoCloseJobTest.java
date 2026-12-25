package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PeriodAutoCloseJobTest {

    private final PayrollPeriodSettingRepository settings = mock(PayrollPeriodSettingRepository.class);
    private final PeriodClosureService service = mock(PeriodClosureService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:30:00Z"), ZoneId.of("Africa/Tunis"));
    private final PeriodAutoCloseJob job = new PeriodAutoCloseJob(settings, service, clock);

    private static PayrollPeriodSetting pays(long id, Integer delay) {
        PayrollPeriodSetting s = new PayrollPeriodSetting();
        s.setPaysId(id);
        s.setClosingDay(25);
        s.setAutoCloseDelayDays(delay);
        return s;
    }

    @Test void onlyCountriesWithADelayAreProcessed() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5), pays(63, null)));
        when(service.autoClosePays(eq(179L), any())).thenReturn(1);
        assertThat(job.runOnce()).isEqualTo(1);
        verify(service).autoClosePays(179L, LocalDate.of(2026, 12, 1));
        verify(service, never()).autoClosePays(eq(63L), any());
    }

    @Test void oneFailingCountryDoesNotStopTheOthers() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5), pays(63, 3)));
        when(service.autoClosePays(eq(179L), any())).thenThrow(new RuntimeException("boom"));
        when(service.autoClosePays(eq(63L), any())).thenReturn(2);
        assertThat(job.runOnce()).isEqualTo(2);
    }
}

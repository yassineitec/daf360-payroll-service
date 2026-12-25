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
    private final PeriodNotificationClient client = mock(PeriodNotificationClient.class);
    private final PayrollPeriodNotificationRepository ledger = mock(PayrollPeriodNotificationRepository.class);
    private final PeriodAutoCloseJob job = new PeriodAutoCloseJob(settings, service, client, ledger, clock);

    private static PeriodClosureService.AutoClosed closedNov(long paysId, long closureId) {
        return new PeriodClosureService.AutoClosed(paysId, YearMonth.of(2026, 11), closureId,
                OffsetDateTime.parse("2026-12-01T00:30:00+01:00"));
    }

    private static PayrollPeriodSetting pays(long id, Integer delay) {
        PayrollPeriodSetting s = new PayrollPeriodSetting();
        s.setPaysId(id);
        s.setClosingDay(25);
        s.setAutoCloseDelayDays(delay);
        return s;
    }

    @Test void onlyCountriesWithADelayAreProcessed() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5), pays(63, null)));
        when(service.autoClosePays(eq(179L), any())).thenReturn(List.of(closedNov(179, 7)));
        assertThat(job.runOnce()).isEqualTo(1);
        verify(service).autoClosePays(179L, LocalDate.of(2026, 12, 1));
        verify(service, never()).autoClosePays(eq(63L), any());
    }

    @Test void oneFailingCountryDoesNotStopTheOthers() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5), pays(63, 3)));
        when(service.autoClosePays(eq(179L), any())).thenThrow(new RuntimeException("boom"));
        when(service.autoClosePays(eq(63L), any())).thenReturn(List.of(closedNov(63, 8), closedNov(63, 9)));
        assertThat(job.runOnce()).isEqualTo(2);
    }

    @Test void closedMonthIsNotifiedAndRecorded() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5)));
        when(service.autoClosePays(eq(179L), any())).thenReturn(List.of(closedNov(179, 7)));
        when(client.notify(any(), any(), any(), any())).thenReturn(true);
        job.runOnce();
        verify(client).notify(eq("PAYROLL_PERIOD_AUTO_CLOSED"), eq(179L), eq(7L), argThat(v ->
                v.get("month").equals("11/2026") && v.get("closedAt").equals("01/12/2026 00:30")));
        verify(ledger).save(argThat(n -> n.getKind().equals("AUTO_CLOSED") && n.getPeriodMonth() == 11
                && n.getSentOn().equals(LocalDate.of(2026, 12, 1))));
    }

    @Test void failedNoticeWritesNoRowAndStillCountsTheClose() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5)));
        when(service.autoClosePays(eq(179L), any())).thenReturn(List.of(closedNov(179, 7)));
        when(client.notify(any(), any(), any(), any())).thenReturn(false);
        assertThat(job.runOnce()).isEqualTo(1);
        verify(ledger, never()).save(any());
    }

    @Test void noticeExceptionDoesNotStopOtherClosedMonths() {
        when(settings.findAll()).thenReturn(List.of(pays(63, 3)));
        when(service.autoClosePays(eq(63L), any())).thenReturn(List.of(closedNov(63, 8), closedNov(63, 9)));
        when(client.notify(any(), any(), eq(8L), any())).thenThrow(new RuntimeException("boom"));
        when(client.notify(any(), any(), eq(9L), any())).thenReturn(true);
        assertThat(job.runOnce()).isEqualTo(2);
        verify(ledger, times(1)).save(any());
    }

    @Test void nothingClosedSendsNothing() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5)));
        when(service.autoClosePays(eq(179L), any())).thenReturn(List.of());
        job.runOnce();
        verifyNoInteractions(client, ledger);
    }
}

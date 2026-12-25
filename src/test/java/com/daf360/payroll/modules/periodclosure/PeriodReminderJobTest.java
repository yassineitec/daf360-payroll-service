package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PeriodReminderJobTest {

    private final PayrollPeriodSettingRepository settings = mock(PayrollPeriodSettingRepository.class);
    private final PeriodClosureService service = mock(PeriodClosureService.class);
    private final PayrollPeriodNotificationRepository ledger = mock(PayrollPeriodNotificationRepository.class);
    private final PeriodNotificationClient client = mock(PeriodNotificationClient.class);

    private PeriodReminderJob job(String today) {
        Clock clock = Clock.fixed(LocalDate.parse(today).atTime(7, 0).atZone(ZoneId.of("Africa/Tunis")).toInstant(),
                ZoneId.of("Africa/Tunis"));
        return new PeriodReminderJob(settings, service, ledger, client, clock, "5,2,0");
    }

    private static PayrollPeriodSetting pays(long id, Integer closingDay) {
        PayrollPeriodSetting s = new PayrollPeriodSetting();
        s.setPaysId(id);
        s.setClosingDay(closingDay);
        return s;
    }

    private static List<PeriodClosureService.MonthView> year(int year, String status, int closingDay) {
        List<PeriodClosureService.MonthView> out = new ArrayList<>();
        for (int m = 1; m <= 12; m++) {
            out.add(new PeriodClosureService.MonthView(m, LocalDate.of(year, m, closingDay), "RULE", null, status,
                    "DUE_SOON", null, null, null, false, false, 4, null, "OPEN"));
        }
        return out;
    }

    private void world(long paysId, String status) {
        when(settings.findAll()).thenReturn(List.of(pays(paysId, 25)));
        when(service.year(eq(paysId), anyInt())).thenAnswer(i -> year(i.getArgument(1), status, 25));
        when(service.ensureClosureId(eq(paysId), anyInt(), anyInt())).thenReturn(77L);
        when(client.notify(any(), any(), any(), any())).thenReturn(true);
    }

    @ParameterizedTest
    @CsvSource({"2026-12-20,5,dans 5 jours", "2026-12-23,2,dans 2 jours", "2026-12-25,0,aujourd'hui"})
    void sendsOnReminderDays(String today, String daysLeft, String label) {
        world(179, "OPEN");
        assertThat(job(today).runOnce()).isEqualTo(1);
        verify(service).ensureClosureId(179L, 2026, 12);
        verify(client).notify(eq("PAYROLL_CLOSING_REMINDER"), eq(179L), eq(77L), argThat(v ->
                v.get("month").equals("12/2026") && v.get("targetDate").equals("25/12/2026")
                        && v.get("daysLeft").equals(daysLeft) && v.get("daysLabel").equals(label)
                        && v.get("state").equals("DUE_SOON") && v.get("resultCount").equals("4")));
        verify(ledger).save(argThat(n -> n.getPaysId() == 179L && n.getPeriodMonth() == 12
                && n.getKind().equals("REMINDER") && n.getSentOn().equals(LocalDate.parse(today))));
    }

    @Test void otherDaysDoNotSend() {
        world(179, "OPEN");
        assertThat(job("2026-12-22").runOnce()).isZero();
        verify(client, never()).notify(any(), any(), any(), any());
    }

    @Test void oneDayLeftIsSingular() {
        assertThat(PeriodReminderJob.daysLabel(1)).isEqualTo("dans 1 jour");
    }

    @Test void closedMonthsAreSkipped() {
        world(179, "CLOSED");
        assertThat(job("2026-12-20").runOnce()).isZero();
        verify(client, never()).notify(any(), any(), any(), any());
    }

    @Test void alreadyNotifiedTodayIsIdempotent() {
        world(179, "OPEN");
        when(ledger.existsByPaysIdAndPeriodYearAndPeriodMonthAndKindAndSentOn(179L, 2026, 12, "REMINDER",
                LocalDate.of(2026, 12, 20))).thenReturn(true);
        assertThat(job("2026-12-20").runOnce()).isZero();
        verify(client, never()).notify(any(), any(), any(), any());
        verify(service, never()).ensureClosureId(any(), anyInt(), anyInt());
    }

    @Test void failedSendWritesNoLedgerRow() {
        world(179, "OPEN");
        when(client.notify(any(), any(), any(), any())).thenReturn(false);
        assertThat(job("2026-12-20").runOnce()).isZero();
        verify(ledger, never()).save(any());
    }

    @Test void countriesWithoutClosingDayAreSkipped() {
        when(settings.findAll()).thenReturn(List.of(pays(63, null)));
        assertThat(job("2026-12-20").runOnce()).isZero();
        verifyNoInteractions(service, client);
    }

    @Test void oneFailingCountryDoesNotStopTheOthers() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 25), pays(63, 25)));
        when(service.year(eq(179L), anyInt())).thenThrow(new RuntimeException("boom"));
        when(service.year(eq(63L), anyInt())).thenAnswer(i -> year(i.getArgument(1), "OPEN", 25));
        when(service.ensureClosureId(eq(63L), anyInt(), anyInt())).thenReturn(5L);
        when(client.notify(any(), eq(63L), any(), any())).thenReturn(true);
        assertThat(job("2026-12-20").runOnce()).isEqualTo(1);
    }

    @Test void ledgerRaceIsAbsorbed() {
        world(179, "OPEN");
        when(ledger.save(any())).thenThrow(new DataIntegrityViolationException("dup"));
        assertThat(job("2026-12-20").runOnce()).isEqualTo(1);
    }

    @Test void parsesDaysIgnoringJunk() {
        assertThat(PeriodReminderJob.parseDays(" 5, 2 ,x,0,-1")).containsExactly(0, 2, 5);
    }
}

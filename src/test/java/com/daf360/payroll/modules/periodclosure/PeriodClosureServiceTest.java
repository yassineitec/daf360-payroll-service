package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import com.daf360.payroll.modules.payroll.repository.PayrollResultRepository;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PeriodClosureServiceTest {

    private static final long PAYS = 179L;
    private final PayrollPeriodClosureRepository closures = mock(PayrollPeriodClosureRepository.class);
    private final PayrollPeriodClosureEventRepository events = mock(PayrollPeriodClosureEventRepository.class);
    private final PayrollPeriodSettingRepository settings = mock(PayrollPeriodSettingRepository.class);
    private final PayrollResultRepository results = mock(PayrollResultRepository.class);
    private final UsersRefRepository users = mock(UsersRefRepository.class);
    /** « Aujourd'hui » = 1er décembre 2026, à Tunis. */
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T09:00:00Z"), ZoneId.of("Africa/Tunis"));
    private final ClosureRowCreator creator = mock(ClosureRowCreator.class);
    private PeriodClosureService service;

    @BeforeEach
    void setUp() {
        service = new PeriodClosureService(closures, events, settings, results, users, clock, creator);
        when(closures.save(any())).thenAnswer(inv -> {
            PayrollPeriodClosure c = inv.getArgument(0);
            if (c.getId() == null) c.setId(42L);
            return c;
        });
        when(closures.saveAndFlush(any())).thenAnswer(inv -> {
            PayrollPeriodClosure c = inv.getArgument(0);
            if (c.getId() == null) c.setId(42L);
            return c;
        });
        when(events.save(any())).thenAnswer(inv -> inv.getArgument(0));
        rule(25, 5);
    }

    private void rule(Integer day, Integer delay) {
        PayrollPeriodSetting s = new PayrollPeriodSetting();
        s.setPaysId(PAYS);
        s.setClosingDay(day);
        s.setAutoCloseDelayDays(delay);
        when(settings.findById(PAYS)).thenReturn(Optional.of(s));
    }

    private void resultsFor(int year, int month, long count) {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{month, count});
        when(results.countEmployeesByMonth(PAYS, year)).thenReturn(rows);
    }

    private PayrollPeriodClosure stored(int month, String status, boolean suspended) {
        PayrollPeriodClosure c = new PayrollPeriodClosure();
        c.setId(7L); c.setPaysId(PAYS); c.setPeriodYear(2026); c.setPeriodMonth(month);
        c.setStatus(status); c.setAutoCloseSuspended(suspended);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, month)).thenReturn(Optional.of(c));
        return c;
    }

    /** No row yet; the creator makes one, which the re-read then finds. */
    private PayrollPeriodClosure createdOnDemand(int month) {
        PayrollPeriodClosure c = new PayrollPeriodClosure();
        c.setId(42L); c.setPaysId(PAYS); c.setPeriodYear(2026); c.setPeriodMonth(month); c.setStatus("OPEN");
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, month))
            .thenReturn(Optional.empty(), Optional.of(c));
        return c;
    }

    private String lastEventType() {
        ArgumentCaptor<PayrollPeriodClosureEvent> cap = ArgumentCaptor.forClass(PayrollPeriodClosureEvent.class);
        verify(events, atLeastOnce()).save(cap.capture());
        return cap.getValue().getEventType();
    }

    // ── year view ──
    @Test void yearListsTwelveMonthsWithRuleDates() {
        resultsFor(2026, 10, 12);
        var months = service.year(PAYS, 2026);
        assertThat(months).hasSize(12);
        var oct = months.get(9);
        assertThat(oct.targetDate()).isEqualTo(LocalDate.of(2026, 10, 25));
        assertThat(oct.targetDateSource()).isEqualTo("RULE");
        assertThat(oct.autoCloseDate()).isEqualTo(LocalDate.of(2026, 10, 30));
        assertThat(oct.state()).isEqualTo("OVERDUE");
        assertThat(oct.resultCount()).isEqualTo(12);
        assertThat(months.get(8).state()).as("Sept sans résultat").isEqualTo("OVERDUE_NOT_CALCULATED");
    }

    // ── close ──
    @Test void closeCreatesTheRowAndAnEvent() {
        resultsFor(2026, 11, 3);
        createdOnDemand(11);
        var view = service.close(PAYS, 2026, 11, false, 10L);
        assertThat(view.status()).isEqualTo("CLOSED");
        assertThat(view.closedAuto()).isFalse();
        assertThat(lastEventType()).isEqualTo("CLOSED");
    }
    @Test void closeWithoutResultsNeedsConfirmation() {
        when(results.countEmployeesByMonth(PAYS, 2026)).thenReturn(List.of());
        assertThatThrownBy(() -> service.close(PAYS, 2026, 11, false, 10L))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("aucun résultat");
        verify(creator, never()).createOpen(any(), anyInt(), anyInt());
        createdOnDemand(11);
        assertThat(service.close(PAYS, 2026, 11, true, 10L).status()).isEqualTo("CLOSED");
    }
    @Test void closeRefusesAFutureMonth() {
        assertThatThrownBy(() -> service.close(PAYS, 2027, 1, true, 10L))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("futur");
    }
    @Test void closeRefusesAnAlreadyClosedMonth() {
        stored(11, "CLOSED", false);
        assertThatThrownBy(() -> service.close(PAYS, 2026, 11, true, 10L))
            .isInstanceOf(IllegalStateException.class);
    }
    @Test void manualCloseLiftsTheSuspension() {
        resultsFor(2026, 11, 3);
        PayrollPeriodClosure c = stored(11, "OPEN", true);
        service.close(PAYS, 2026, 11, false, 10L);
        assertThat(c.isAutoCloseSuspended()).isFalse();
    }

    // ── reopen ──
    @Test void reopenNeedsAReasonOfTenCharacters() {
        stored(10, "CLOSED", false);
        assertThatThrownBy(() -> service.reopen(PAYS, 2026, 10, "  court  ", 11L))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("motif");
    }
    @Test void reopenOpensSuspendsAndLogsTheReason() {
        PayrollPeriodClosure c = stored(10, "CLOSED", false);
        c.setClosedBy(10L); c.setClosedAt(OffsetDateTime.now());
        service.reopen(PAYS, 2026, 10, "Prime oubliée pour deux salariés", 11L);
        assertThat(c.getStatus()).isEqualTo("OPEN");
        assertThat(c.getClosedBy()).isNull();
        assertThat(c.isAutoCloseSuspended()).isTrue();
        ArgumentCaptor<PayrollPeriodClosureEvent> cap = ArgumentCaptor.forClass(PayrollPeriodClosureEvent.class);
        verify(events).save(cap.capture());
        assertThat(cap.getValue().getEventType()).isEqualTo("REOPENED");
        assertThat(cap.getValue().getReason()).isEqualTo("Prime oubliée pour deux salariés");
    }
    @Test void reopenRefusesAnOpenMonth() {
        stored(10, "OPEN", false);
        assertThatThrownBy(() -> service.reopen(PAYS, 2026, 10, "Une raison assez longue", 11L))
            .isInstanceOf(IllegalStateException.class);
    }

    // ── closing date ──
    @Test void dateChangeOnOpenMonthIsLogged() {
        PayrollPeriodClosure c = stored(12, "OPEN", false);
        service.setClosingDate(PAYS, 2026, 12, LocalDate.of(2026, 12, 18), 10L);
        assertThat(c.getClosingDateOverride()).isEqualTo(LocalDate.of(2026, 12, 18));
        ArgumentCaptor<PayrollPeriodClosureEvent> cap = ArgumentCaptor.forClass(PayrollPeriodClosureEvent.class);
        verify(events).save(cap.capture());
        assertThat(cap.getValue().getOldDate()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(cap.getValue().getNewDate()).isEqualTo(LocalDate.of(2026, 12, 18));
    }
    @Test void dateChangeRefusedOnClosedMonth() {
        stored(10, "CLOSED", false);
        assertThatThrownBy(() -> service.setClosingDate(PAYS, 2026, 10, null, 10L))
            .isInstanceOf(IllegalArgumentException.class);
    }

    // ── run lock ──
    @Test void runIsRefusedOnAClosedMonth() {
        stored(10, "CLOSED", false);
        assertThatThrownBy(() -> service.requireOpenForRun(PAYS, 2026, 10))
            .isInstanceOf(IllegalStateException.class).hasMessage("Le mois 10/2026 est clôturé — rouvrez-le pour recalculer.");
    }
    @Test void runIsAllowedWithoutARow() {
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 9)).thenReturn(Optional.empty());
        assertThatCode(() -> service.requireOpenForRun(PAYS, 2026, 9)).doesNotThrowAnyException();
    }

    // ── auto close of one country ──
    @Test void autoClosesADueCalculatedMonthOnce() {
        resultsFor(2026, 11, 4);
        stored(11, "OPEN", false);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(eq(PAYS), anyInt(), intThat(m -> m != 11)))
            .thenReturn(Optional.empty());
        when(closures.autoCloseIfOpen(eq(7L), any())).thenReturn(1);
        var closed = service.autoClosePays(PAYS, LocalDate.of(2026, 12, 1));
        assertThat(closed).hasSize(1);
        assertThat(closed.get(0).month()).isEqualTo(YearMonth.of(2026, 11));
        assertThat(closed.get(0).closureId()).isEqualTo(7L);
        assertThat(closed.get(0).closedAt()).isNotNull();
        assertThat(lastEventType()).isEqualTo("AUTO_CLOSED");
    }
    @Test void autoCloseWritesNoEventWhenSomeoneWasFaster() {
        resultsFor(2026, 11, 4);
        stored(11, "OPEN", false);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(eq(PAYS), anyInt(), intThat(m -> m != 11)))
            .thenReturn(Optional.empty());
        when(closures.autoCloseIfOpen(eq(7L), any())).thenReturn(0);
        assertThat(service.autoClosePays(PAYS, LocalDate.of(2026, 12, 1))).isEmpty();
        verify(events, never()).save(any());
    }
    @Test void autoCloseSkipsSuspendedMonths() {
        resultsFor(2026, 11, 4);
        stored(11, "OPEN", true);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(eq(PAYS), anyInt(), intThat(m -> m != 11)))
            .thenReturn(Optional.empty());
        assertThat(service.autoClosePays(PAYS, LocalDate.of(2026, 12, 1))).isEmpty();
        verify(closures, never()).autoCloseIfOpen(any(), any());
    }
    @Test void autoCloseSkipsUncalculatedMonths() {
        // November is due (target 25/11 + 5 days) and not suspended, but has no payroll result.
        when(results.countEmployeesByMonth(PAYS, 2026)).thenReturn(List.of());
        stored(11, "OPEN", false);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(eq(PAYS), anyInt(), intThat(m -> m != 11)))
            .thenReturn(Optional.empty());
        assertThat(service.autoClosePays(PAYS, LocalDate.of(2026, 12, 1))).isEmpty();
        verify(closures, never()).autoCloseIfOpen(any(), any());
    }
    @Test void autoCloseCarriesOnWithTheRowCreatedByTheWinnerOfARace() {
        resultsFor(2026, 11, 4);
        PayrollPeriodClosure winner = new PayrollPeriodClosure();
        winner.setId(99L); winner.setPaysId(PAYS); winner.setPeriodYear(2026); winner.setPeriodMonth(11);
        winner.setStatus("OPEN");
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(eq(PAYS), anyInt(), anyInt()))
            .thenReturn(Optional.empty())          // first read: no row yet
            .thenReturn(Optional.of(winner));      // re-read after the unique violation
        doThrow(new DataIntegrityViolationException("dup")).when(creator).createOpen(any(), anyInt(), anyInt());
        when(closures.autoCloseIfOpen(eq(99L), any())).thenReturn(1);
        assertThat(service.autoClosePays(PAYS, LocalDate.of(2026, 12, 1))).hasSize(1);
    }

    // ── ensureClosureId (reminders) ──
    @Test void ensureClosureIdReturnsTheExistingRow() {
        stored(11, "OPEN", false);
        assertThat(service.ensureClosureId(PAYS, 2026, 11)).isEqualTo(7L);
        verify(creator, never()).createOpen(any(), anyInt(), anyInt());
    }
    @Test void ensureClosureIdCreatesAnOpenRowWhenMissing() {
        createdOnDemand(11);
        assertThat(service.ensureClosureId(PAYS, 2026, 11)).isEqualTo(42L);
        verify(creator).createOpen(PAYS, 2026, 11);
    }
    @Test void ensureClosureIdAbsorbsACreationRace() {
        PayrollPeriodClosure winner = new PayrollPeriodClosure();
        winner.setId(99L);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 11))
            .thenReturn(Optional.empty()).thenReturn(Optional.of(winner));
        // The creator's own (REQUIRES_NEW) transaction fails; the caller re-reads the winner's row.
        doThrow(new DataIntegrityViolationException("dup")).when(creator).createOpen(any(), anyInt(), anyInt());
        assertThat(service.ensureClosureId(PAYS, 2026, 11)).isEqualTo(99L);
    }

    // ── review fixes ──
    @Test void closeAfterLosingTheCreationRaceToAClosedRowIs409() {
        resultsFor(2026, 11, 3);
        PayrollPeriodClosure winner = createdOnDemand(11);
        winner.setStatus("CLOSED");
        doThrow(new DataIntegrityViolationException("dup")).when(creator).createOpen(any(), anyInt(), anyInt());
        assertThatThrownBy(() -> service.close(PAYS, 2026, 11, false, 10L))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("déjà clôturé");
        verify(events, never()).save(any());
    }
    @Test void closeAfterLosingTheCreationRaceToAnOpenRowClosesIt() {
        resultsFor(2026, 11, 3);
        createdOnDemand(11);
        doThrow(new DataIntegrityViolationException("dup")).when(creator).createOpen(any(), anyInt(), anyInt());
        assertThat(service.close(PAYS, 2026, 11, false, 10L).status()).isEqualTo("CLOSED");
    }
    @Test void setClosingDateAfterLosingTheRaceToAClosedRowIsRefused() {
        PayrollPeriodClosure winner = createdOnDemand(12);
        winner.setStatus("CLOSED");
        doThrow(new DataIntegrityViolationException("dup")).when(creator).createOpen(any(), anyInt(), anyInt());
        assertThatThrownBy(() -> service.setClosingDate(PAYS, 2026, 12, LocalDate.of(2026, 12, 18), 10L))
            .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void clearingTheDateOfAMonthWithoutRowCreatesNothing() {
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 12)).thenReturn(Optional.empty());
        service.setClosingDate(PAYS, 2026, 12, null, 10L);
        verify(creator, never()).createOpen(any(), anyInt(), anyInt());
        verify(events, never()).save(any());
    }
    @Test void unchangedClosingDateWritesNothing() {
        PayrollPeriodClosure c = stored(12, "OPEN", false);
        c.setClosingDateOverride(LocalDate.of(2026, 12, 18));
        var view = service.setClosingDate(PAYS, 2026, 12, LocalDate.of(2026, 12, 18), 10L);
        assertThat(view.targetDate()).isEqualTo(LocalDate.of(2026, 12, 18));
        verify(closures, never()).save(any());
        verify(events, never()).save(any());
    }
    @Test void eventsAreStampedFromTheInjectedClock() {
        resultsFor(2026, 11, 3);
        createdOnDemand(11);
        service.close(PAYS, 2026, 11, false, 10L);
        ArgumentCaptor<PayrollPeriodClosureEvent> cap = ArgumentCaptor.forClass(PayrollPeriodClosureEvent.class);
        verify(events).save(cap.capture());
        assertThat(cap.getValue().getCreatedAt().toInstant()).isEqualTo(Instant.parse("2026-12-01T09:00:00Z"));
    }

    @Test void yearViewCarriesTheInputDeadlineAndLock() {
        PayrollPeriodSetting s = new PayrollPeriodSetting();
        s.setPaysId(PAYS);
        s.setInputDeadlineDay(10);
        when(settings.findById(PAYS)).thenReturn(Optional.of(s));
        PayrollPeriodClosure nov = stored(11, PayrollPeriodClosure.CLOSED, false);
        when(closures.findByPaysIdAndPeriodYear(PAYS, 2026)).thenReturn(List.of(nov));
        var months = service.year(PAYS, 2026);
        assertThat(months.get(9).inputLock()).isEqualTo("DEADLINE_PASSED"); // Oct, deadline 10/10 < 01/12
        assertThat(months.get(9).inputDeadline()).isEqualTo(LocalDate.of(2026, 10, 10));
        assertThat(months.get(10).inputLock()).isEqualTo("CLOSED");
        assertThat(months.get(11).inputLock()).isEqualTo("OPEN"); // Dec deadline 10/12 still ahead
    }
}

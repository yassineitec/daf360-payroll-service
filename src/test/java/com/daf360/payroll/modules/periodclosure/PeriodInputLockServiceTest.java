package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PeriodInputLockServiceTest {

    private static final Long PAYS = 179L;
    private final PayrollPeriodClosureRepository closures = mock(PayrollPeriodClosureRepository.class);
    private final PayrollPeriodSettingRepository settings = mock(PayrollPeriodSettingRepository.class);
    /** Today = 2026-12-15. */
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-15T09:00:00Z"), ZoneId.of("Africa/Tunis"));
    private final PeriodInputLockService service = new PeriodInputLockService(closures, settings, clock);

    private void setting(int startDay, Integer deadlineDay) {
        PayrollPeriodSetting s = new PayrollPeriodSetting();
        s.setPaysId(PAYS);
        s.setPeriodStartDay(startDay);
        s.setInputDeadlineDay(deadlineDay);
        when(settings.findById(PAYS)).thenReturn(Optional.of(s));
    }

    private void closed(int y, int m) {
        PayrollPeriodClosure c = new PayrollPeriodClosure();
        c.setPaysId(PAYS);
        c.setPeriodYear(y);
        c.setPeriodMonth(m);
        c.setStatus(PayrollPeriodClosure.CLOSED);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, y, m)).thenReturn(Optional.of(c));
    }

    @Test void noSettingMeansOpen() {
        when(settings.findById(any())).thenReturn(Optional.empty());
        assertThat(service.lockFor(PAYS, YearMonth.of(2026, 11)).lock()).isEqualTo("OPEN");
    }

    @Test void deadlinePassedAfterTheDay() {
        setting(1, 10);
        var l = service.lockFor(PAYS, YearMonth.of(2026, 12)); // deadline 10/12, today 15/12
        assertThat(l.lock()).isEqualTo("DEADLINE_PASSED");
        assertThat(l.deadline()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(l.closed()).isFalse();
    }

    @Test void deadlineDayItselfIsOpen() {
        setting(1, 15);
        assertThat(service.lockFor(PAYS, YearMonth.of(2026, 12)).lock()).isEqualTo("OPEN");
    }

    @Test void closedMonthIsClosed() {
        setting(1, null);
        closed(2026, 11);
        var l = service.lockFor(PAYS, YearMonth.of(2026, 11));
        assertThat(l.lock()).isEqualTo("CLOSED");
        assertThat(l.closed()).isTrue();
    }

    @Test void monthsTouchedFollowsThePayPeriod() {
        setting(21, null);
        // 15/11 -> Nov, 25/12 -> Jan 2027
        assertThat(service.monthsTouched(PAYS, LocalDate.of(2026, 11, 15), LocalDate.of(2026, 12, 25)))
                .containsExactly(YearMonth.of(2026, 11), YearMonth.of(2026, 12), YearMonth.of(2027, 1));
        assertThat(service.monthsTouched(PAYS, LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 25)))
                .containsExactly(YearMonth.of(2026, 12));
    }

    @Test void checkPrioritisesClosedOverDeadlinePassed() {
        setting(1, 10);
        closed(2026, 12);
        // Nov: deadline passed (no row, deadline 10/11 < today). Dec: closed.
        var c = service.check(PAYS, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5));
        assertThat(c.locked()).isTrue();
        assertThat(c.months()).hasSize(2);
        assertThat(c.lockedMonth().lock()).isEqualTo("CLOSED");
        assertThat(c.lockedMonth().month()).isEqualTo(12);
        assertThat(c.message()).isEqualTo("Saisie verrouillée : la paie de 12/2026 est clôturée — demandez sa réouverture.");
    }

    @Test void checkOfOpenRangeIsNotLocked() {
        setting(1, 20);
        var c = service.check(PAYS, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        assertThat(c.locked()).isFalse();
        assertThat(c.lockedMonth()).isNull();
        assertThat(c.message()).isNull();
    }

    @Test void deadlineMessage() {
        setting(1, 10);
        var c = service.check(PAYS, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2));
        assertThat(c.message()).isEqualTo(
                "Saisie verrouillée pour la paie de 12/2026 : date limite du 10/12/2026 dépassée.");
    }

    @Test void requireInputsOpenThrowsAndBypassOnlyForgivesTheDeadline() {
        setting(1, 10);
        assertThatThrownBy(() -> service.requireInputsOpen(PAYS, YearMonth.of(2026, 12), false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("date limite du 10/12/2026");
        service.requireInputsOpen(PAYS, YearMonth.of(2026, 12), true);
        closed(2026, 12);
        assertThatThrownBy(() -> service.requireInputsOpen(PAYS, YearMonth.of(2026, 12), true))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("clôturée");
    }

    @Test void requireNotClosedIgnoresTheDeadlineButRefusesAClosedMonth() {
        setting(1, 10);
        service.requireNotClosed(PAYS, YearMonth.of(2026, 12)); // deadline passed: fine
        closed(2026, 12);
        assertThatThrownBy(() -> service.requireNotClosed(PAYS, YearMonth.of(2026, 12)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("clôturée");
        service.requireNotClosed(null, YearMonth.of(2026, 12));
    }

    @Test void nullPaysIsNeverLocked() {
        service.requireInputsOpen(null, YearMonth.of(2026, 12), false);
        assertThat(service.check(null, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2)).locked()).isFalse();
    }
}

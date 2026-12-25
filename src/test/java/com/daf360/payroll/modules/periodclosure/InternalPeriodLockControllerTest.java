package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class InternalPeriodLockControllerTest {

    private final PeriodInputLockService lock = mock(PeriodInputLockService.class);
    private final PayrollPeriodClosureRepository closures = mock(PayrollPeriodClosureRepository.class);
    private final AppProperties props = new AppProperties();
    private final com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository settings =
            mock(com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository.class);
    private final InternalPeriodLockController controller =
            new InternalPeriodLockController(lock, closures, props, settings);

    private void key(String k) { props.setInternalApiKey(k); }

    @Test void missingOrWrongKeyIs403() {
        key("secret");
        LocalDate d = LocalDate.of(2026, 12, 1);
        assertThatThrownBy(() -> controller.periodLock(179L, d, d, null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.periodLock(179L, d, d, "nope")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.periodClosure(179L, 2026, 12, "nope")).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(lock, closures);
    }

    @Test void unconfiguredKeyFailsClosed() {
        key("");
        LocalDate d = LocalDate.of(2026, 12, 1);
        assertThatThrownBy(() -> controller.periodLock(179L, d, d, "")).isInstanceOf(AccessDeniedException.class);
    }

    @Test void invalidRangesAre400() {
        key("secret");
        LocalDate d = LocalDate.of(2026, 12, 1);
        assertThatThrownBy(() -> controller.periodLock(179L, d, d.minusDays(1), "secret"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.periodLock(179L, d, d.plusDays(401), "secret"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(lock);
    }

    @Test void validRangeDelegates() {
        key("secret");
        LocalDate d = LocalDate.of(2026, 12, 1);
        var expected = new PeriodInputLockService.LockCheck(179L, List.of(), false, null, null);
        when(lock.check(179L, d, d.plusDays(400))).thenReturn(expected);
        assertThat(controller.periodLock(179L, d, d.plusDays(400), "secret")).isSameAs(expected);
    }

    @Test void closureStateOfAnUnknownMonthIsOpen() {
        key("secret");
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(179L, 2026, 12)).thenReturn(Optional.empty());
        var r = controller.periodClosure(179L, 2026, 12, "secret");
        assertThat(r.closed()).isFalse();
        assertThat(r.closedAt()).isNull();
        assertThat(r.closedAuto()).isFalse();
        assertThat(r.plRequiresClosure()).as("no settings row = required").isTrue();
    }

    @Test void closureStateCarriesTheCountryPlSwitch() {
        key("secret");
        var s = new com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting();
        s.setPaysId(179L);
        s.setPlRequiresPayrollClosure(false);
        when(settings.findById(179L)).thenReturn(Optional.of(s));
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(179L, 2026, 12)).thenReturn(Optional.empty());
        assertThat(controller.periodClosure(179L, 2026, 12, "secret").plRequiresClosure()).isFalse();
    }

    @Test void closureStateOfAClosedMonth() {
        key("secret");
        PayrollPeriodClosure c = new PayrollPeriodClosure();
        c.setStatus(PayrollPeriodClosure.CLOSED);
        c.setClosedAuto(true);
        c.setClosedAt(java.time.OffsetDateTime.parse("2026-12-05T07:00:00Z"));
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(179L, 2026, 11)).thenReturn(Optional.of(c));
        var r = controller.periodClosure(179L, 2026, 11, "secret");
        assertThat(r.closed()).isTrue();
        assertThat(r.closedAuto()).isTrue();
        assertThat(r.paysId()).isEqualTo(179L);
        assertThat(r.month()).isEqualTo(11);
    }

    @Test void monthOutOfRangeIs400() {
        key("secret");
        assertThatThrownBy(() -> controller.periodClosure(179L, 2026, 13, "secret"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

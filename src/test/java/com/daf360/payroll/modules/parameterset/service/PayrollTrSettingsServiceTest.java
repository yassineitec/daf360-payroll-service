package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.*;
import com.daf360.payroll.modules.parameterset.entity.*;
import com.daf360.payroll.modules.parameterset.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PayrollTrSettingsServiceTest {
    ParameterSetRepository sets = mock(ParameterSetRepository.class);
    PayrollTrSettingsRepository repo = mock(PayrollTrSettingsRepository.class);
    ConfigHistoryRecorder history = mock(ConfigHistoryRecorder.class);
    ParameterSetService parameterSetService = mock(ParameterSetService.class);
    PayrollTrSettingsService service;
    ParameterSet ps;

    @BeforeEach void setUp() {
        service = new PayrollTrSettingsService(sets, repo, history, parameterSetService);
        ps = new ParameterSet(); ps.setId(7L); ps.setPaysId(1L); ps.setVersion(5); ps.setFiscalYear(2026);
        when(sets.findById(7L)).thenReturn(Optional.of(ps));
        when(repo.findByParameterSetId(7L)).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        PayrollRubrique tr = new PayrollRubrique(); tr.setCalcMode("NET_GARANTI"); tr.setIsActive(true);
        when(parameterSetService.loadRubriques(7L)).thenReturn(List.of(tr));
    }

    @Test void getWithoutRowReturnsDefaults() {
        TrSettingsResponse r = service.get(7L);
        assertThat(r.saved().allNull()).isTrue();
        assertThat(r.effective()).isEqualTo(PayrollTrSettingsService.DEFAULTS);
        assertThat(r.effective().grossUpMethod()).isEqualTo("NET_CONTRACTUEL");
        assertThat(r.effective().fullMonthDays()).isEqualTo(22);
        assertThat(r.hasVoucherRubrique()).isTrue();
    }

    @Test void saveCreatesRowRecordsHistoryAndSyncsTheLoadedSet() {
        service.save(7L, 3L, new TrSettingsValues("EXACT", null, null, new BigDecimal("8"), null, null));
        verify(repo).save(argThat(s -> "EXACT".equals(s.getGrossUpMethod()) && s.getParameterSetId() == 7L));
        verify(history).record(eq(ConfigHistoryRecorder.PARAMETER_SET), eq(7L), eq(1L), anyString(),
                eq("UPDATE_TR_SETTINGS"), anyList(), isNull(), eq(false));
        assertThat(ps.trSettings().getGrossUpMethod()).isEqualTo("EXACT");
    }

    @Test void allNullDeletesTheRow() {
        PayrollTrSettings row = new PayrollTrSettings(); row.setParameterSetId(7L); row.setGrossUpMethod("EXACT");
        ps.setTrSettingsRows(new HashSet<>(Set.of(row)));
        when(repo.findByParameterSetId(7L)).thenReturn(Optional.of(row));
        service.save(7L, 3L, new TrSettingsValues(null, null, null, null, null, null));
        verify(repo).delete(row);
        assertThat(ps.trSettings()).isNull();
    }

    @Test void invalidValuesAre422() {
        assertThatThrownBy(() -> service.save(7L, 3L, new TrSettingsValues("FOO", 40, new BigDecimal("-1"), null, "BAR", null)))
                .isInstanceOf(AssemblyFormulaException.class)
                .satisfies(e -> assertThat(e.getMessage().toLowerCase())
                        .contains("méthode", "jours", "valeur faciale", "mode"));
        verify(repo, never()).save(any());
    }
}

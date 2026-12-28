package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollFormulaDtos.*;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollFormula;
import com.daf360.payroll.modules.parameterset.repository.ParameterSetRepository;
import com.daf360.payroll.modules.parameterset.repository.PayrollFormulaRepository;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PayrollFormulaServiceTest {

    @Mock ParameterSetRepository paramSetRepo;
    @Mock PayrollFormulaRepository formulaRepo;
    @Mock ConfigHistoryRecorder history;
    @Mock ParameterSetService parameterSetService;
    @Mock com.daf360.payroll.engine.PayrollSimulatorService simulator;
    PayrollFormulaService service;
    ParameterSet ps;

    @BeforeEach
    void setUp() {
        service = new PayrollFormulaService(paramSetRepo, formulaRepo, history, parameterSetService, simulator);
        ps = new ParameterSet();
        ps.setId(7L); ps.setPaysId(179L); ps.setVersion(5); ps.setFiscalYear(2026); ps.setStatus("ACTIVE");
        lenient().when(paramSetRepo.findById(7L)).thenReturn(Optional.of(ps));
    }

    @Test void getReturnsDefaultsWhenNothingIsStored() {
        when(formulaRepo.findByParameterSetId(7L)).thenReturn(List.of());
        FormulasResponse r = service.get(7L);
        assertThat(r.formulas()).extracting(FormulaView::code)
                .containsExactly("BRUT_MENSUEL", "BASE_IMPOSABLE", "NET", "COUT_CHARGE");
        assertThat(r.formulas()).allMatch(f -> !f.custom() && f.expression().equals(f.defaultExpression()));
        assertThat(r.variables()).isNotEmpty();
    }

    @Test void saveStoresCustomFormulaOnAnyStatusAndRecordsHistory() {
        when(formulaRepo.findByParameterSetId(7L)).thenReturn(List.of());
        service.save(7L, 42L, List.of(new FormulaInput("NET", "BASE_IMPOSABLE - IRPP - CSS")));
        verify(formulaRepo).saveAll(argThat((List<PayrollFormula> l) -> l.size() == 1
                && l.get(0).getCode().equals("NET") && l.get(0).getUpdatedBy().equals(42L)));
        verify(history).record(eq(ConfigHistoryRecorder.PARAMETER_SET), eq(7L), eq(179L), anyString(),
                eq("UPDATE_FORMULAS"), argThat(ch -> !ch.isEmpty()), isNull(), eq(false));
    }

    @Test void saveWithDefaultExpressionOrNullDeletesTheRow() {
        PayrollFormula stored = new PayrollFormula();
        stored.setParameterSetId(7L); stored.setCode("NET"); stored.setExpression("BASE_IMPOSABLE - IRPP");
        when(formulaRepo.findByParameterSetId(7L)).thenReturn(List.of(stored));
        ps.getFormulas().add(stored);   // le jeu chargé porte la formule (association EAGER)
        service.save(7L, 42L, List.of(new FormulaInput("NET", null)));
        verify(formulaRepo).deleteAll(List.of(stored));
        // sinon Hibernate refuse le flush : instance supprimée encore référencée par le jeu (500 vu en E2E)
        assertThat(ps.getFormulas()).isEmpty();
    }

    @Test void saveAddsNewFormulaToTheLoadedSetCollection() {
        when(formulaRepo.findByParameterSetId(7L)).thenReturn(List.of());
        when(formulaRepo.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        service.save(7L, 42L, List.of(new FormulaInput("NET", "BASE_IMPOSABLE - IRPP - CSS")));
        assertThat(ps.getFormulas()).extracting(PayrollFormula::getCode).containsExactly("NET");
    }

    @Test void saveRejectsInvalidFormulasWithDetails() {
        assertThatThrownBy(() -> service.save(7L, 42L, List.of(new FormulaInput("NET", "BASE_IMPOSABLE - FOO"))))
                .isInstanceOf(AssemblyFormulaException.class).hasMessageContaining("FOO");
        verify(formulaRepo, never()).saveAll(any());
    }

    @Test void previewNeverWritesAndReportsCandidateFailure() {
        com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult ok =
                new com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult(
                        java.math.BigDecimal.TEN, java.math.BigDecimal.TEN, java.math.BigDecimal.TEN,
                        java.math.BigDecimal.TEN, java.math.BigDecimal.TEN, java.math.BigDecimal.ZERO,
                        java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO,
                        java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, 0, true, List.of(), List.of(), null);
        when(simulator.computeFromGross(any(), any(), any(), any(), any(), any(), anyInt(), anyBoolean(), anyInt(), any(com.daf360.payroll.engine.PayrollSimulatorService.TaxOptions.class)))
                .thenReturn(ok).thenThrow(new AssemblyFormulaException("boom"));
        List<PreviewResult> out = service.preview(7L, new PreviewRequest(
                List.of(new FormulaInput("NET", "BASE_IMPOSABLE - IRPP")),
                List.of(new PreviewCase("c1", "BRUT_TO_NET", java.math.BigDecimal.valueOf(1000), "CDI", false, 0))));
        assertThat(out).hasSize(1);
        assertThat(out.get(0).before()).isNotNull();
        assertThat(out.get(0).after()).isNull();
        assertThat(out.get(0).error()).isEqualTo("boom");
        verify(formulaRepo, never()).saveAll(any());
        verify(formulaRepo, never()).deleteAll(any());
    }

    @Test void saveAndPreviewRejectNullOrUnknownCode() {
        assertThatThrownBy(() -> service.save(7L, 42L, List.of(new FormulaInput(null, "1"))))
                .isInstanceOf(AssemblyFormulaException.class).hasMessageContaining("Formule inconnue");
        assertThatThrownBy(() -> service.preview(7L, new PreviewRequest(
                Collections.singletonList(null), List.of())))
                .isInstanceOf(AssemblyFormulaException.class).hasMessageContaining("Formule inconnue");
    }

    @Test void previewRejectsInvalidProposedFormula() {
        assertThatThrownBy(() -> service.preview(7L, new PreviewRequest(
                List.of(new FormulaInput("NET", "BASE_IMPOSABLE - FOO")), List.of())))
                .isInstanceOf(AssemblyFormulaException.class).hasMessageContaining("FOO");
    }

    @Test void previewCandidateRuntimeFailureBecomesCaseError() {
        com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult ok =
                new com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult(
                        java.math.BigDecimal.TEN, java.math.BigDecimal.TEN, java.math.BigDecimal.TEN,
                        java.math.BigDecimal.TEN, java.math.BigDecimal.TEN, java.math.BigDecimal.ZERO,
                        java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO,
                        java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, 0, true, List.of(), List.of(), null);
        when(simulator.computeFromGross(any(), any(), any(), any(), any(), any(), anyInt(), anyBoolean(), anyInt(), any(com.daf360.payroll.engine.PayrollSimulatorService.TaxOptions.class)))
                .thenReturn(ok).thenThrow(new IllegalStateException("kaboom"));
        List<PreviewResult> out = service.preview(7L, new PreviewRequest(
                List.of(new FormulaInput("NET", "BASE_IMPOSABLE - IRPP")),
                List.of(new PreviewCase("c1", "BRUT_TO_NET", java.math.BigDecimal.valueOf(1000), "CDI", false, 0))));
        assertThat(out.get(0).error()).isEqualTo("kaboom");
    }
}

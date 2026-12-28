package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.engine.*;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollFormulaDtos.*;
import com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.TrSettingsValues;
import com.daf360.payroll.modules.parameterset.entity.*;
import com.daf360.payroll.modules.parameterset.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Aperçu des formules TR avec le vrai moteur (réglages TR proposés, détail par ligne, formules TR enregistrées). */
class PayrollFormulaServiceTrPreviewTest {

    ParameterSetRepository paramSetRepo = mock(ParameterSetRepository.class);
    PayrollFormulaRepository formulaRepo = mock(PayrollFormulaRepository.class);
    ConfigHistoryRecorder history = mock(ConfigHistoryRecorder.class);
    ParameterSetService parameterSetService = mock(ParameterSetService.class);
    PayrollFormulaService service;
    ParameterSet ps;

    @BeforeEach void setUp() {
        PayrollSimulatorService simulator = new PayrollSimulatorService(
                new IrppCalculatorService(new ObjectMapper()), new ConvergenceEngine(),
                new TopologicalEvaluator(new FormulaEvaluatorService()));
        service = new PayrollFormulaService(paramSetRepo, formulaRepo, history, parameterSetService, simulator);
        ps = tunisia(); ps.setId(7L); ps.setPaysId(1L); ps.setVersion(5); ps.setFiscalYear(2026); ps.setStatus("ACTIVE");
        when(paramSetRepo.findById(7L)).thenReturn(Optional.of(ps));
        when(parameterSetService.loadRates(7L)).thenReturn(rates());
        when(parameterSetService.loadRubriques(7L)).thenReturn(List.of(tr198()));
    }

    private static ParameterSet tunisia() {
        ParameterSet p = new ParameterSet();
        p.setIrppBrackets("[" +
                "{\"lower\":0,\"upper\":5000,\"rate\":0}," +
                "{\"lower\":5000,\"upper\":10000,\"rate\":0.15}," +
                "{\"lower\":10000,\"upper\":20000,\"rate\":0.25}," +
                "{\"lower\":20000,\"upper\":30000,\"rate\":0.30}," +
                "{\"lower\":30000,\"upper\":40000,\"rate\":0.33}," +
                "{\"lower\":40000,\"upper\":50000,\"rate\":0.36}," +
                "{\"lower\":50000,\"upper\":70000,\"rate\":0.38}," +
                "{\"lower\":70000,\"upper\":null,\"rate\":0.40}]");
        p.setConvergenceTolerance(new BigDecimal("0.01"));
        p.setMaxConvergenceIterations(50);
        p.setAbattementRatePct(new BigDecimal("0.10"));
        p.setAbattementAnnualCap(new BigDecimal("2000"));
        p.setFamilyDeductionMarriedAmount(new BigDecimal("300"));
        p.setFamilyDeductionPerChildAmount(new BigDecimal("100"));
        p.setFamilyDeductionMaxChildren(4);
        return p;
    }

    private static List<SocialChargeRate> rates() {
        return List.of(rate("CNSS", "0.0968", "0.1657", "GROSS"), rate("CSS", "0.005", "0", "TAXABLE_BASE2"),
                rate("ACCIDENT_TRAVAIL_ER", "0", "0.01", "GROSS"));
    }

    private static SocialChargeRate rate(String code, String ee, String er, String base) {
        SocialChargeRate r = new SocialChargeRate();
        r.setContractType("CDI"); r.setChargeCode(code); r.setChargeLabel(code);
        r.setEmployeeRate(new BigDecimal(ee)); r.setEmployerRate(new BigDecimal(er));
        r.setBaseCalculation(base); r.setEvalOrder(0);
        return r;
    }

    private static PayrollRubrique tr198() {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("TICKETS_RESTO"); r.setLabelFr("Tickets restaurant"); r.setNature("AVANTAGE");
        r.setCalcMode("NET_GARANTI"); r.setAmount(new BigDecimal("198")); r.setDirection("CREDIT");
        r.setIsSubjectToIrpp(true); r.setIsSubjectToSocialCharges(false); r.setIsActive(true);
        return r;
    }

    private static PreviewCase aCase() {
        return new PreviewCase("REF_A", "BRUT_TO_NET", new BigDecimal("1768.173"), "CDI", false, 0);
    }

    @Test void previewWithProposedTrSettingsReturnsTrDetail() {
        var res = service.preview(7L, new PreviewRequest(List.of(), List.of(aCase()),
                new TrSettingsValues("EXACT", null, null, null, null, null)));
        PreviewResult r = res.get(0);
        assertThat(r.error()).isNull();
        assertThat(r.before().tr()).hasSize(1);
        assertThat(r.before().tr().get(0).cnssExcessEmployee()).isNotNull();
        assertThat(r.before().tr().get(0).cnssExcessEmployer()).isNotNull();
        assertThat(r.before().tr().get(0).cnssExcessEmployer().signum()).isPositive();
        assertThat(r.after().tr().get(0).variables()).containsKey("TR_BRUT_LIGNE");
        assertThat(r.after().tr().get(0).variables().get("TR_BRUT_LIGNE"))
                .isNotEqualByComparingTo(r.before().tr().get(0).variables().get("TR_BRUT_LIGNE"));
        verify(formulaRepo, never()).saveAll(any());
        verify(formulaRepo, never()).deleteAll(any());
    }

    @Test void previewRejectsInvalidTrSettings() {
        assertThatThrownBy(() -> service.preview(7L, new PreviewRequest(List.of(), List.of(),
                new TrSettingsValues("FOO", null, null, null, null, null))))
                .isInstanceOf(AssemblyFormulaException.class);
    }

    @Test void storedTrFormulaIsKeptOnBothSidesSoThereIsNoFalseGap() {
        PayrollFormula f = new PayrollFormula();
        f.setParameterSetId(7L); f.setCode("TR_BRUT_LIGNE"); f.setExpression("TR_PART_IMPOSABLE + 5");
        ps.getFormulas().add(f);
        PreviewResult r = service.preview(7L, new PreviewRequest(List.of(), List.of(aCase()))).get(0);
        assertThat(r.error()).isNull();
        assertThat(r.after().net()).isEqualByComparingTo(r.before().net());
        assertThat(r.after().tr().get(0).variables().get("TR_BRUT_LIGNE"))
                .isEqualByComparingTo(r.before().tr().get(0).variables().get("TR_BRUT_LIGNE"));
        assertThat(r.before().tr().get(0).variables().get("TR_BRUT_LIGNE"))
                .isEqualByComparingTo(r.before().tr().get(0).variables().get("TR_PART_IMPOSABLE").add(new BigDecimal("5")));
    }

    @Test void proposedTrRetenueEqualToTheProposedMethodDefaultIsNoCustomization() {
        // under EXACT the default retenue is TR_MONTANT: proposing it must drop it, i.e. same result as proposing nothing
        TrSettingsValues exact = new TrSettingsValues("EXACT", null, null, null, null, null);
        PreviewResult withIt = service.preview(7L, new PreviewRequest(
                List.of(new FormulaInput("TR_RETENUE", "TR_MONTANT")), List.of(aCase()), exact)).get(0);
        PreviewResult without = service.preview(7L, new PreviewRequest(List.of(), List.of(aCase()), exact)).get(0);
        assertThat(withIt.after().net()).isEqualByComparingTo(without.after().net());
        // TR_NET under EXACT is a real customization: accepted and computed
        PreviewResult custom = service.preview(7L, new PreviewRequest(
                List.of(new FormulaInput("TR_RETENUE", "TR_NET")), List.of(aCase()), exact)).get(0);
        assertThat(custom.error()).isNull();
    }
}

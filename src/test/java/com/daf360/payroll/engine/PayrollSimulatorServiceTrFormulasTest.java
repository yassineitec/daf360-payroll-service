package com.daf360.payroll.engine;

import com.daf360.payroll.engine.PayrollSimulatorService.*;
import com.daf360.payroll.engine.formula.TrFormulas;
import com.daf360.payroll.modules.parameterset.entity.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;

class PayrollSimulatorServiceTrFormulasTest {

    private final PayrollSimulatorService simulator = new PayrollSimulatorService(
            new IrppCalculatorService(new ObjectMapper()), new ConvergenceEngine(),
            new TopologicalEvaluator(new FormulaEvaluatorService()));

    /** Tunisia set 9 values (2025 barème, abattement 10 % capped 2000, family deductions). */
    private static ParameterSet tunisia() {
        ParameterSet ps = new ParameterSet();
        ps.setIrppBrackets("[" +
                "{\"lower\":0,\"upper\":5000,\"rate\":0}," +
                "{\"lower\":5000,\"upper\":10000,\"rate\":0.15}," +
                "{\"lower\":10000,\"upper\":20000,\"rate\":0.25}," +
                "{\"lower\":20000,\"upper\":30000,\"rate\":0.30}," +
                "{\"lower\":30000,\"upper\":40000,\"rate\":0.33}," +
                "{\"lower\":40000,\"upper\":50000,\"rate\":0.36}," +
                "{\"lower\":50000,\"upper\":70000,\"rate\":0.38}," +
                "{\"lower\":70000,\"upper\":null,\"rate\":0.40}]");
        ps.setConvergenceTolerance(new BigDecimal("0.01"));
        ps.setMaxConvergenceIterations(50);
        ps.setAbattementRatePct(new BigDecimal("0.10"));
        ps.setAbattementAnnualCap(new BigDecimal("2000"));
        ps.setFamilyDeductionMarriedAmount(new BigDecimal("300"));
        ps.setFamilyDeductionPerChildAmount(new BigDecimal("100"));
        ps.setFamilyDeductionMaxChildren(4);
        return ps;
    }

    private static List<SocialChargeRate> rates() {
        return List.of(
                rate("CNSS", "0.0968", "0.1657", "GROSS"),
                rate("CSS", "0.005", "0", "TAXABLE_BASE2"),
                rate("ACCIDENT_TRAVAIL_ER", "0", "0.01", "GROSS"));
    }

    private static SocialChargeRate rate(String code, String ee, String er, String base) {
        SocialChargeRate r = new SocialChargeRate();
        r.setContractType("CDI");
        r.setChargeCode(code);
        r.setChargeLabel(code);
        r.setEmployeeRate(new BigDecimal(ee));
        r.setEmployerRate(new BigDecimal(er));
        r.setBaseCalculation(base);
        r.setEvalOrder(0);
        return r;
    }
    private static final PayrollRubrique TR = tr198();

    private static PayrollRubrique tr198() {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("TICKETS_RESTO"); r.setLabelFr("Tickets restaurant"); r.setNature("AVANTAGE");
        r.setCalcMode("NET_GARANTI"); r.setAmount(new BigDecimal("198")); r.setDirection("CREDIT");
        r.setIsSubjectToIrpp(true); r.setIsSubjectToSocialCharges(false); r.setIsActive(true);
        return r;
    }

    private PayrollResult gross(ParameterSet ps, TaxOptions o) {
        return simulator.computeFromGross(new BigDecimal("1768.173"), ps, rates(), List.of(), List.of(TR),
                "CDI", 22, false, 0, o);
    }

    private static ParameterSet withFormula(String code, String expr) {
        ParameterSet ps = tunisia();
        PayrollFormula f = new PayrollFormula(); f.setCode(code); f.setExpression(expr);
        ps.setFormulas(new java.util.ArrayList<>(List.of(f)));
        return ps;
    }

    private static final TaxOptions EXACT = new TaxOptions(null, null, null, GrossUpMethod.EXACT);

    @Test void lineCarriesTheFormulaVariables() {
        NetGarantiLine l = gross(tunisia(), EXACT).netGarantiLines().get(0);
        assertThat(l.variables()).containsKeys("TR_MONTANT", "TR_JOURS", "TR_JOURS_MOIS", "TR_VALEUR_FACIALE",
                "TR_EXONERE_JOUR", "TR_NET", "TR_RETENUE", "TR_BASE_EXCEDENT", "TR_PART_IMPOSABLE",
                "TR_CNSS_EXC_SAL", "TR_CNSS_EXC_PAT", "TR_BRUT_LIGNE");
        assertThat(l.variables().get("TR_NET")).isEqualByComparingTo("198");
        assertThat(l.variables().get("TR_RETENUE")).isEqualByComparingTo("198");
        assertThat(l.variables().get("TR_BRUT_LIGNE")).isEqualByComparingTo(l.gross());
    }

    @Test void defaultFormulaTextGivesTheSameResultAsNoFormula() {
        PayrollResult none = gross(tunisia(), EXACT);
        for (String code : TrFormulas.CODES) {
            PayrollResult same = gross(withFormula(code, TrFormulas.defaultOf(code, "EXACT")), EXACT);
            assertThat(same.netInHand()).as(code).isEqualByComparingTo(none.netInHand());
            assertThat(same.gross()).as(code).isEqualByComparingTo(none.gross());
        }
    }

    @Test void customNetChangesTheGuaranteedNet() {
        NetGarantiLine l = gross(withFormula("TR_NET", "TR_JOURS * 10"), EXACT).netGarantiLines().get(0);
        assertThat(l.net()).isEqualByComparingTo("220");
        assertThat(l.gross()).isGreaterThan(gross(tunisia(), EXACT).netGarantiLines().get(0).gross());
    }

    @Test void customRetenueChangesTheCashNet() {
        PayrollResult base = gross(tunisia(), EXACT);
        PayrollResult r = gross(withFormula("TR_RETENUE", "TR_MONTANT - 10"), EXACT);
        assertThat(r.netInHand().subtract(base.netInHand())).isEqualByComparingTo("10");
    }

    @Test void customBrutLigneAddsUntaxedGross() {
        PayrollResult base = gross(tunisia(), EXACT);
        PayrollResult r = gross(withFormula("TR_BRUT_LIGNE", "TR_PART_IMPOSABLE + 5"), EXACT);
        assertThat(r.gross().subtract(base.gross())).isEqualByComparingTo("5");
        assertThat(r.irppAmount()).isEqualByComparingTo(base.irppAmount());   // taxable base grows by H only
        assertThat(r.netInHand().subtract(base.netInHand())).isEqualByComparingTo("5");
    }

    @Test void customExcessBaseUsedWhenModeIsNotNone() {
        ParameterSet ps = withFormula("TR_BASE_EXCEDENT", "TR_JOURS * 2");
        NetGarantiLine l = gross(ps, EXACT).netGarantiLines().get(0);   // default mode ACCRUED_YEAR_END
        assertThat(l.cnssExcessBase()).isEqualByComparingTo("44");
    }
}

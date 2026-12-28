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

    private static ParameterSet withFormulas(java.util.Map<String, String> m) {
        ParameterSet ps = tunisia();
        List<PayrollFormula> l = new java.util.ArrayList<>();
        m.forEach((c, e) -> { PayrollFormula f = new PayrollFormula(); f.setCode(c); f.setExpression(e); l.add(f); });
        ps.setFormulas(l);
        return ps;
    }

    @Test void defaultFormulaTextGivesTheSameResultAsNoFormula() {
        GrossUpMethod[] methods = {null, GrossUpMethod.EXACT, GrossUpMethod.ONE_PASS};
        Integer[] days = {null, 20};
        TrCnssExcessMode[] modes = TrCnssExcessMode.values();
        for (GrossUpMethod m : methods) for (Integer d : days) for (TrCnssExcessMode mode : modes) {
            String name = m == null ? "NET_CONTRACTUEL" : m.name();
            TaxOptions o = new TaxOptions(null, null, null, m, d, TrRule.ofMode(mode));
            String label = name + "/" + d + "/" + mode;
            // Known legacy quirk: with NET_CONTRACTUEL and fewer days the legacy excess base uses face value net/22,
            // so TR_BASE_EXCEDENT written out is not identical: leave that formula out for this combination.
            boolean skipExcess = m == null && d != null;
            java.util.Map<String, String> all = new java.util.LinkedHashMap<>();
            for (String code : TrFormulas.CODES) {
                if (skipExcess && code.equals(TrFormulas.TR_BASE_EXCEDENT)) continue;
                all.put(code, TrFormulas.defaultOf(code, name));
            }
            PayrollResult none = gross(tunisia(), o), same = gross(withFormulas(all), o);
            assertThat(same.netInHand()).as(label).isCloseTo(none.netInHand(), org.assertj.core.data.Offset.offset(new BigDecimal("0.0001")));
            assertThat(same.gross()).as(label).isCloseTo(none.gross(), org.assertj.core.data.Offset.offset(new BigDecimal("0.0001")));
            assertThat(same.loadedCost()).as(label).isCloseTo(none.loadedCost(), org.assertj.core.data.Offset.offset(new BigDecimal("0.0001")));
            if (!none.netGarantiLines().isEmpty())
                assertThat(same.netGarantiLines().get(0).cnssExcessBase()).as(label)
                        .isCloseTo(none.netGarantiLines().get(0).cnssExcessBase(), org.assertj.core.data.Offset.offset(new BigDecimal("0.0001")));
        }
    }

    @Test void customRetenueDoesNotMoveTheLegacyExcessBase() {
        NetGarantiLine base = gross(tunisia(), EXACT).netGarantiLines().get(0);
        PayrollResult baseR = gross(tunisia(), EXACT);
        PayrollResult r = gross(withFormula("TR_RETENUE", "TR_MONTANT - 10"), EXACT);
        assertThat(base.cnssExcessBase()).isEqualByComparingTo("22");
        assertThat(r.netGarantiLines().get(0).cnssExcessBase()).isEqualByComparingTo(base.cnssExcessBase());
        assertThat(r.trCnssExcess().employee()).isEqualByComparingTo(baseR.trCnssExcess().employee());
    }

    @Test void netContractuelCustomNetSameValueGivesIdenticalResults() {
        TaxOptions o = TaxOptions.DEFAULT;
        PayrollResult none = gross(tunisia(), o);
        PayrollResult same = gross(withFormula("TR_NET", "TR_JOURS*TR_VALEUR_FACIALE"), o);
        assertThat(same.netInHand()).isEqualByComparingTo(none.netInHand());
        assertThat(same.gross()).isEqualByComparingTo(none.gross());
        assertThat(same.netGarantiLines().get(0).cnssExcessBase()).isEqualByComparingTo(none.netGarantiLines().get(0).cnssExcessBase());
    }

    @Test void customExcessBaseIgnoredInModeNone() {
        TaxOptions none = new TaxOptions(null, null, null, GrossUpMethod.EXACT, null, TrRule.ofMode(TrCnssExcessMode.NONE));
        NetGarantiLine l = gross(withFormula("TR_BASE_EXCEDENT", "TR_JOURS * 2"), none).netGarantiLines().get(0);
        assertThat(l.cnssExcessBase()).isEqualByComparingTo("0");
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

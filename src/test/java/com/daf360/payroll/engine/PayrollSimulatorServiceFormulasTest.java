package com.daf360.payroll.engine;

import com.daf360.payroll.engine.formula.AssemblyExpression;
import com.daf360.payroll.engine.formula.AssemblyFormulas;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollFormula;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class PayrollSimulatorServiceFormulasTest {

    private PayrollSimulatorService simulator;
    private ParameterSet ps;

    @BeforeEach
    void setUp() {
        simulator = new PayrollSimulatorService(new IrppCalculatorService(new ObjectMapper()),
                new ConvergenceEngine(), new TopologicalEvaluator(new FormulaEvaluatorService()));
        ps = new ParameterSet();
        ps.setIrppBrackets("[{\"lower\":0,\"upper\":5000,\"rate\":0},{\"lower\":5000,\"upper\":20000,\"rate\":0.26},"
                + "{\"lower\":20000,\"upper\":30000,\"rate\":0.28},{\"lower\":30000,\"upper\":50000,\"rate\":0.32},"
                + "{\"lower\":50000,\"upper\":null,\"rate\":0.35}]");
        ps.setConvergenceTolerance(new BigDecimal("0.01"));
        ps.setMaxConvergenceIterations(50);
        ps.setAbattementRatePct(new BigDecimal("0.10"));
        ps.setAbattementAnnualCap(new BigDecimal("2000"));
        ps.setFamilyDeductionMarriedAmount(new BigDecimal("300"));
        ps.setFamilyDeductionPerChildAmount(new BigDecimal("100"));
        ps.setFamilyDeductionMaxChildren(4);
    }

    private static List<SocialChargeRate> rates() {
        return List.of(rate("CNSS", "0.0968", "0.1657", "GROSS"), rate("AT", "0", "0.01", "GROSS"),
                rate("CSS", "0.005", "0", "TAXABLE_BASE2"));
    }

    private static SocialChargeRate rate(String code, String ee, String er, String base) {
        SocialChargeRate r = new SocialChargeRate();
        r.setContractType("CDI"); r.setChargeCode(code); r.setChargeLabel(code);
        r.setEmployeeRate(new BigDecimal(ee)); r.setEmployerRate(new BigDecimal(er));
        r.setBaseCalculation(base); r.setEvalOrder(0);
        return r;
    }

    private void custom(String code, String expression) {
        PayrollFormula f = new PayrollFormula();
        f.setCode(code); f.setExpression(expression);
        ps.getFormulas().add(f);
    }

    private PayrollSimulatorService.PayrollResult gross(String g) {
        return simulator.computeFromGross(new BigDecimal(g), ps, rates(), List.of(), List.of(), "CDI", 22,
                false, 0, PayrollSimulatorService.TaxOptions.DEFAULT);
    }

    @Test
    void defaultFormulasReproduceTheEngineOnEveryOutput() {
        for (String g : List.of("462", "1500", "3133.301", "15278.572")) {
            var r = gross(g);
            Map<String, BigDecimal> v = new HashMap<>(r.formulaVariables());
            BigDecimal brut = AssemblyExpression.parse(AssemblyFormulas.defaultOf("BRUT_MENSUEL")).evaluate(v);
            v.put("BRUT_MENSUEL", brut);
            BigDecimal base = AssemblyExpression.parse(AssemblyFormulas.defaultOf("BASE_IMPOSABLE")).evaluate(v);
            v.put("BASE_IMPOSABLE", base);
            BigDecimal net = AssemblyExpression.parse(AssemblyFormulas.defaultOf("NET")).evaluate(v);
            BigDecimal cout = AssemblyExpression.parse(AssemblyFormulas.defaultOf("COUT_CHARGE")).evaluate(v);
            assertThat(brut).as("brut " + g).isEqualByComparingTo(r.gross());
            assertThat(base).as("base " + g).isEqualByComparingTo(r.taxableBase());
            assertThat(net).as("net " + g).isCloseTo(r.netInHand(), within(new BigDecimal("0.0001")));
            assertThat(cout).as("coût " + g).isCloseTo(r.loadedCost(), within(new BigDecimal("0.0001")));
            assertThat(r.baseGross()).isEqualByComparingTo(g);
        }
    }

    @Test
    void customNetFormulaChangesTheNet() {
        BigDecimal before = gross("1500").netInHand();
        custom("NET", AssemblyFormulas.defaultOf("NET") + " - 10");
        assertThat(gross("1500").netInHand()).isEqualByComparingTo(before.subtract(BigDecimal.TEN));
    }

    @Test
    void customBaseImposableFeedsTheIrpp() {
        var before = gross("3000");
        custom("BASE_IMPOSABLE", "SALAIRE_BASE - COTIS_SAL - 200");
        var after = gross("3000");
        assertThat(after.taxableBase()).isEqualByComparingTo(before.taxableBase().subtract(new BigDecimal("200")));
        assertThat(after.irppAmount()).isLessThan(before.irppAmount());
    }

    @Test
    void netToGrossReachesTheTargetWithACustomNet() {
        custom("NET", AssemblyFormulas.defaultOf("NET") + " - 10");
        var r = simulator.computeFromNet(new BigDecimal("1200"), ps, rates(), List.of(), List.of(), "CDI", 22,
                false, 0, PayrollSimulatorService.TaxOptions.DEFAULT);
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("1200"), within(new BigDecimal("0.01")));
        ps.getFormulas().clear();
        var plain = simulator.computeFromNet(new BigDecimal("1200"), ps, rates(), List.of(), List.of(), "CDI", 22,
                false, 0, PayrollSimulatorService.TaxOptions.DEFAULT);
        assertThat(r.baseGross()).isGreaterThan(plain.baseGross());
    }

    @Test
    void invalidStoredFormulaFailsLoudly() {
        custom("NET", "BASE_IMPOSABLE - INCONNUE");
        assertThatThrownBy(() -> gross("1500")).isInstanceOf(AssemblyFormulaException.class)
                .hasMessageContaining("NET");
    }

    @Test void formulaVariablesAreOrdered() {
        PayrollSimulatorService.PayrollResult r = gross("2000");
        assertThat(r.formulaVariables().keySet().iterator().next()).isEqualTo("SALAIRE_BASE");
        assertThat(new ArrayList<>(r.formulaVariables().keySet()).subList(0, 3))
                .containsExactly("SALAIRE_BASE", "GAINS_SOUMIS_COTIS", "GAINS_IMPOSABLES");
    }
}

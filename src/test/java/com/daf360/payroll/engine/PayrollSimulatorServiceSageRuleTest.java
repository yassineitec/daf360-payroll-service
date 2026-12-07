package com.daf360.payroll.engine;

import com.daf360.payroll.engine.PayrollSimulatorService.GrossUpMethod;
import com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult;
import com.daf360.payroll.engine.PayrollSimulatorService.TaxOptions;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Default meal-voucher rule = the Sage rule read from the 2026 payroll journal (synthetic amounts here):
 * the contract net N is paid; the salary gross is found by bisection on [N, 2N] (salary-only cash net just
 * under N), the voucher gross by bisection on [0, N] (cash net just under N), then the net is rounded up.
 */
class PayrollSimulatorServiceSageRuleTest {

    private final PayrollSimulatorService simulator = new PayrollSimulatorService(
            new IrppCalculatorService(new ObjectMapper()),
            new ConvergenceEngine(),
            new TopologicalEvaluator(new FormulaEvaluatorService()));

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
        return ps;
    }

    private static List<SocialChargeRate> rates() {
        return List.of(rate("CNSS", "0.0968", "0.1657", "GROSS"), rate("CSS", "0.005", "0", "TAXABLE_BASE2"));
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

    private static PayrollRubrique tr() {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("TICKETS_RESTO");
        r.setLabelFr("Tickets restaurant");
        r.setNature("AVANTAGE");
        r.setCalcMode(PayrollSimulatorService.CALC_MODE_NET_GARANTI);
        r.setAmount(new BigDecimal("198"));
        r.setDirection("CREDIT");
        r.setIsActive(true);
        return r;
    }

    private PayrollResult fromNet(String net) {
        return simulator.computeFromNet(new BigDecimal(net), tunisia(), rates(), List.of(), List.of(tr()), "CDI", 22,
                false, 0, TaxOptions.DEFAULT);
    }

    @Test
    @DisplayName("Net → brut : le net à payer arrondi = le net contractuel, le net avant arrondi juste en dessous")
    void netToGross_paysTheContractNet() {
        for (String n : List.of("1200", "1500", "2320", "4000")) {
            PayrollResult r = fromNet(n);
            BigDecimal net = new BigDecimal(n);
            assertThat(r.convergenceOk()).as(n).isTrue();
            assertThat(r.netInHand()).as(n).isLessThanOrEqualTo(net).isGreaterThan(net.subtract(BigDecimal.ONE));
            assertThat(r.netInHand().setScale(0, RoundingMode.CEILING)).as(n).isEqualByComparingTo(net);
        }
    }

    @Test
    @DisplayName("Net → brut : le salaire brut est un point de la dichotomie de Sage sur [N, 2N] (N + N × j / 2^k)")
    void netToGross_salaryIsASageBisectionPoint() {
        PayrollResult r = fromNet("1200");
        BigDecimal salary = r.gross().subtract(r.netGarantiLines().get(0).gross());
        BigDecimal steps = salary.subtract(new BigDecimal("1200")).divide(new BigDecimal("1200"), 12, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(1 << 16));
        assertThat(steps.subtract(steps.setScale(0, RoundingMode.HALF_UP)).abs()).isLessThan(new BigDecimal("0.01"));
    }

    @Test
    @DisplayName("Brut → net : net contractuel = net du salaire seul arrondi au dinar supérieur ; le TR y ramène le net")
    void grossToNet_balancesToTheRoundedSalaryNet() {
        PayrollResult salaryOnly = simulator.computeFromGross(new BigDecimal("3262.178"), tunisia(), rates(), List.of(),
                List.of(), "CDI", 22, false, 0, TaxOptions.DEFAULT);
        PayrollResult r = simulator.computeFromGross(new BigDecimal("3262.178"), tunisia(), rates(), List.of(),
                List.of(tr()), "CDI", 22, false, 0, TaxOptions.DEFAULT);
        BigDecimal contract = salaryOnly.netInHand().subtract(new BigDecimal("0.01")).setScale(0, RoundingMode.CEILING);
        assertThat(r.netInHand()).isLessThanOrEqualTo(contract).isGreaterThan(contract.subtract(BigDecimal.ONE));
        assertThat(r.rubriquesDebit()).isEqualByComparingTo("198");
    }

    @Test
    @DisplayName("Année stable : la règle Sage ≈ le TR « exact » (à la dichotomie près, < 2 DT)")
    void stableYear_closeToExact() {
        PayrollResult sage = simulator.computeFromGross(new BigDecimal("3262.178"), tunisia(), rates(), List.of(),
                List.of(tr()), "CDI", 22, false, 0, TaxOptions.DEFAULT);
        PayrollResult exact = simulator.computeFromGross(new BigDecimal("3262.178"), tunisia(), rates(), List.of(),
                List.of(tr()), "CDI", 22, false, 0, new TaxOptions(null, null, null, GrossUpMethod.EXACT));
        assertThat(sage.netGarantiLines().get(0).gross())
                .isCloseTo(exact.netGarantiLines().get(0).gross(), within(new BigDecimal("2")));
    }

    @Test
    @DisplayName("Moins de jours de TR : « AVANCE TR » = jours × 9 (et non 198)")
    void fewerDays_withheldIsDaysTimesFaceValue() {
        PayrollResult r = simulator.computeFromGross(new BigDecimal("3262.178"), tunisia(), rates(), List.of(),
                List.of(tr()), "CDI", 22, false, 0, new TaxOptions(null, null, null, null, 20));
        assertThat(r.rubriquesDebit()).isEqualByComparingTo("180");
    }

    @Test
    @DisplayName("0 jour de TR (mois sans ticket) : aucune ligne TR, rien retenu — le net est celui du salaire seul")
    void zeroVoucherDays_noVoucherLine() {
        PayrollResult r = simulator.computeFromGross(new BigDecimal("3901.400"), tunisia(), rates(), List.of(),
                List.of(tr()), "CDI", 22, false, 0, new TaxOptions(null, null, null, null, 0));
        PayrollResult salaryOnly = simulator.computeFromGross(new BigDecimal("3901.400"), tunisia(), rates(), List.of(),
                List.of(), "CDI", 22, false, 0, TaxOptions.DEFAULT);
        assertThat(r.netGarantiLines()).isEmpty();
        assertThat(r.rubriquesDebit()).isZero();
        assertThat(r.netInHand()).isEqualByComparingTo(salaryOnly.netInHand());
        assertThat(r.irppAmount()).isEqualByComparingTo(salaryOnly.irppAmount());
    }
}

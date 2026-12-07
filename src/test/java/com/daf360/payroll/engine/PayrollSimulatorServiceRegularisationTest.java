package com.daf360.payroll.engine;

import com.daf360.payroll.engine.PayrollSimulatorService.GrossUpMethod;
import com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult;
import com.daf360.payroll.engine.PayrollSimulatorService.TaxOptions;
import com.daf360.payroll.engine.PayrollSimulatorService.TrCnssExcessMode;
import com.daf360.payroll.engine.PayrollSimulatorService.TrRule;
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
 * Sage IRPP / CSS regularisation (read from the 2026 payroll journal, ≈ 99 % of the rows to 0.5 DT):
 * <pre>
 *   projected year P = taxable already paid + taxable of the month × months left (month included)
 *   base2            = ceil(P − min(10 % P, 2000) − family deductions)
 *   IRPP of month    = (IRPP(base2) − IRPP already withheld) / months left
 *   CSS of month     = (0.5 % × base2 − CSS already withheld) / months left
 * </pre>
 * Synthetic amounts only.
 */
class PayrollSimulatorServiceRegularisationTest {

    private final PayrollSimulatorService simulator = new PayrollSimulatorService(
            new IrppCalculatorService(new ObjectMapper()),
            new ConvergenceEngine(),
            new TopologicalEvaluator(new FormulaEvaluatorService()));

    private static final BigDecimal TOL = new BigDecimal("0.005");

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

    private PayrollResult gross(String gross, List<PayrollRubrique> rubriques, boolean married, int children,
                                TaxOptions o) {
        return simulator.computeFromGross(new BigDecimal(gross), tunisia(), rates(), List.of(), rubriques,
                "CDI", 22, married, children, o);
    }

    private static TaxOptions regul(int month, String taxable, String irpp, String css, GrossUpMethod g) {
        return new TaxOptions(null, month, new BigDecimal(taxable), g, null, TrRule.ofMode(TrCnssExcessMode.NONE),
                new BigDecimal(irpp), css == null ? null : new BigDecimal(css));
    }

    private static BigDecimal css(PayrollResult r, BigDecimal cnss) {
        return r.employeeCharges().subtract(cnss);
    }

    @Test
    @DisplayName("Formule : IRPP et CSS = (impôt de l'année projetée − déjà retenu) / mois restants")
    void handComputed() {
        // April (9 months left), 9 000 taxable, 1 200 IRPP and 40 CSS already withheld; salary 4 000 → taxable 3 612.8
        PayrollResult r = gross("4000", List.of(), false, 0, regul(4, "9000", "1200", "40", null));
        BigDecimal taxable = new BigDecimal("4000").subtract(new BigDecimal("387.2"));         // 9.68 % CNSS
        assertThat(r.taxableBase()).isEqualByComparingTo(taxable);
        double p = 9000 + taxable.doubleValue() * 9;                                            // 41 515.2
        double base2 = Math.ceil(p - Math.min(0.1 * p, 2000));                                  // 39 516
        double annualTax = 750 + 2500 + 3000 + (base2 - 30000) * 0.33;                          // 9 390.28
        assertThat(r.irppAmount().doubleValue()).isCloseTo((annualTax - 1200) / 9, within(0.005));
        assertThat(css(r, new BigDecimal("387.2")).doubleValue()).isCloseTo((0.005 * base2 - 40) / 9, within(0.005));
    }

    @Test
    @DisplayName("Salaire constant depuis janvier, retenues cumulées mois par mois : chaque mois = calcul × 12")
    void constantSalary_equalsTwelveMonths() {
        for (boolean withTr : new boolean[]{false, true}) {
            List<PayrollRubrique> rubriques = withTr ? List.of(tr()) : List.of();
            PayrollResult x12 = gross("3262.178", rubriques, false, 0,
                    new TaxOptions(null, null, null, GrossUpMethod.EXACT, null, TrRule.ofMode(TrCnssExcessMode.NONE)));
            BigDecimal cnss = x12.gross().subtract(x12.taxableBase());
            BigDecimal taxableYtd = BigDecimal.ZERO, irppYtd = BigDecimal.ZERO, cssYtd = BigDecimal.ZERO;
            for (int m = 1; m <= 12; m++) {
                PayrollResult r = gross("3262.178", rubriques, false, 0,
                        regul(m, taxableYtd.toPlainString(), irppYtd.toPlainString(), cssYtd.toPlainString(), GrossUpMethod.EXACT));
                assertThat(r.irppAmount()).as("TR %s month %d", withTr, m).isCloseTo(x12.irppAmount(), within(TOL));
                assertThat(css(r, cnss)).as("TR %s month %d", withTr, m).isCloseTo(css(x12, cnss), within(TOL));
                // the EXACT voucher gross-up moves by the dinar rounding of the IRPP base; late in the year
                // (1–2 months left) that step weighs more on the month: < 0.10 DT
                assertThat(r.netInHand()).as("TR %s month %d", withTr, m).isCloseTo(x12.netInHand(), within(new BigDecimal("0.10")));
                taxableYtd = taxableYtd.add(r.taxableBase());
                irppYtd = irppYtd.add(r.irppAmount());
                cssYtd = cssYtd.add(css(r, cnss));
            }
        }
    }

    @Test
    @DisplayName("Prime en janvier : trop retenu en janvier (vu comme 12 mois de prime), février régularise à la baisse")
    void bonusInJanuary_isRegularisedLater() {
        PayrollResult jan = gross("6000", List.of(), false, 0, regul(1, "0", "0", "0", null));
        BigDecimal cnssJan = jan.gross().subtract(jan.taxableBase());
        PayrollResult feb = gross("3000", List.of(), false, 0, regul(2, jan.taxableBase().toPlainString(),
                jan.irppAmount().toPlainString(), css(jan, cnssJan).toPlainString(), null));
        PayrollResult febX12 = gross("3000", List.of(), false, 0, TaxOptions.DEFAULT);
        assertThat(feb.irppAmount()).isLessThan(febX12.irppAmount());
    }

    @Test
    @DisplayName("Sans IRPP déjà retenu : ancienne méthode inchangée (part de l'impôt annuel)")
    void withoutPriorIrpp_isTheFormerMethod() {
        TaxOptions former = new TaxOptions(null, 8, new BigDecimal("1458.02"), null, null, null);
        TaxOptions sameNoIrpp = new TaxOptions(null, 8, new BigDecimal("1458.02"), null, null, null, null, new BigDecimal("50"));
        PayrollResult a = gross("1768.173", List.of(tr()), false, 0, former);
        PayrollResult b = gross("1768.173", List.of(tr()), false, 0, sameNoIrpp);
        assertThat(b.irppAmount()).isEqualByComparingTo(a.irppAmount());
        assertThat(b.employeeCharges()).isEqualByComparingTo(a.employeeCharges());
        assertThat(b.netInHand()).isEqualByComparingTo(a.netInHand());
    }

    @Test
    @DisplayName("Net → brut en régularisation : retrouve le brut (marié, 2 enfants, TR exact)")
    void netToGross_regularisation() {
        TaxOptions o = regul(5, "14000", "1900", "62", GrossUpMethod.EXACT);
        PayrollResult fwd = gross("3800", List.of(tr()), true, 2, o);
        PayrollResult back = simulator.computeFromNet(fwd.netInHand(), tunisia(), rates(), List.of(), List.of(tr()),
                "CDI", 22, true, 2, o);
        assertThat(back.convergenceOk()).isTrue();
        BigDecimal salary = back.gross().subtract(back.netGarantiLines().get(0).gross());
        assertThat(salary).isCloseTo(new BigDecimal("3800"), within(new BigDecimal("0.05")));
        assertThat(back.irppAmount()).isCloseTo(fwd.irppAmount(), within(new BigDecimal("0.05")));
        assertThat(back.netInHand()).isCloseTo(fwd.netInHand(), within(new BigDecimal("0.02")));
    }
}

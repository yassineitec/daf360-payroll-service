package com.daf360.payroll.engine;

import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * A real ARX Egypt payslip (October 2026, EGP, employment number 7) reproduced to the cent.
 * Amounts only — no personal data.
 *
 * <pre>
 *   Worth basic salary   10 500.00     Social insurance 2026   1 837.00
 *   Overtime              7 310.00     Income tax              4 357.35
 *   Other income            486.36     Martyrs fund tax           14.26
 *   Allowances            4 500.00     Total deductions        6 208.61
 *   Gross up              6 208.61
 *   Total                29 004.97     Net salary             22 796.36
 *   Company social insurance 3 131.25  (social insurance salary 16 700)
 * </pre>
 *
 * Rules read from it (they differ from the ARX rules file on two points):
 * <ul>
 *   <li>The company bears every employee deduction: « Gross up » = social insurance + tax + Martyrs,
 *       so the net is the sum of the other incomes — a net → gross computation;</li>
 *   <li>Social insurance = MIN(gross, 16 700) × 11 % / 18.75 %;</li>
 *   <li>« Other income » is outside the tax base and the Martyrs base (non-taxable credit);</li>
 *   <li>Martyrs tax = 0.05 % of the gross without the other income;</li>
 *   <li>Tax: annual taxable = 12 × (gross − social insurance) − <b>20 000</b> (not 15 000),
 *       <b>rounded down to 10 EGP</b>, Law 7/2024 scale (here 300 170 → 52 288.25 / 12).</li>
 * </ul>
 */
class PayrollSimulatorServiceEgyptPayslipTest {

    static final BigDecimal SALARY_WITHOUT_GROSS_UP = new BigDecimal("22310.00"); // basic + OT + allowances
    static final BigDecimal OTHER_INCOME = new BigDecimal("486.36");
    static final BigDecimal NET = new BigDecimal("22796.36");
    static final BigDecimal GROSS_UP = new BigDecimal("6208.61");

    private PayrollSimulatorService simulator;
    private ParameterSet ps;

    @BeforeEach
    void setUp() {
        simulator = new PayrollSimulatorService(
                new IrppCalculatorService(new ObjectMapper()),
                new ConvergenceEngine(),
                new TopologicalEvaluator(new FormulaEvaluatorService()));

        ps = new ParameterSet();
        ps.setIrppBrackets(PayrollSimulatorServiceEgyptConfigTest.EGYPT_2026_BRACKETS);
        ps.setConvergenceTolerance(new BigDecimal("0.01"));
        ps.setMaxConvergenceIterations(50);
        ps.setAbattementRatePct(BigDecimal.ONE);
        ps.setAbattementAnnualCap(new BigDecimal("20000"));
        ps.setIrppBaseRoundingStep(BigDecimal.TEN);
        ps.setIrppBaseRoundingMode("FLOOR");
    }

    private static List<SocialChargeRate> rates() {
        SocialChargeRate si = new SocialChargeRate();
        si.setContractType("CDI");
        si.setChargeCode("SOCIAL_INSURANCE");
        si.setChargeLabel("Social insurance");
        si.setEmployeeRate(new BigDecimal("0.11"));
        si.setEmployerRate(new BigDecimal("0.1875"));
        si.setBaseCalculation("CAPPED_GROSS");
        si.setCapAmount(new BigDecimal("16700"));
        si.setEvalOrder(10);
        return List.of(si);
    }

    private static List<PayrollRubrique> rubriques() {
        PayrollRubrique martyrs = new PayrollRubrique();
        martyrs.setCode("MARTYRS_TAX");
        martyrs.setLabelFr("Taxe des martyrs");
        martyrs.setNature("RETENUE");
        martyrs.setCalcMode("POURCENTAGE_BRUT");
        martyrs.setRate(new BigDecimal("0.0005"));
        martyrs.setDirection("DEBIT");
        martyrs.setIsSubjectToSocialCharges(false);
        martyrs.setIsSubjectToIrpp(false);
        martyrs.setDisplayOrder(10);

        PayrollRubrique other = new PayrollRubrique();
        other.setCode("OTHER_INCOME");
        other.setLabelFr("Autres revenus");
        other.setNature("INDEMNITE");
        other.setCalcMode("FIXE_MENSUEL");
        other.setAmount(OTHER_INCOME);
        other.setDirection("CREDIT");
        other.setIsSubjectToSocialCharges(false);
        other.setIsSubjectToIrpp(false);
        other.setDisplayOrder(20);
        return List.of(martyrs, other);
    }

    private static void assertPayslip(PayrollSimulatorService.PayrollResult r) {
        BigDecimal cent = new BigDecimal("0.005");
        assertThat(r.employeeCharges()).isCloseTo(new BigDecimal("1837.00"), within(cent));
        assertThat(r.employerCharges()).isCloseTo(new BigDecimal("3131.25"), within(cent));
        assertThat(r.irppAmount()).isCloseTo(new BigDecimal("4357.35"), within(cent));
        assertThat(r.rubriquesDebit()).isCloseTo(new BigDecimal("14.26"), within(cent));
        assertThat(r.rubriquesCredit()).isCloseTo(OTHER_INCOME, within(cent));
        assertThat(r.netInHand()).isCloseTo(NET, within(new BigDecimal("0.01")));
        assertThat(r.gross().add(OTHER_INCOME)).isCloseTo(new BigDecimal("29004.97"), within(new BigDecimal("0.01")));
    }

    @Test
    @DisplayName("Bulletin réel (brut → net) : chaque ligne au centime")
    void grossToNet_matchesPayslip() {
        BigDecimal gross = SALARY_WITHOUT_GROSS_UP.add(GROSS_UP);   // 28 518.61
        PayrollSimulatorService.PayrollResult r = simulator.computeFromGross(
                gross, ps, rates(), List.of(), rubriques(), "CDI", 22);

        assertPayslip(r);
        assertThat(r.taxableBase()).isCloseTo(new BigDecimal("26681.61"), within(new BigDecimal("0.005")));
    }

    @Test
    @DisplayName("Bulletin réel (net → brut) : le Gross Up retrouvé depuis le net payé")
    void netToGross_findsTheGrossUp() {
        PayrollSimulatorService.PayrollResult r = simulator.computeFromNet(
                NET, ps, rates(), List.of(), rubriques(), "CDI", 22);

        assertThat(r.convergenceOk()).isTrue();
        assertThat(r.gross().subtract(SALARY_WITHOUT_GROSS_UP)).isCloseTo(GROSS_UP, within(new BigDecimal("0.01")));
        assertPayslip(r);
    }

    @Test
    @DisplayName("Arrondi de la base : FLOOR au pas de 10, CEILING à l'unité par défaut (Tunisie inchangée)")
    void irppBaseRounding() {
        assertThat(PayrollSimulatorService.roundIrppBase(new BigDecimal("300179.32"), ps)).isEqualByComparingTo("300170");
        ParameterSet tn = new ParameterSet();
        assertThat(PayrollSimulatorService.roundIrppBase(new BigDecimal("300179.32"), tn)).isEqualByComparingTo("300180");
        assertThat(PayrollSimulatorService.roundIrppBase(new BigDecimal("300179.00"), tn)).isEqualByComparingTo("300179");
    }
}

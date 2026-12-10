package com.daf360.payroll.engine;

import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Egypt 2026 payroll rules from ARX Egypt (docs/Payroll_Egypt_Business_Rules.xlsx), configured
 * exactly as daf360-sql one-off/payroll/2026-11-26_egypt_parameter_set_2026_draft.sql does:
 * <ul>
 *   <li>Social insurance on MIN(gross, 16 700) at 11% employee / 18.75% employer;</li>
 *   <li>Personal exemption 1 250/month = abattement 100% capped at 15 000/year;</li>
 *   <li>Law 7/2024 scale. Above 600 000 the surcharges (+4 000 / 6 750 / 10 250 / 15 250, then a
 *       flat 300 000 + 27.5% above 1.2M) are 1-EGP-wide brackets whose rate (≥ 1, so divided by
 *       100 by {@link IrppCalculatorService}) carries the step;</li>
 *   <li>Martyrs tax 0.05% of gross, a DEBIT: deducted from net, not from the taxable base.</li>
 * </ul>
 * Expected values come from an independent implementation of the ARX formulas (not from the
 * engine). Monthly variable items (overtime, lateness, penalties) and the loan are not covered:
 * the engine has no input for them yet.
 */
class PayrollSimulatorServiceEgyptConfigTest {

    static final String EGYPT_2026_BRACKETS = "["
            + "{\"lower\":0,\"upper\":40000,\"rate\":0},"
            + "{\"lower\":40000,\"upper\":55000,\"rate\":0.10},"
            + "{\"lower\":55000,\"upper\":70000,\"rate\":0.15},"
            + "{\"lower\":70000,\"upper\":200000,\"rate\":0.20},"
            + "{\"lower\":200000,\"upper\":400000,\"rate\":0.225},"
            + "{\"lower\":400000,\"upper\":600000,\"rate\":0.25},"
            + "{\"lower\":600000,\"upper\":600001,\"rate\":400025},"
            + "{\"lower\":600001,\"upper\":700000,\"rate\":0.25},"
            + "{\"lower\":700000,\"upper\":700001,\"rate\":275025},"
            + "{\"lower\":700001,\"upper\":800000,\"rate\":0.25},"
            + "{\"lower\":800000,\"upper\":800001,\"rate\":350025},"
            + "{\"lower\":800001,\"upper\":900000,\"rate\":0.25},"
            + "{\"lower\":900000,\"upper\":900001,\"rate\":500025},"
            + "{\"lower\":900001,\"upper\":1200000,\"rate\":0.25},"
            + "{\"lower\":1200000,\"upper\":1200001,\"rate\":1000027.5},"
            + "{\"lower\":1200001,\"upper\":null,\"rate\":0.275}]";

    private PayrollSimulatorService simulator;
    private ParameterSet ps;

    @BeforeEach
    void setUp() {
        simulator = new PayrollSimulatorService(
                new IrppCalculatorService(new ObjectMapper()),
                new ConvergenceEngine(),
                new TopologicalEvaluator(new FormulaEvaluatorService()));

        ps = new ParameterSet();
        ps.setIrppBrackets(EGYPT_2026_BRACKETS);
        ps.setConvergenceTolerance(new BigDecimal("0.01"));
        ps.setMaxConvergenceIterations(50);
        ps.setAbattementRatePct(BigDecimal.ONE);
        ps.setAbattementAnnualCap(new BigDecimal("15000"));
    }

    private List<SocialChargeRate> rates() {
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

    private List<PayrollRubrique> rubriques() {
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
        return List.of(martyrs);
    }

    @ParameterizedTest(name = "brut {0} → impôt {1}, net {2}")
    @CsvSource({
            // gross,   tax/month,  net,        loaded cost
            "3000,      0,          2668.5000,  3562.50",   // below the exemption + 0% band
            "10000,     675.8333,   8219.1667,  11875.00",
            "16700,     1868.4333,  12986.2167, 19831.25",  // exactly the SI ceiling
            "25000,     3659.5917,  19490.9083, 28131.25",  // SI capped at 16 700
            "60000,     12457.4167, 45675.5833, 63131.25",  // annual base 682 956: +4 000 surcharge
            "75000,     16728.2500, 56397.2500, 78131.25",  // annual base 862 956: +10 250 surcharge
            "120000,    29651.0750, 88451.9250, 123131.25"  // annual base 1 402 956: flat 300 000 + 27.5%
    })
    @DisplayName("Brut → net : impôt, net et coût chargé = règles ARX")
    void grossToNet_matchesArxRules(String gross, String tax, String net, String cost) {
        PayrollSimulatorService.PayrollResult r = simulator.computeFromGross(
                new BigDecimal(gross), ps, rates(), List.of(), rubriques(), "CDI", 22);

        assertThat(r.irppAmount()).isCloseTo(new BigDecimal(tax), within(new BigDecimal("0.01")));
        assertThat(r.netInHand()).isCloseTo(new BigDecimal(net), within(new BigDecimal("0.01")));
        assertThat(r.loadedCost()).isCloseTo(new BigDecimal(cost), within(new BigDecimal("0.01")));
    }

    @Test
    @DisplayName("Brut 25 000 : assurance sociale plafonnée, taxe des martyrs hors base imposable")
    void grossToNet_detail_25000() {
        PayrollSimulatorService.PayrollResult r = simulator.computeFromGross(
                new BigDecimal("25000"), ps, rates(), List.of(), rubriques(), "CDI", 22);

        assertThat(r.employeeCharges()).isEqualByComparingTo("1837.0000");   // 16 700 × 11%
        assertThat(r.employerCharges()).isEqualByComparingTo("3131.2500");   // 16 700 × 18.75%
        assertThat(r.taxableBase()).isEqualByComparingTo("23163.0000");      // 25 000 − 1 837 (1 250 is in the IRPP base only)
        assertThat(r.rubriquesDebit()).isEqualByComparingTo("12.5000");      // martyrs 0.05%
    }

    @ParameterizedTest(name = "net {0}")
    @CsvSource({ "2668.50", "8219.1667", "19490.9083", "45675.5833", "88451.925" })
    @DisplayName("Net → brut → net : aller-retour cohérent (± 0.05)")
    void netToGross_roundTrip(String net) {
        PayrollSimulatorService.PayrollResult fromNet = simulator.computeFromNet(
                new BigDecimal(net), ps, rates(), List.of(), rubriques(), "CDI", 22);
        PayrollSimulatorService.PayrollResult back = simulator.computeFromGross(
                fromNet.gross(), ps, rates(), List.of(), rubriques(), "CDI", 22);

        assertThat(fromNet.convergenceOk()).isTrue();
        assertThat(back.netInHand()).isCloseTo(new BigDecimal(net), within(new BigDecimal("0.05")));
    }
}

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
 * Tunisian meal voucher (« ticket restaurant »), rule validated by the payroll team 2026-11-30:
 * <pre>
 *   TR net 198, of which 176 exempt from employee CNSS
 *   Gross TR = 198 + (1) IRPP on 198 + (2) employer CNSS on 198 + (3) employee CNSS on (198 - 176)
 * </pre>
 * Base case = the reference worksheet vector of {@link PayrollSimulatorServiceTunisiaConfigTest}
 * (gross 3000, single: taxable 2709.60, IRPP 535.0233, CSS 12.715, net 2161.8617). Expected
 * values below are computed by hand from the bracket table:
 * <ul>
 *   <li>(1) taxable 2907.60 → annual base 32 892 → IRPP 600.3633, minus 535.0233 = 65.3400</li>
 *   <li>(2) 198 × 16.57 % = 32.8086 &nbsp; (3) 22 × 9.68 % = 2.1296</li>
 *   <li>Gross TR = 298.2782 &nbsp; CSS on the new base 13.705 (+0.99, not part of (1))</li>
 * </ul>
 */
class PayrollSimulatorServiceNetGarantiTest {

    private PayrollSimulatorService simulator;
    private ParameterSet ps;

    @BeforeEach
    void setUp() {
        simulator = new PayrollSimulatorService(
                new IrppCalculatorService(new ObjectMapper()),
                new ConvergenceEngine(),
                new TopologicalEvaluator(new FormulaEvaluatorService()));

        ps = new ParameterSet();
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
    }

    private static List<SocialChargeRate> tunisiaRates() {
        return List.of(
                rate("CNSS", "0.0968", "0.1657", "GROSS"),
                rate("CSS", "0.005", "0", "TAXABLE_BASE2"),
                // Accident du travail: employer side, but NOT part of (2) — the rule says CNSS only.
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

    private static PayrollRubrique ticketResto(String net, String exempt) {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("TICKETS_RESTO");
        r.setLabelFr("Tickets restaurant");
        r.setNature("AVANTAGE");
        r.setCalcMode(PayrollSimulatorService.CALC_MODE_NET_GARANTI);
        r.setAmount(new BigDecimal(net));
        r.setCnssEeExemptAmount(exempt == null ? null : new BigDecimal(exempt));
        r.setDirection("CREDIT");
        r.setIsActive(true);
        return r;
    }

    private PayrollSimulatorService.PayrollResult gross3000(List<PayrollRubrique> rubriques) {
        return simulator.computeFromGross(new BigDecimal("3000"), ps, tunisiaRates(), List.of(), rubriques, "CDI", 22);
    }

    @Test
    @DisplayName("Brut TR = 198 + IRPP sur 198 + CNSS employeur sur 198 + CNSS salarié sur 22")
    void grossUp_breakdownMatchesTheRule() {
        PayrollSimulatorService.PayrollResult r = gross3000(List.of(ticketResto("198", "176")));

        assertThat(r.netGarantiLines()).hasSize(1);
        PayrollSimulatorService.NetGarantiLine tr = r.netGarantiLines().get(0);
        assertThat(tr.net()).isEqualByComparingTo("198");
        assertThat(tr.irppPart()).isEqualByComparingTo("65.3400");
        assertThat(tr.employerCnssPart()).isEqualByComparingTo("32.8086");
        assertThat(tr.employeeCnssPart()).isEqualByComparingTo("2.1296");
        assertThat(tr.gross()).isEqualByComparingTo("298.2782");
    }

    @Test
    @DisplayName("Totaux : brut + brut TR, net + 198 − hausse de CSS, coût chargé + brut TR")
    void grossUp_totals() {
        PayrollSimulatorService.PayrollResult base = gross3000(List.of());
        PayrollSimulatorService.PayrollResult r = gross3000(List.of(ticketResto("198", "176")));

        assertThat(r.gross()).isEqualByComparingTo("3298.2782");
        assertThat(r.taxableBase()).isEqualByComparingTo("2907.6000");
        assertThat(r.irppAmount()).isEqualByComparingTo("600.3633");
        // CSS stays on the whole taxable base: 13.705 instead of 12.715 → net is 0.99 short of +198
        assertThat(r.netInHand()).isEqualByComparingTo(base.netInHand().add(new BigDecimal("197.0100")));
        assertThat(r.netInHand()).isEqualByComparingTo("2358.8717");
        assertThat(r.loadedCost()).isEqualByComparingTo(base.loadedCost().add(new BigDecimal("298.2782")));
        // Base salary charges are not recomputed on the TR gross (no CNSS on the 176 exempt part)
        assertThat(r.employerCharges()).isEqualByComparingTo(base.employerCharges());
        // gross − employee deductions − IRPP = net (employer CNSS (2) is deducted from the TR gross)
        assertThat(r.gross().subtract(r.employeeCharges()).subtract(r.irppAmount()))
                .isEqualByComparingTo(r.netInHand());
    }

    @Test
    @DisplayName("Net → brut : le net visé est celui du salaire, le ticket s'ajoute par-dessus")
    void netToGross_targetsTheSalaryNet_voucherOnTop() {
        PayrollSimulatorService.PayrollResult r = simulator.computeFromNet(new BigDecimal("2161.8617"),
                ps, tunisiaRates(), List.of(), List.of(ticketResto("198", "176")), "CDI", 22, false, 0);

        assertThat(r.convergenceOk()).isTrue();
        // base gross found = 3000 → reported gross = 3000 + 298.2782
        assertThat(r.gross()).isCloseTo(new BigDecimal("3298.2782"), within(new BigDecimal("0.05")));
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("2358.8717"), within(new BigDecimal("0.05")));
    }

    @Test
    @DisplayName("Sans montant exonéré, la CNSS salarié porte sur les 198")
    void noExemptAmount_employeeCnssOnTheWholeNet() {
        PayrollSimulatorService.NetGarantiLine tr = gross3000(List.of(ticketResto("198", null)))
                .netGarantiLines().get(0);
        assertThat(tr.employeeCnssPart()).isEqualByComparingTo("19.1664"); // 198 × 9.68 %
    }

    @Test
    @DisplayName("Rubrique inactive ou réservée à un autre contrat : aucun effet")
    void inactiveOrOtherContract_isIgnored() {
        PayrollSimulatorService.PayrollResult base = gross3000(List.of());

        PayrollRubrique inactive = ticketResto("198", "176");
        inactive.setIsActive(false);
        PayrollRubrique cddOnly = ticketResto("198", "176");
        cddOnly.setContractTypes("CDD");

        PayrollSimulatorService.PayrollResult r = gross3000(List.of(inactive, cddOnly));
        assertThat(r.netGarantiLines()).isEmpty();
        assertThat(r.gross()).isEqualByComparingTo(base.gross());
        assertThat(r.netInHand()).isEqualByComparingTo(base.netInHand());
    }

    @Test
    @DisplayName("Le ticket n'apparaît pas comme une rubrique ordinaire à 0")
    void voucherIsNotEvaluatedAsAnOrdinaryRubrique() {
        PayrollSimulatorService.PayrollResult r = gross3000(List.of(ticketResto("198", "176")));
        assertThat(r.evaluatedRubriques()).isEmpty();
    }
}

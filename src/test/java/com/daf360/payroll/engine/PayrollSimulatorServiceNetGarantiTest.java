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
 * Tunisian meal voucher (« ticket restaurant »), rule read from the ARX payslips:
 * <pre>
 *   Gross TR = smallest G with  G − ΔIRPP(G) − ΔCSS(G) = 198
 *   no CNSS on G · G fully taxable · the 198 (paid in vouchers) withheld from the cash net
 * </pre>
 * Reference case = a real July 2026 payslip (single, CDI): salary gross without voucher
 * 1514.755, CNSS 146.628, cash net 1200. The payroll software's own IRPP differs from the
 * standard monthly barème, so the expected voucher gross (≈ 256.99) is ours, not the payslip's.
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
                // Employer-only charge: never applied to the voucher (no social charge on it).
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

    private static PayrollRubrique ticketResto(String net) {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("TICKETS_RESTO");
        r.setLabelFr("Tickets restaurant");
        r.setNature("AVANTAGE");
        r.setCalcMode(PayrollSimulatorService.CALC_MODE_NET_GARANTI);
        r.setAmount(new BigDecimal(net));
        r.setDirection("CREDIT");
        r.setIsActive(true);
        return r;
    }

    private PayrollSimulatorService.PayrollResult fromGross(String gross, List<PayrollRubrique> rubriques) {
        return simulator.computeFromGross(new BigDecimal(gross), ps, tunisiaRates(), List.of(), rubriques, "CDI", 22);
    }

    private static final BigDecimal CENT = new BigDecimal("0.01");

    private static final PayrollSimulatorService.TaxOptions EXACT = new PayrollSimulatorService.TaxOptions(
            null, null, null, PayrollSimulatorService.GrossUpMethod.EXACT);

    /** Exact « net garanti » gross-up (the employee keeps exactly the net). */
    private PayrollSimulatorService.PayrollResult fromGrossExact(String gross, List<PayrollRubrique> rubriques) {
        return simulator.computeFromGross(new BigDecimal(gross), ps, tunisiaRates(), List.of(), rubriques,
                "CDI", 22, false, 0, EXACT);
    }

    @Test
    @DisplayName("Bulletin de juillet : brut TR ≈ 256,99, pas de CNSS, net à payer inchangé (≈ 1 200)")
    void payslipJuly_grossUpWithoutCnss() {
        PayrollSimulatorService.PayrollResult base = fromGrossExact("1514.755", List.of());
        PayrollSimulatorService.PayrollResult r = fromGrossExact("1514.755", List.of(ticketResto("198")));

        PayrollSimulatorService.NetGarantiLine tr = r.netGarantiLines().get(0);
        assertThat(tr.gross()).isCloseTo(new BigDecimal("256.99"), within(CENT));
        assertThat(r.gross()).isCloseTo(new BigDecimal("1771.745"), within(CENT));
        // employee charges = CNSS on the salary only (payslip: 146.628) + CSS 7.313
        assertThat(r.employeeCharges()).isCloseTo(new BigDecimal("153.941"), within(CENT));
        assertThat(r.taxableBase()).isEqualByComparingTo(base.taxableBase().add(tr.gross()));
        assertThat(r.irppAmount()).isCloseTo(new BigDecimal("219.833"), within(CENT));
        // cash net = payslip's 1200 (before rounding), unchanged by the voucher
        assertThat(base.netInHand()).isCloseTo(new BigDecimal("1199.97"), within(CENT));
        assertThat(r.netInHand()).isCloseTo(base.netInHand(), within(new BigDecimal("0.05")));
    }

    @Test
    @DisplayName("Le brut TR laisse exactement 198 après la hausse d'IRPP et de CSS")
    void grossUp_keepsTheNet() {
        for (String gross : List.of("800", "1514.755", "3000", "9000")) {
            PayrollSimulatorService.NetGarantiLine tr = fromGrossExact(gross, List.of(ticketResto("198")))
                    .netGarantiLines().get(0);
            BigDecimal kept = tr.gross().subtract(tr.irppPart()).subtract(tr.cssPart());
            // the IRPP base is rounded up to the dinar, so the kept net can exceed 198 by a few millimes
            assertThat(kept).as("gross %s", gross)
                    .isGreaterThanOrEqualTo(new BigDecimal("198"))
                    .isLessThan(new BigDecimal("198.05"));
        }
    }

    @Test
    @DisplayName("Totaux : brut + brut TR, 198 en retenue, charges patronales et CNSS inchangées")
    void grossUp_totals() {
        PayrollSimulatorService.PayrollResult base = fromGrossExact("3000", List.of());
        PayrollSimulatorService.PayrollResult r = fromGrossExact("3000", List.of(ticketResto("198")));
        BigDecimal trGross = r.netGarantiLines().get(0).gross();

        assertThat(r.gross()).isEqualByComparingTo(base.gross().add(trGross));
        assertThat(r.employerCharges()).isEqualByComparingTo(base.employerCharges());
        assertThat(r.rubriquesDebit()).isEqualByComparingTo(base.rubriquesDebit().add(new BigDecimal("198")));
        assertThat(r.loadedCost()).isEqualByComparingTo(base.loadedCost().add(trGross));
        assertThat(r.netInHand()).isCloseTo(base.netInHand(), within(new BigDecimal("0.05")));
        // gross − employee charges (CNSS + CSS) − IRPP − retenues = cash net
        assertThat(r.gross().subtract(r.employeeCharges()).subtract(r.irppAmount()).subtract(r.rubriquesDebit()))
                .isCloseTo(r.netInHand(), within(new BigDecimal("0.0002")));
    }

    @Test
    @DisplayName("Net → brut : le net visé est le net à payer, le ticket s'ajoute par-dessus")
    void netToGross_targetsTheCashNet_voucherOnTop() {
        PayrollSimulatorService.PayrollResult r = simulator.computeFromNet(new BigDecimal("1200"),
                ps, tunisiaRates(), List.of(), List.of(ticketResto("198")), "CDI", 22, false, 0, EXACT);

        assertThat(r.convergenceOk()).isTrue();
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("1200"), within(new BigDecimal("0.06")));
        BigDecimal trGross = r.netGarantiLines().get(0).gross();
        // salary gross found ≈ the July payslip's 1514.755
        assertThat(r.gross().subtract(trGross)).isCloseTo(new BigDecimal("1514.755"), within(new BigDecimal("0.1")));
    }

    @Test
    @DisplayName("Rubrique inactive ou réservée à un autre contrat : aucun effet")
    void inactiveOrOtherContract_isIgnored() {
        PayrollSimulatorService.PayrollResult base = fromGross("3000", List.of());

        PayrollRubrique inactive = ticketResto("198");
        inactive.setIsActive(false);
        PayrollRubrique cddOnly = ticketResto("198");
        cddOnly.setContractTypes("CDD");

        PayrollSimulatorService.PayrollResult r = fromGross("3000", List.of(inactive, cddOnly));
        assertThat(r.netGarantiLines()).isEmpty();
        assertThat(r.gross()).isEqualByComparingTo(base.gross());
        assertThat(r.netInHand()).isEqualByComparingTo(base.netInHand());
    }

    @Test
    @DisplayName("Le ticket n'apparaît pas comme une rubrique ordinaire à 0")
    void voucherIsNotEvaluatedAsAnOrdinaryRubrique() {
        PayrollSimulatorService.PayrollResult r = fromGross("3000", List.of(ticketResto("198")));
        assertThat(r.evaluatedRubriques()).isEmpty();
    }

    // ── Période d'imposition (embauche en cours d'année) ──────────────────────────────────

    private PayrollSimulatorService.PayrollResult fromGross(String gross, List<PayrollRubrique> rubriques,
                                                            Integer taxMonths) {
        return simulator.computeFromGross(new BigDecimal(gross), ps, tunisiaRates(), List.of(), rubriques,
                "CDI", 22, false, 0, taxMonths);
    }

    @Test
    @DisplayName("12 mois ou non renseigné : calcul inchangé (année complète)")
    void taxMonths_nullOr12_isTheFullYear() {
        PayrollSimulatorService.PayrollResult def = fromGross("1768.173", List.of(ticketResto("198")));
        assertThat(fromGross("1768.173", List.of(ticketResto("198")), null).netInHand())
                .isEqualByComparingTo(def.netInHand());
        assertThat(fromGross("1768.173", List.of(ticketResto("198")), 12).irppAmount())
                .isEqualByComparingTo(def.irppAmount());
    }

    @Test
    @DisplayName("Bulletin d'août (embauche en juillet = 6 mois) : IRPP, CSS, brut TR et net proches du bulletin")
    void payslipAugust_hiredInJuly_sixMonths() {
        PayrollSimulatorService.PayrollResult year = fromGross("1768.173", List.of(ticketResto("198")), 12);
        PayrollSimulatorService.PayrollResult r = fromGross("1768.173", List.of(ticketResto("198")), 6);
        PayrollSimulatorService.NetGarantiLine tr = r.netGarantiLines().get(0);

        // payslip: TR 225.514 · IRPP 116.730 · CNSS 171.159 + CSS 8.201 · net before rounding 1499.597
        assertThat(r.irppAmount()).isCloseTo(new BigDecimal("116.73"), within(new BigDecimal("6")));
        assertThat(r.employeeCharges()).isCloseTo(new BigDecimal("179.36"), within(new BigDecimal("0.1")));
        assertThat(tr.gross()).isCloseTo(new BigDecimal("225.514"), within(new BigDecimal("15")));
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("1499.597"), within(new BigDecimal("6")));
        assertThat(r.irppAmount()).isLessThan(year.irppAmount());
    }

    @Test
    @DisplayName("Net → brut avec 6 mois : le brut salaire retrouvé est proche du bulletin d'août")
    void netToGross_sixMonths_findsTheAugustGross() {
        PayrollSimulatorService.PayrollResult r = simulator.computeFromNet(new BigDecimal("1500"),
                ps, tunisiaRates(), List.of(), List.of(ticketResto("198")), "CDI", 22, false, 0, 6);
        BigDecimal salaryGross = r.gross().subtract(r.netGarantiLines().get(0).gross());
        assertThat(r.convergenceOk()).isTrue();
        assertThat(salaryGross).isCloseTo(new BigDecimal("1768.173"), within(new BigDecimal("10")));
    }

    // ── Méthode Sage : année projetée (cumul imposable + mois restants) et TR en un passage ──

    private PayrollSimulatorService.PayrollResult fromGrossWith(String gross, List<PayrollRubrique> rubriques,
                                                                PayrollSimulatorService.TaxOptions options) {
        return simulator.computeFromGross(new BigDecimal(gross), ps, tunisiaRates(), List.of(), rubriques,
                "CDI", 22, false, 0, options);
    }

    /** August payslip: imposable of July (hired 20/07) ≈ 0.8 month — what the payslip's IRPP implies. */
    private static final PayrollSimulatorService.TaxOptions AUGUST = new PayrollSimulatorService.TaxOptions(
            null, 8, new BigDecimal("1458.02"), PayrollSimulatorService.GrossUpMethod.SAGE);

    @Test
    @DisplayName("Bulletin d'août (août, cumul juillet 1458,02, TR façon Sage) : reproduit au centime près")
    void payslipAugust_sageMethod_matchesThePayslip() {
        PayrollSimulatorService.PayrollResult r = fromGrossWith("1768.173", List.of(ticketResto("198")), AUGUST);
        PayrollSimulatorService.NetGarantiLine tr = r.netGarantiLines().get(0);

        // payslip: TR 225.514 · imposable 1822.528 · IRPP 116.730 · CNSS 171.159 + CSS 8.201 · net 1499.597
        assertThat(tr.gross()).isCloseTo(new BigDecimal("225.514"), within(new BigDecimal("0.15")));
        assertThat(r.taxableBase()).isCloseTo(new BigDecimal("1822.528"), within(new BigDecimal("0.15")));
        assertThat(r.irppAmount()).isCloseTo(new BigDecimal("116.730"), within(new BigDecimal("0.1")));
        assertThat(r.employeeCharges()).isCloseTo(new BigDecimal("179.360"), within(new BigDecimal("0.02")));
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("1499.597"), within(new BigDecimal("0.1")));
    }

    @Test
    @DisplayName("Sans cumul depuis janvier : le mois de paie seul ne change rien (année complète)")
    void payMonthWithoutYtd_isTheFullYear() {
        PayrollSimulatorService.PayrollResult def = fromGross("1768.173", List.of(ticketResto("198")));
        PayrollSimulatorService.PayrollResult r = fromGrossWith("1768.173", List.of(ticketResto("198")),
                new PayrollSimulatorService.TaxOptions(null, 8, null, null));
        assertThat(r.irppAmount()).isEqualByComparingTo(def.irppAmount());
        assertThat(r.netInHand()).isEqualByComparingTo(def.netInHand());
    }

    @Test
    @DisplayName("Cumul = salaire constant depuis janvier : même IRPP que l'année complète")
    void ytdOfAConstantSalary_isTheFullYear() {
        PayrollSimulatorService.PayrollResult def = fromGross("1768.173", List.of());
        BigDecimal sevenMonths = def.taxableBase().multiply(BigDecimal.valueOf(7));
        PayrollSimulatorService.PayrollResult r = fromGrossWith("1768.173", List.of(),
                new PayrollSimulatorService.TaxOptions(null, 8, sevenMonths, null));
        assertThat(r.irppAmount()).isCloseTo(def.irppAmount(), within(new BigDecimal("0.01")));
    }

    @Test
    @DisplayName("TR façon Sage (un passage) < TR exact ; l'exact laisse 198 au salarié")
    void sageGrossUp_isBelowTheExactOne() {
        PayrollSimulatorService.PayrollResult sage = fromGrossWith("1768.173", List.of(ticketResto("198")), AUGUST);
        PayrollSimulatorService.PayrollResult exact = fromGrossWith("1768.173", List.of(ticketResto("198")),
                new PayrollSimulatorService.TaxOptions(null, 8, new BigDecimal("1458.02"),
                        PayrollSimulatorService.GrossUpMethod.EXACT));
        PayrollSimulatorService.NetGarantiLine s = sage.netGarantiLines().get(0);
        PayrollSimulatorService.NetGarantiLine e = exact.netGarantiLines().get(0);
        assertThat(s.gross()).isLessThan(e.gross());
        BigDecimal kept = e.gross().subtract(e.irppPart()).subtract(e.cssPart());
        assertThat(kept).isCloseTo(new BigDecimal("198"), within(new BigDecimal("0.01")));
    }

    @Test
    @DisplayName("TR façon Sage : le salarié garde un peu moins de 198, le net en espèces baisse de quelques dinars")
    void sageGrossUp_cashNetSlightlyBelow() {
        PayrollSimulatorService.PayrollResult base = fromGrossWith("1768.173", List.of(), AUGUST);
        PayrollSimulatorService.PayrollResult r = fromGrossWith("1768.173", List.of(ticketResto("198")), AUGUST);
        BigDecimal drop = base.netInHand().subtract(r.netInHand());
        assertThat(drop).isPositive().isLessThan(new BigDecimal("6"));
    }

    @Test
    @DisplayName("Net → brut façon Sage (net du bulletin d'août 1499,597) : retrouve le brut salaire 1768,173")
    void netToGross_sage_findsTheAugustGross() {
        PayrollSimulatorService.PayrollResult r = simulator.computeFromNet(new BigDecimal("1499.597"),
                ps, tunisiaRates(), List.of(), List.of(ticketResto("198")), "CDI", 22, false, 0, AUGUST);
        BigDecimal salaryGross = r.gross().subtract(r.netGarantiLines().get(0).gross());
        assertThat(r.convergenceOk()).isTrue();
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("1499.597"), within(new BigDecimal("0.02")));
        assertThat(salaryGross).isCloseTo(new BigDecimal("1768.173"), within(new BigDecimal("0.5")));
    }

    // ── Exemples d'avril 2026 (Sage) : TR exact (choisi explicitement : le défaut est ONE_PASS), jours de TR ──

    @Test
    @DisplayName("Avril, TR complet (célibataire, brut hors TR 9727,961) : TR exact ≈ 333,49, IRPP ≈ 2977,07")
    void april_fullVoucher_exact() {
        PayrollSimulatorService.PayrollResult r = fromGrossExact("9727.961", List.of(ticketResto("198")));
        PayrollSimulatorService.NetGarantiLine tr = r.netGarantiLines().get(0);
        // payslip: TR 333.485 · IRPP 2977.066 · CSS 44.766 · net before loans 5899.95
        assertThat(tr.net()).isEqualByComparingTo("198");
        assertThat(tr.gross()).isCloseTo(new BigDecimal("333.485"), within(new BigDecimal("1")));
        assertThat(r.irppAmount()).isCloseTo(new BigDecimal("2977.066"), within(new BigDecimal("0.5")));
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("5899.95"), within(new BigDecimal("0.6")));
    }

    @Test
    @DisplayName("Avril, 20 jours de TR (brut hors TR 5591,85) : net TR 180, brut TR ≈ 292,68, 198 retenus")
    void april_twentyVoucherDays() {
        PayrollSimulatorService.TaxOptions days20 = new PayrollSimulatorService.TaxOptions(null, null, null,
                PayrollSimulatorService.GrossUpMethod.EXACT, 20);
        PayrollSimulatorService.PayrollResult full = fromGrossExact("5591.85", List.of(ticketResto("198")));
        PayrollSimulatorService.PayrollResult r = fromGrossWith("5591.85", List.of(ticketResto("198")), days20);
        PayrollSimulatorService.NetGarantiLine tr = r.netGarantiLines().get(0);
        assertThat(tr.net()).isEqualByComparingTo("180");
        assertThat(tr.gross()).isCloseTo(new BigDecimal("292.677"), within(new BigDecimal("0.1")));
        // the full 198 is still withheld: the cash net is 18 below the full-voucher month
        assertThat(r.rubriquesDebit()).isEqualByComparingTo(full.rubriquesDebit());
        assertThat(full.netInHand().subtract(r.netInHand())).isCloseTo(new BigDecimal("18"), within(new BigDecimal("0.05")));
    }

    @Test
    @DisplayName("Net → brut avec 20 jours de TR : retrouve le net demandé")
    void netToGross_twentyVoucherDays() {
        PayrollSimulatorService.TaxOptions days20 = new PayrollSimulatorService.TaxOptions(null, null, null,
                PayrollSimulatorService.GrossUpMethod.EXACT, 20);
        PayrollSimulatorService.PayrollResult r = simulator.computeFromNet(new BigDecimal("3644.48"),
                ps, tunisiaRates(), List.of(), List.of(ticketResto("198")), "CDI", 22, false, 0, days20);
        assertThat(r.convergenceOk()).isTrue();
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("3644.48"), within(new BigDecimal("0.02")));
    }
}

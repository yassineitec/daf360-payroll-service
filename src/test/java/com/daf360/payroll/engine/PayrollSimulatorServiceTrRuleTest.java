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

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Meal voucher (TR) rule settings: face value per day, CNSS on the excess above 8 DT/day (NONE / MONTHLY /
 * ACCRUED_YEAR_END), gross-up method (ONE_PASS default / EXACT) and the « cumul annuel » tax base.
 *
 * <p>Reference = a Sage payslip used as a test vector (Tunisia, single, no child, August, 22 days):
 * salary gross 1768.173 → TR 225.514 · brut 1993.687 · CNSS 171.159 · imposable 1822.528 · IRPP 116.730 ·
 * CSS 8.201 · total cotisations 296.090 · net before rounding 1499.597.
 */
class PayrollSimulatorServiceTrRuleTest {

    private final PayrollSimulatorService simulator = new PayrollSimulatorService(
            new IrppCalculatorService(new ObjectMapper()),
            new ConvergenceEngine(),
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

    private static final BigDecimal SALARY = new BigDecimal("1768.173");
    private static final BigDecimal AUGUST_YTD = new BigDecimal("1458.02");
    private static final BigDecimal HALF = new BigDecimal("0.5");

    /** null method = ONE_PASS: these vectors pin the one-pass / exact methods (the default is now NET_CONTRACTUEL). */
    private static TaxOptions options(Integer payMonth, BigDecimal ytd, GrossUpMethod method, TrRule rule) {
        return new TaxOptions(null, payMonth, ytd, method != null ? method : GrossUpMethod.ONE_PASS, null, rule);
    }

    private PayrollResult gross(BigDecimal salary, boolean withTr, TaxOptions o) {
        return simulator.computeFromGross(salary, tunisia(), rates(), List.of(),
                withTr ? List.of(tr()) : List.of(), "CDI", 22, false, 0, o);
    }

    /** Payslip lines derived from a result. */
    record Slip(BigDecimal trGain, BigDecimal brut, BigDecimal cnss, BigDecimal imposable, BigDecimal irpp,
                BigDecimal css, BigDecimal cotisations, BigDecimal net) {
        static Slip of(PayrollResult r) {
            BigDecimal trGain = r.netGarantiLines().isEmpty() ? BigDecimal.ZERO : r.netGarantiLines().get(0).gross();
            BigDecimal cnss = r.gross().subtract(r.taxableBase());           // brut − imposable = CNSS (employee)
            BigDecimal css = r.employeeCharges().subtract(cnss);
            BigDecimal cotisations = r.employeeCharges().add(r.irppAmount());
            return new Slip(trGain, r.gross(), cnss, r.taxableBase(), r.irppAmount(), css, cotisations, r.netInHand());
        }

        BigDecimal[] values() {
            return new BigDecimal[]{trGain, brut, cnss, imposable, irpp, css, cotisations, net};
        }
    }

    private static final String[] LINES = {"TR gain (600)", "Total brut", "CNSS", "Imposable", "IRPP", "CSS",
            "Total cotisations", "Net avant arrondi"};
    private static final Slip SAGE = new Slip(new BigDecimal("225.514"), new BigDecimal("1993.687"),
            new BigDecimal("171.159"), new BigDecimal("1822.528"), new BigDecimal("116.730"), new BigDecimal("8.201"),
            new BigDecimal("296.090"), new BigDecimal("1499.597"));

    private static String fmt(BigDecimal v) {
        return v.setScale(3, RoundingMode.HALF_UP).toPlainString();
    }

    private static void print(String title, Slip s) {
        StringBuilder b = new StringBuilder("TRTABLE|" + title);
        BigDecimal[] v = s.values(), ref = SAGE.values();
        for (int i = 0; i < v.length; i++) b.append('|').append(fmt(v[i])).append(" (").append(fmt(v[i].subtract(ref[i]))).append(')');
        System.out.println(b);
    }

    // ── 1. Sample vector: ONE_PASS + cumul annuel reproduces the Sage slip within 0.5 DT ────────────────

    @Test
    @DisplayName("Bulletin Sage d'août : ONE_PASS + cumul annuel (août, 1458,02) → chaque ligne à 0,5 DT près")
    void sageSlip_onePass_cumulative_withinHalfDinar() {
        PayrollResult r = gross(SALARY, true, options(8, AUGUST_YTD, null, null));   // ONE_PASS is the default
        Slip s = Slip.of(r);
        print("ONE_PASS + cumul (défaut ACCRUED_YEAR_END)", s);
        BigDecimal[] v = s.values(), ref = SAGE.values();
        for (int i = 0; i < v.length; i++) {
            assertThat(v[i]).as(LINES[i]).isCloseTo(ref[i], within(HALF));
        }
    }

    @Test
    @DisplayName("Comparaison (non vérifiée) : EXACT + cumul, ONE_PASS ×12, EXACT ×12, et les 3 modes CNSS")
    void sageSlip_otherMethods_reported() {
        print("EXACT + cumul", Slip.of(gross(SALARY, true, options(8, AUGUST_YTD, GrossUpMethod.EXACT, null))));
        print("ONE_PASS x12", Slip.of(gross(SALARY, true, options(null, null, GrossUpMethod.ONE_PASS, null))));
        print("EXACT x12", Slip.of(gross(SALARY, true, options(null, null, GrossUpMethod.EXACT, null))));
        for (TrCnssExcessMode m : TrCnssExcessMode.values()) {
            PayrollResult r = gross(SALARY, true, options(8, AUGUST_YTD, null, TrRule.ofMode(m)));
            print("ONE_PASS + cumul, " + m, Slip.of(r));
            System.out.println("TRCNSS|" + m + "|" + r.trCnssExcess());
        }
        PayrollResult me = gross(SALARY, true, options(8, AUGUST_YTD, GrossUpMethod.EXACT, TrRule.ofMode(TrCnssExcessMode.MONTHLY)));
        print("EXACT + cumul, MONTHLY", Slip.of(me));
    }

    // ── 2. Calibration of the year-to-date imposable ─────────────────────────────────────────────

    @Test
    @DisplayName("Calibrage : cumul imposable qui reproduit IRPP 116,730 et TR 225,514 (rapporté)")
    void calibrateYtd() {
        BigDecimal bestIrppYtd = null, bestTrYtd = null, bestBothYtd = null;
        BigDecimal bestIrpp = null, bestTr = null, bestBoth = null;
        // coarse 1 DT steps, then 0.01 around each best
        for (int pass = 0; pass < 2; pass++) {
            List<BigDecimal> grid = new ArrayList<>();
            if (pass == 0) {
                for (int y = 0; y <= 8000; y++) grid.add(BigDecimal.valueOf(y));
            } else {
                for (BigDecimal c : new BigDecimal[]{bestIrppYtd, bestTrYtd, bestBothYtd}) {
                    for (int k = -150; k <= 150; k++) {
                        BigDecimal y = c.add(new BigDecimal("0.01").multiply(BigDecimal.valueOf(k)));
                        if (y.signum() >= 0) grid.add(y);
                    }
                }
            }
            for (BigDecimal y : grid) {
                PayrollResult r = gross(SALARY, true, options(8, y, null, null));
                BigDecimal dIrpp = r.irppAmount().subtract(SAGE.irpp()).abs();
                BigDecimal dTr = r.netGarantiLines().get(0).gross().subtract(SAGE.trGain()).abs();
                BigDecimal both = dIrpp.max(dTr);
                if (bestIrpp == null || dIrpp.compareTo(bestIrpp) < 0) { bestIrpp = dIrpp; bestIrppYtd = y; }
                if (bestTr == null || dTr.compareTo(bestTr) < 0) { bestTr = dTr; bestTrYtd = y; }
                if (bestBoth == null || both.compareTo(bestBoth) < 0) { bestBoth = both; bestBothYtd = y; }
            }
        }
        System.out.println("TRCALIB|bestIrpp|" + bestIrppYtd + "|" + bestIrpp);
        System.out.println("TRCALIB|bestTr|" + bestTrYtd + "|" + bestTr);
        System.out.println("TRCALIB|bestBoth|" + bestBothYtd + "|" + bestBoth);
        for (BigDecimal y : new BigDecimal[]{bestIrppYtd, bestTrYtd, bestBothYtd}) {
            print("calib ytd=" + y, Slip.of(gross(SALARY, true, options(8, y, null, null))));
        }
        assertThat(bestBoth).isLessThan(HALF);
    }

    // ── 3. CNSS on the excess above 8 DT/day ──────────────────────────────────────────────────

    @Test
    @DisplayName("ACCRUED_YEAR_END : bulletin identique à NONE, CNSS TR du mois rapportée = 22 × 9,68 % = 2,13")
    void accrued_slipUnchanged_monthAccrualReported() {
        TaxOptions none = options(8, AUGUST_YTD, null, TrRule.ofMode(TrCnssExcessMode.NONE));
        TaxOptions accrued = options(8, AUGUST_YTD, null, TrRule.ofMode(TrCnssExcessMode.ACCRUED_YEAR_END));
        PayrollResult n = gross(SALARY, true, none);
        PayrollResult a = gross(SALARY, true, accrued);
        PayrollResult def = gross(SALARY, true, options(8, AUGUST_YTD, null, null));

        assertSameSlip(a, n);
        assertSameSlip(def, n);
        assertThat(n.trCnssExcess()).isNull();

        PayrollSimulatorService.TrCnssExcess x = a.trCnssExcess();
        assertThat(x.mode()).isEqualTo(TrCnssExcessMode.ACCRUED_YEAR_END);
        assertThat(def.trCnssExcess()).isEqualTo(x);
        assertThat(x.excessBase()).isEqualByComparingTo("22");
        assertThat(x.employee()).isCloseTo(new BigDecimal("2.13"), within(new BigDecimal("0.005")));
        assertThat(x.employee()).isEqualByComparingTo("2.1296");               // 22 × 9.68 %
        assertThat(x.employer()).isEqualByComparingTo("3.8654");               // 22 × (16.57 % + AT 1 %)
        assertThat(x.accruedEmployeeYtd()).isEqualByComparingTo(x.employee());
        assertThat(x.accruedEmployerYtd()).isEqualByComparingTo(x.employer());
        assertThat(x.settledEmployee()).isZero();
        assertThat(x.cnssBase()).isEqualByComparingTo(SALARY);
        assertThat(a.netGarantiLines().get(0).cnssApplied()).isFalse();
    }

    @Test
    @DisplayName("MONTHLY : CNSS = (1768,173 + 22) × 9,68 %, brut TR = H + CNSS du dépassement, net cohérent")
    void monthly_cnssOnExcess_grossUpCoversIt() {
        TaxOptions none = options(8, AUGUST_YTD, null, TrRule.ofMode(TrCnssExcessMode.NONE));
        TaxOptions monthly = options(8, AUGUST_YTD, null, TrRule.ofMode(TrCnssExcessMode.MONTHLY));
        PayrollResult n = gross(SALARY, true, none);
        PayrollResult m = gross(SALARY, true, monthly);
        Slip sm = Slip.of(m), sn = Slip.of(n);
        PayrollSimulatorService.NetGarantiLine line = m.netGarantiLines().get(0);

        BigDecimal expectedCnss = SALARY.add(new BigDecimal("22")).multiply(new BigDecimal("0.0968"));
        assertThat(sm.cnss()).isCloseTo(expectedCnss, within(new BigDecimal("0.001")));
        assertThat(m.trCnssExcess().cnssBase()).isEqualByComparingTo(SALARY.add(new BigDecimal("22")));
        assertThat(line.cnssApplied()).isTrue();
        // G = H + C_ee, with H = the NONE gross (same taxable base, same taxes)
        assertThat(line.gross()).isEqualByComparingTo(sn.trGain().add(line.cnssExcessEmployee()));
        assertThat(sm.imposable()).isEqualByComparingTo(sn.imposable());
        assertThat(sm.irpp()).isEqualByComparingTo(sn.irpp());
        // ONE_PASS: the employee keeps what it kept without the CNSS → same cash net
        assertThat(sm.net()).isCloseTo(sn.net(), within(new BigDecimal("0.0002")));
        // payslip identity: brut − cotisations − retenues = net
        assertThat(m.gross().subtract(m.employeeCharges()).subtract(m.irppAmount()).subtract(m.rubriquesDebit()))
                .isCloseTo(m.netInHand(), within(new BigDecimal("0.0002")));
        // employer share on the payslip
        assertThat(m.employerCharges().subtract(n.employerCharges())).isEqualByComparingTo("3.8654");
        assertThat(m.loadedCost().subtract(n.loadedCost()))
                .isEqualByComparingTo(line.cnssExcessEmployee().add(new BigDecimal("3.8654")));
    }

    @Test
    @DisplayName("MONTHLY + EXACT : le salarié garde exactement 198, net à payer inchangé ; net → brut retrouve le salaire")
    void monthly_exact_keepsTheNet_andNetToGross() {
        TaxOptions monthlyExact = options(null, null, GrossUpMethod.EXACT, TrRule.ofMode(TrCnssExcessMode.MONTHLY));
        PayrollResult base = gross(SALARY, false, monthlyExact);
        PayrollResult m = gross(SALARY, true, monthlyExact);
        PayrollSimulatorService.NetGarantiLine line = m.netGarantiLines().get(0);
        BigDecimal kept = line.gross().subtract(line.cnssExcessEmployee()).subtract(line.irppPart()).subtract(line.cssPart());
        assertThat(kept).isGreaterThanOrEqualTo(new BigDecimal("198")).isLessThan(new BigDecimal("198.05"));
        assertThat(m.netInHand()).isCloseTo(base.netInHand(), within(new BigDecimal("0.05")));

        PayrollResult back = simulator.computeFromNet(m.netInHand(), tunisia(), rates(), List.of(), List.of(tr()),
                "CDI", 22, false, 0, monthlyExact);
        assertThat(back.convergenceOk()).isTrue();
        assertThat(back.gross().subtract(back.netGarantiLines().get(0).gross())).isCloseTo(SALARY, within(HALF));
    }

    @Test
    @DisplayName("NONE : identique au comportement d'avant, aucune régularisation")
    void none_isThePreChangeBehaviour() {
        PayrollResult r = gross(SALARY, true, options(8, AUGUST_YTD, GrossUpMethod.ONE_PASS, TrRule.ofMode(TrCnssExcessMode.NONE)));
        assertThat(r.trCnssExcess()).isNull();
        assertThat(r.netGarantiLines().get(0).cnssExcessBase()).isZero();
        assertThat(r.netGarantiLines().get(0).cnssExcessEmployee()).isZero();
    }

    @Test
    @DisplayName("Cumul sur l'année (ACCRUED_YEAR_END) : la régularisation cumulée = somme des mois")
    void accrued_yearAccumulation() {
        BigDecimal priorEe = BigDecimal.ZERO, priorEr = BigDecimal.ZERO, sumEe = BigDecimal.ZERO, sumEr = BigDecimal.ZERO;
        BigDecimal ytdTaxable = BigDecimal.ZERO;
        for (int month = 1; month <= 12; month++) {
            TrRule rule = new TrRule(null, null, null, null, priorEe, priorEr);
            PayrollResult r = gross(SALARY, true, options(month, ytdTaxable, null, rule));
            PayrollSimulatorService.TrCnssExcess x = r.trCnssExcess();
            sumEe = sumEe.add(x.employee());
            sumEr = sumEr.add(x.employer());
            assertThat(x.accruedEmployeeYtd()).as("month %d", month).isEqualByComparingTo(sumEe);
            assertThat(x.accruedEmployerYtd()).as("month %d", month).isEqualByComparingTo(sumEr);
            assertThat(x.settledEmployee()).isZero();
            priorEe = x.accruedEmployeeYtd();
            priorEr = x.accruedEmployerYtd();
            ytdTaxable = ytdTaxable.add(r.taxableBase());
        }
        assertThat(sumEe).isEqualByComparingTo(new BigDecimal("2.1296").multiply(BigDecimal.valueOf(12)));
    }

    @Test
    @DisplayName("settleTrCnssInDecember : en décembre seulement, le cumul salarié s'ajoute à la CNSS (net à payer)")
    void accrued_settledInDecember() {
        BigDecimal prior = new BigDecimal("23.4256");                         // 11 months × 2.1296
        TrRule settle = new TrRule(null, null, null, true, prior, new BigDecimal("42.5194"));
        TrRule keep = new TrRule(null, null, null, null, prior, new BigDecimal("42.5194"));
        PayrollResult dec = gross(SALARY, true, options(12, new BigDecimal("20000"), null, settle));
        PayrollResult decKept = gross(SALARY, true, options(12, new BigDecimal("20000"), null, keep));
        BigDecimal ytd = prior.add(new BigDecimal("2.1296"));
        assertThat(dec.trCnssExcess().settledEmployee()).isEqualByComparingTo(ytd);
        assertThat(decKept.netInHand().subtract(dec.netInHand())).isEqualByComparingTo(ytd);
        assertThat(dec.employeeCharges().subtract(decKept.employeeCharges())).isEqualByComparingTo(ytd);
        assertThat(dec.irppAmount()).isEqualByComparingTo(decKept.irppAmount());

        PayrollResult nov = gross(SALARY, true, options(11, new BigDecimal("18000"), null, settle));
        PayrollResult novKept = gross(SALARY, true, options(11, new BigDecimal("18000"), null, keep));
        assertThat(nov.trCnssExcess().settledEmployee()).isZero();
        assertThat(nov.netInHand()).isEqualByComparingTo(novKept.netInHand());

        // net → gross in December with the settlement: the target cash net is reached
        PayrollResult back = simulator.computeFromNet(dec.netInHand(), tunisia(), rates(), List.of(), List.of(tr()),
                "CDI", 22, false, 0, options(12, new BigDecimal("20000"), GrossUpMethod.EXACT, settle));
        assertThat(back.netInHand()).isCloseTo(dec.netInHand(), within(new BigDecimal("0.02")));
    }

    // ── 4. Face value per day ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Valeur faciale : 9 explicite = défaut (198/22) ; 10 DT × 22 jours → net 220, dépassement 44")
    void faceValue() {
        TaxOptions def = options(8, AUGUST_YTD, null, null);
        TaxOptions nine = options(8, AUGUST_YTD, null, new TrRule(new BigDecimal("9"), null, null, null, null, null));
        PayrollResult d = gross(SALARY, true, def);
        PayrollResult n = gross(SALARY, true, nine);
        assertSameSlip(n, d);
        assertThat(n.trCnssExcess()).isEqualTo(d.trCnssExcess());

        PayrollResult ten = gross(SALARY, true,
                options(8, AUGUST_YTD, null, new TrRule(new BigDecimal("10"), null, null, null, null, null)));
        assertThat(ten.netGarantiLines().get(0).net()).isEqualByComparingTo("220");
        assertThat(ten.trCnssExcess().excessBase()).isEqualByComparingTo("44");

        PayrollResult days20 = gross(SALARY, true, new TaxOptions(null, 8, AUGUST_YTD, GrossUpMethod.ONE_PASS, 20, null));
        assertThat(days20.netGarantiLines().get(0).net()).isEqualByComparingTo("180");
        assertThat(days20.trCnssExcess().excessBase()).isEqualByComparingTo("20");

        PayrollResult exempt9 = gross(SALARY, true,
                options(8, AUGUST_YTD, null, new TrRule(null, new BigDecimal("9"), null, null, null, null)));
        assertThat(exempt9.trCnssExcess().excessBase()).isZero();
        assertThat(exempt9.trCnssExcess().employee()).isZero();
    }

    // ── 5. Cumulative tax base in net → gross; x12 when absent ───────────────────────────────

    @Test
    @DisplayName("Net → brut avec cumul annuel (net 1499,597) : retrouve le brut salaire 1768,173")
    void netToGross_cumulative() {
        PayrollResult r = simulator.computeFromNet(SAGE.net(), tunisia(), rates(), List.of(), List.of(tr()),
                "CDI", 22, false, 0, options(8, AUGUST_YTD, null, null));
        assertThat(r.convergenceOk()).isTrue();
        assertThat(r.netInHand()).isCloseTo(SAGE.net(), within(new BigDecimal("0.02")));
        assertThat(r.gross().subtract(r.netGarantiLines().get(0).gross())).isCloseTo(SALARY, within(HALF));
    }

    @Test
    @DisplayName("Sans mois de paie ni cumul (cohorte / what-if) : projection ×12 inchangée")
    void noCumulativeInputs_isTwelveMonths() {
        PayrollResult legacy = simulator.computeFromGross(SALARY, tunisia(), rates(), List.of(), List.of(tr()), "CDI", 22);
        PayrollResult twelve = gross(SALARY, true, new TaxOptions(null, null, null, null, null, null));
        PayrollResult monthOnly = gross(SALARY, true, new TaxOptions(null, 8, null, null, null, null));
        assertSameSlip(legacy, twelve);
        assertSameSlip(monthOnly, twelve);
    }

    // ── 6. Regression: results captured before the change ───────────────────────────────────

    /**
     * Every vector captured before this change (5 salaries × 7 option sets × with/without TR × single/married
     * 2 children, from gross; 3 nets × 7 × with/without TR, from net) gives the same payslip with the old
     * gross-up method stated explicitly (old default = EXACT; SAGE = ONE_PASS), in mode NONE and in the
     * default ACCRUED_YEAR_END. Without a voucher, the all-default options give the same results too.
     */
    @Test
    @DisplayName("Non-régression : 182 résultats d'avant identiques (NONE et défaut ACCRUED_YEAR_END)")
    void regression_resultsBeforeTheChange() throws Exception {
        int checked = 0;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                getClass().getResourceAsStream("/engine/tr-rule-golden-before.csv")), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.split("\\|");
                boolean fromGross = f[0].equals("G");
                BigDecimal amount = new BigDecimal(f[1]);
                boolean withTr = Boolean.parseBoolean(f[3]);
                boolean family = Boolean.parseBoolean(f[4]);
                for (TrCnssExcessMode mode : new TrCnssExcessMode[]{TrCnssExcessMode.NONE, null}) {
                    TaxOptions o = beforeOptions(f[2], TrRule.ofMode(mode));
                    PayrollResult r = fromGross
                            ? simulator.computeFromGross(amount, tunisia(), rates(), List.of(), withTr ? List.of(tr()) : List.of(),
                                    "CDI", 22, family, family ? 2 : 0, o)
                            : simulator.computeFromNet(amount, tunisia(), rates(), List.of(), withTr ? List.of(tr()) : List.of(),
                                    "CDI", 22, family, family ? 2 : 0, o);
                    assertGolden(line, r, f);
                    if (mode == TrCnssExcessMode.NONE) assertThat(r.trCnssExcess()).as(line).isNull();
                    checked++;
                }
                if (!withTr && f[2].startsWith("EXACT12")) {   // all-default options, no voucher
                    PayrollResult r = fromGross
                            ? simulator.computeFromGross(amount, tunisia(), rates(), List.of(), List.of(), "CDI", 22,
                                    family, family ? 2 : 0, TaxOptions.DEFAULT)
                            : simulator.computeFromNet(amount, tunisia(), rates(), List.of(), List.of(), "CDI", 22,
                                    family, family ? 2 : 0, TaxOptions.DEFAULT);
                    assertGolden(line, r, f);
                    checked++;
                }
            }
        }
        assertThat(checked).isGreaterThan(360);
    }

    private static TaxOptions beforeOptions(String code, TrRule rule) {
        BigDecimal aug = new BigDecimal("1458.02");
        return switch (code) {
            case "EXACT12" -> new TaxOptions(null, null, null, GrossUpMethod.EXACT, null, rule);
            case "SAGE12" -> new TaxOptions(null, null, null, GrossUpMethod.SAGE, null, rule);
            case "EXACT6" -> new TaxOptions(6, null, null, GrossUpMethod.EXACT, null, rule);
            case "AUGEXACT" -> new TaxOptions(null, 8, aug, GrossUpMethod.EXACT, null, rule);
            case "AUGSAGE" -> new TaxOptions(null, 8, aug, GrossUpMethod.ONE_PASS, null, rule);
            case "EXACTD20" -> new TaxOptions(null, null, null, GrossUpMethod.EXACT, 20, rule);
            case "SAGED20" -> new TaxOptions(null, null, null, GrossUpMethod.SAGE, 20, rule);
            default -> throw new IllegalArgumentException(code);
        };
    }

    private static void assertGolden(String line, PayrollResult r, String[] f) {
        BigDecimal[] actual = {r.netInHand(), r.taxableBase(), r.gross(), r.loadedCost(), r.irppAmount(),
                r.employeeCharges(), r.employerCharges(), r.rubriquesDebit(),
                r.netGarantiLines().isEmpty() ? BigDecimal.ZERO : r.netGarantiLines().get(0).gross()};
        for (int i = 0; i < actual.length; i++) {
            assertThat(actual[i]).as("%s field %d", line, i).isEqualByComparingTo(new BigDecimal(f[5 + i]));
        }
    }

    private static void assertSameSlip(PayrollResult a, PayrollResult b) {
        assertThat(a.netInHand()).isEqualByComparingTo(b.netInHand());
        assertThat(a.taxableBase()).isEqualByComparingTo(b.taxableBase());
        assertThat(a.gross()).isEqualByComparingTo(b.gross());
        assertThat(a.loadedCost()).isEqualByComparingTo(b.loadedCost());
        assertThat(a.irppAmount()).isEqualByComparingTo(b.irppAmount());
        assertThat(a.employeeCharges()).isEqualByComparingTo(b.employeeCharges());
        assertThat(a.employerCharges()).isEqualByComparingTo(b.employerCharges());
        assertThat(a.rubriquesDebit()).isEqualByComparingTo(b.rubriquesDebit());
    }

    // ── 7. Setting values ────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Valeurs des réglages : ONE_PASS par défaut, SAGE = ONE_PASS, mode inconnu = défaut")
    void settingValues() {
        assertThat(GrossUpMethod.parse(null)).isNull();
        assertThat(GrossUpMethod.parse("exact")).isEqualTo(GrossUpMethod.EXACT);
        assertThat(GrossUpMethod.parse("ONE_PASS")).isEqualTo(GrossUpMethod.ONE_PASS);
        assertThat(GrossUpMethod.parse("SAGE")).isEqualTo(GrossUpMethod.ONE_PASS);
        assertThat(TaxOptions.DEFAULT.exactGrossUp()).isFalse();
        assertThat(TaxOptions.DEFAULT.balanceToContractNet()).isTrue();
        assertThat(GrossUpMethod.parse("net_contractuel")).isEqualTo(GrossUpMethod.NET_CONTRACTUEL);
        assertThat(TrCnssExcessMode.parse("monthly")).isEqualTo(TrCnssExcessMode.MONTHLY);
        assertThat(TrCnssExcessMode.parse("other")).isNull();
        assertThat(TrRule.DEFAULT.mode()).isEqualTo(TrCnssExcessMode.ACCRUED_YEAR_END);
        assertThat(TrRule.DEFAULT.exemptPerDay()).isEqualByComparingTo("8");
    }
}

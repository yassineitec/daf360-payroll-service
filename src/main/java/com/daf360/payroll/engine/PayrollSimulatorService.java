package com.daf360.payroll.engine;

import com.daf360.payroll.engine.formula.AssemblyExpression;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.daf360.payroll.engine.formula.AssemblyFormulas;
import com.daf360.payroll.engine.formula.TrFormulas;
import com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Orchestrates the 5-strata payroll calculation:
 *   Net in hand → Net taxable → Base imposable → Brut → Coût chargé
 *
 * Two entry points:
 *   computeFromGross  — straightforward top-down for verification / budgeting
 *   computeFromNet    — uses ConvergenceEngine to invert gross→net, then top-down
 *
 * <h3>Computation engine</h3>
 * All social charge lines and payroll rubriques are evaluated by {@link TopologicalEvaluator},
 * which resolves them in topological dependency order and supports:
 * <ul>
 *   <li>Charge formulas that reference BRUT or results of prior charge lines</li>
 *   <li>Rubrique formulas that reference BRUT, any charge result, the aggregate
 *       CHARGES_EE/CHARGES_ER, and results of prior rubriques</li>
 *   <li>Automatic cycle detection — throws {@link CyclicDependencyException} if a
 *       dependency loop is present</li>
 * </ul>
 *
 * <h3>Backward compatibility</h3>
 * Existing rate-based charges (no formula set) and all legacy BenefitCatalogue rows
 * continue to work unchanged.
 *
 * <h3>« Net garanti » pay items (calc mode {@value #CALC_MODE_NET_GARANTI}) — the Tunisian meal voucher (TR)</h3>
 * A fixed NET the employee receives in vouchers, grossed up on top of the salary (« TICKETS RESTAURANTS »
 * lines 600 / 800 of the Sage payslips). Rule, all settings in {@link TrRule} / {@link TaxOptions}:
 * <pre>
 *   face value / day  = TrRule.faceValuePerDay, default configured amount / {@value #FULL_VOUCHER_DAYS} (198 / 22 = 9)
 *   net TR            = voucher days × face value            (default days = {@value #FULL_VOUCHER_DAYS})
 *   withheld          = the configured amount (« AVANCE TR »), deducted at the end of the payslip
 *   TR gross G        = gross-up of the net, subject to IRPP and CSS:
 *     NET_CONTRACTUEL (default): Sage balancing — G brings the cash net to pay to the contractual net
 *     ONE_PASS          : G = net + ΔIRPP(net) + ΔCSS(net)    — no tax on the tax, as on the Sage slip
 *     EXACT             : smallest G with G − ΔIRPP(G) − ΔCSS(G) = net (the employee keeps exactly the net)
 * </pre>
 * <b>CNSS on the TR excess</b> (legal rule: the part of the voucher above {@code cnssExemptPerDay}, 8 DT/day,
 * is subject to CNSS). Excess base E = days × max(0, face value − cnssExemptPerDay) (22 × 1 = 22). Its CNSS
 * is the increase of every ordinary (salary-based) social charge when E is added to the social base:
 * C_ee = ΔchargesEE(E), C_er = ΔchargesER(E) (Tunisia: 9.68 % / 16.57 % + AT 1 %). {@link TrCnssExcessMode}:
 * <ul>
 *   <li>{@code NONE}: nothing applied, nothing reported — the behaviour before this setting existed.</li>
 *   <li>{@code ACCRUED_YEAR_END} (default): the payslip is identical to NONE (the Sage slip: CNSS base =
 *       salary only); C_ee / C_er of the month and the year-to-date totals are only reported
 *       ({@link TrCnssExcess}, « CNSS TR à régulariser »). With {@code settleTrCnssInDecember} and pay month
 *       12, the year-to-date employee share is added to the December CNSS deduction (cash net only: the
 *       IRPP and CSS of December are not recomputed).</li>
 *   <li>{@code MONTHLY}: C_ee is deducted on each payslip (CNSS base = salary + E) and C_er added to the
 *       employer charges. The gross-up covers it: with H the taxable part found by the gross-up method
 *       above (taxes on H), G = H + C_ee, so G − C_ee − ΔIRPP(H) − ΔCSS(H) = H − tax(H) (EXACT: = net).
 *       Taxable base += G − C_ee = H (the CNSS is deductible).</li>
 * </ul>
 * The IRPP tax period ({@link TaxOptions#payMonth()} + {@link TaxOptions#priorTaxableYtd()} = « cumul
 * annuel », else × {@code taxMonths}, else × 12) applies to the TR gross-up as to the salary.
 * A net→gross simulation targets the cash net.
 */
@Service
public class PayrollSimulatorService {

    /** Pay item calc mode: a guaranteed net grossed up on top of the salary (meal voucher). */
    public static final String CALC_MODE_NET_GARANTI = "NET_GARANTI";

    private static final int SCALE = 4;
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);
    private static final Integer FULL_YEAR = 12;
    /** Voucher days of a full month: the configured net (198) is earned for this many days. */
    public static final int FULL_VOUCHER_DAYS = 22;

    /** Months of the tax year paid: null/out of range → 12 (full year). */
    private static BigDecimal months(Integer taxMonths) {
        return taxMonths == null || taxMonths < 1 || taxMonths > 12 ? TWELVE : BigDecimal.valueOf(taxMonths);
    }

    /**
     * How the meal voucher (« net garanti ») gross is computed ({@code trGrossMethod}).
     * <ul>
     *   <li>{@code NET_CONTRACTUEL} (default): Sage balancing — the gross that brings the cash net to pay to the
     *       contractual net (see {@link #NET_CONTRACTUEL}).</li>
     *   <li>{@code ONE_PASS}: gross = net + the IRPP and CSS due on the net, the tax on that tax
     *       is not grossed up — the Sage payslip of August 2026 (TR 225.514).</li>
     *   <li>{@code EXACT}: smallest gross that leaves exactly the net after IRPP and CSS — the April 2026
     *       Sage payslips (TR 333.485).</li>
     *   <li>{@code SAGE}: former name of {@code ONE_PASS}, kept for existing callers.</li>
     * </ul>
     */
    public enum GrossUpMethod {
        /**
         * Default — the Sage rule read from the 2026 payroll journal: the meal voucher gross is the amount that
         * brings the cash net to pay to the contractual net N (just under it, then rounded up to the dinar).
         * Found like Sage, by bisection on [0, N], stopping when 0 ≤ N − cash net &lt; 1.
         */
        NET_CONTRACTUEL,
        ONE_PASS, EXACT,
        /** @deprecated same as {@link #ONE_PASS}. */
        @Deprecated SAGE;

        /** "EXACT" → EXACT; "ONE_PASS" / "SAGE" → ONE_PASS; null, blank or unknown → null (= the default). */
        public static GrossUpMethod parse(String value) {
            if (value == null || value.isBlank()) return null;
            String v = value.trim().toUpperCase(java.util.Locale.ROOT);
            if (v.equals("EXACT")) return EXACT;
            if (v.equals("NET_CONTRACTUEL")) return NET_CONTRACTUEL;
            if (v.equals("ONE_PASS") || v.equals("SAGE")) return ONE_PASS;
            return null;
        }
    }

    /** What is done with the CNSS on the part of the meal voucher above {@code cnssExemptPerDay}. */
    public enum TrCnssExcessMode {
        /** Nothing applied, nothing reported. */
        NONE,
        /** Deducted on each payslip (CNSS base = salary + excess), the gross-up covers it. */
        MONTHLY,
        /** Default: payslip as NONE, the CNSS due is only reported and accumulated (year-end settlement). */
        ACCRUED_YEAR_END;

        /** Case-insensitive name; null, blank or unknown → null (= the default). */
        public static TrCnssExcessMode parse(String value) {
            if (value == null || value.isBlank()) return null;
            try {
                return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** Default CNSS-exempt part of the meal voucher, per day (DT). */
    public static final BigDecimal DEFAULT_CNSS_EXEMPT_PER_DAY = new BigDecimal("8");

    /**
     * Meal voucher (TR) rule settings, all optional — null = default.
     *
     * @param faceValuePerDay        ticket face value per day; null = configured amount / {@value #FULL_VOUCHER_DAYS}.
     * @param cnssExemptPerDay       part of the face value exempt from CNSS per day; null = 8.
     * @param cnssOnTrExcessMode     null = {@link TrCnssExcessMode#ACCRUED_YEAR_END}.
     * @param settleTrCnssInDecember ACCRUED_YEAR_END only: in December (pay month 12) deduct the year-to-date
     *                               employee share from the cash net. null = false.
     * @param priorAccruedEmployee   employee CNSS on the excess already accrued this year before the pay month.
     * @param priorAccruedEmployer   employer CNSS on the excess already accrued this year before the pay month.
     * @param fullMonthDays          days of a full voucher month (1–31); null = {@value #FULL_VOUCHER_DAYS}.
     */
    public record TrRule(BigDecimal faceValuePerDay, BigDecimal cnssExemptPerDay,
                         TrCnssExcessMode cnssOnTrExcessMode, Boolean settleTrCnssInDecember,
                         BigDecimal priorAccruedEmployee, BigDecimal priorAccruedEmployer,
                         Integer fullMonthDays) {
        public static final TrRule DEFAULT = new TrRule(null, null, null, null, null, null, null);

        public TrRule(BigDecimal faceValuePerDay, BigDecimal cnssExemptPerDay, TrCnssExcessMode cnssOnTrExcessMode,
                      Boolean settleTrCnssInDecember, BigDecimal priorAccruedEmployee, BigDecimal priorAccruedEmployer) {
            this(faceValuePerDay, cnssExemptPerDay, cnssOnTrExcessMode, settleTrCnssInDecember,
                    priorAccruedEmployee, priorAccruedEmployer, null);
        }

        public static TrRule ofMode(TrCnssExcessMode mode) {
            return new TrRule(null, null, mode, null, null, null, null);
        }

        /** Days of a full voucher month: setting (1–31), else {@value #FULL_VOUCHER_DAYS}. */
        int fullDays() {
            return fullMonthDays != null && fullMonthDays >= 1 && fullMonthDays <= 31 ? fullMonthDays : FULL_VOUCHER_DAYS;
        }

        TrCnssExcessMode mode() {
            return cnssOnTrExcessMode != null ? cnssOnTrExcessMode : TrCnssExcessMode.ACCRUED_YEAR_END;
        }

        BigDecimal exemptPerDay() {
            return cnssExemptPerDay != null ? cnssExemptPerDay : DEFAULT_CNSS_EXEMPT_PER_DAY;
        }

        boolean settleInDecember() {
            return Boolean.TRUE.equals(settleTrCnssInDecember);
        }

        BigDecimal priorEmployee() {
            return priorAccruedEmployee != null ? priorAccruedEmployee : BigDecimal.ZERO;
        }

        BigDecimal priorEmployer() {
            return priorAccruedEmployer != null ? priorAccruedEmployer : BigDecimal.ZERO;
        }
    }

    /**
     * Tax-period and meal-voucher options of a simulation (all optional).
     *
     * @param taxMonths       months of the tax year paid when no year-to-date is given (1–12, null = 12):
     *                        the salary is assumed constant over those months.
     * @param payMonth        month simulated (1–12, « payrollMonth »). Used with {@code priorTaxableYtd}.
     * @param priorTaxableYtd taxable income already paid this year before {@code payMonth} (« ytdImposablePaid »).
     *                        When given (with payMonth), the year's income is projected like Sage does:
     *                        priorTaxableYtd + taxable × months left (payMonth..December), and the month
     *                        bears its share of the IRPP of that projected year.
     * @param grossUp         meal voucher gross-up method ({@code trGrossMethod}), null = {@link GrossUpMethod#NET_CONTRACTUEL} (the Sage rule).
     * @param voucherDays     meal voucher days earned this month (null = {@value #FULL_VOUCHER_DAYS}, a full month).
     * @param tr              meal voucher rule settings, null = {@link TrRule#DEFAULT}.
     * @param priorIrppYtd    IRPP already withheld this year before {@code payMonth} (« IRPP déjà retenu »).
     *                        When given with payMonth + priorTaxableYtd, the month's IRPP is the Sage
     *                        regularisation: (IRPP of the projected year − priorIrppYtd) / months left.
     *                        Null = the month bears its share of the projected year's IRPP (former method).
     * @param priorCssYtd     employee CSS already withheld this year before {@code payMonth}. When given (in
     *                        the regularisation mode), CSS = (CSS of the projected year − priorCssYtd) / months left.
     */
    public record TaxOptions(Integer taxMonths, Integer payMonth, BigDecimal priorTaxableYtd,
                             GrossUpMethod grossUp, Integer voucherDays, TrRule tr,
                             BigDecimal priorIrppYtd, BigDecimal priorCssYtd) {
        public static final TaxOptions DEFAULT = new TaxOptions(null, null, null, null, null, null, null, null);

        public TaxOptions(Integer taxMonths, Integer payMonth, BigDecimal priorTaxableYtd, GrossUpMethod grossUp,
                          Integer voucherDays, TrRule tr) {
            this(taxMonths, payMonth, priorTaxableYtd, grossUp, voucherDays, tr, null, null);
        }

        public TaxOptions(Integer taxMonths, Integer payMonth, BigDecimal priorTaxableYtd, GrossUpMethod grossUp) {
            this(taxMonths, payMonth, priorTaxableYtd, grossUp, null, null, null, null);
        }

        public TaxOptions(Integer taxMonths, Integer payMonth, BigDecimal priorTaxableYtd, GrossUpMethod grossUp,
                          Integer voucherDays) {
            this(taxMonths, payMonth, priorTaxableYtd, grossUp, voucherDays, null, null, null);
        }

        public static TaxOptions ofTaxMonths(Integer taxMonths) {
            return new TaxOptions(taxMonths, null, null, null, null, null, null, null);
        }

        TrRule trRule() {
            return tr != null ? tr : TrRule.DEFAULT;
        }

        /** Voucher days of the month: null / negative = a full month. */
        int days() {
            return voucherDays == null || voucherDays < 0 ? trRule().fullDays() : voucherDays;
        }

        /** Face value per day of a voucher of the given configured amount. */
        BigDecimal faceValue(BigDecimal amount) {
            BigDecimal fv = trRule().faceValuePerDay();
            return fv != null ? fv : amount.divide(BigDecimal.valueOf(trRule().fullDays()), SCALE, RoundingMode.HALF_UP);
        }

        /** Net earned for a voucher of the given configured amount: days × face value. */
        BigDecimal voucherNet(BigDecimal amount) {
            BigDecimal fv = trRule().faceValuePerDay();
            if (fv != null) return fv.multiply(BigDecimal.valueOf(days())).setScale(SCALE, RoundingMode.HALF_UP);
            // default face value = amount / 22: computed as amount × days / 22 (one rounding, as before)
            if (voucherDays == null || voucherDays < 0) return amount;
            return amount.multiply(BigDecimal.valueOf(voucherDays))
                    .divide(BigDecimal.valueOf(trRule().fullDays()), SCALE, RoundingMode.HALF_UP);
        }

        /** CNSS excess base of a voucher: days × max(0, face value − exempt per day). */
        BigDecimal cnssExcessBase(BigDecimal amount) {
            BigDecimal perDay = faceValue(amount).subtract(trRule().exemptPerDay());
            if (perDay.signum() <= 0) return BigDecimal.ZERO;
            return perDay.multiply(BigDecimal.valueOf(days())).setScale(SCALE, RoundingMode.HALF_UP);
        }

        /** True when the voucher earned equals the amount withheld (the cash net does not move). */
        boolean fullVoucher() {
            return (voucherDays == null || voucherDays == trRule().fullDays()) && trRule().faceValuePerDay() == null;
        }

        /** December settlement of the accrued TR CNSS applies to this simulation. */
        boolean settlesTrCnss() {
            return trRule().mode() == TrCnssExcessMode.ACCRUED_YEAR_END && trRule().settleInDecember()
                    && payMonth != null && payMonth == 12;
        }

        TaxPeriod period() {
            if (payMonth != null && payMonth >= 1 && payMonth <= 12
                    && priorTaxableYtd != null && priorTaxableYtd.signum() >= 0) {
                return new TaxPeriod(priorTaxableYtd, BigDecimal.valueOf(13L - payMonth),
                        nonNegative(priorIrppYtd), priorIrppYtd != null ? nonNegative(priorCssYtd) : null);
            }
            return new TaxPeriod(BigDecimal.ZERO, months(taxMonths));
        }

        boolean exactGrossUp() {
            return grossUp == GrossUpMethod.EXACT;
        }

        /** Sage rule (default): the voucher gross balances the cash net to the contractual net. */
        boolean balanceToContractNet() {
            return grossUp == null || grossUp == GrossUpMethod.NET_CONTRACTUEL;
        }
    }

    /**
     * The tax year as seen from the simulated month: taxable already paid this year ({@code prior})
     * and the months left including this one ({@code months}). Projected year = prior + taxable × months.
     */
    record TaxPeriod(BigDecimal prior, BigDecimal months, BigDecimal priorIrpp, BigDecimal priorCss) {
        TaxPeriod(BigDecimal prior, BigDecimal months) {
            this(prior, months, null, null);
        }

        /** Sage regularisation: the month pays what is left of the projected year's tax. */
        boolean regularisation() {
            return priorIrpp != null;
        }
    }

    private static BigDecimal nonNegative(BigDecimal v) {
        return v == null ? null : v.max(BigDecimal.ZERO);
    }

    private final IrppCalculatorService irppCalculator;
    private final ConvergenceEngine convergenceEngine;
    private final TopologicalEvaluator topologicalEvaluator;

    public PayrollSimulatorService(IrppCalculatorService irppCalculator,
                                   ConvergenceEngine convergenceEngine,
                                   TopologicalEvaluator topologicalEvaluator) {
        this.irppCalculator      = irppCalculator;
        this.convergenceEngine   = convergenceEngine;
        this.topologicalEvaluator = topologicalEvaluator;
    }

    // -----------------------------------------------------------------------
    //  Public API
    // -----------------------------------------------------------------------

    public PayrollResult computeFromGross(BigDecimal gross,
                                          ParameterSet ps,
                                          List<SocialChargeRate> rates,
                                          List<BenefitCatalogue> benefits,
                                          List<PayrollRubrique> rubriques,
                                          String contractType,
                                          int joursTravailes) {
        return computeFromGross(gross, ps, rates, benefits, rubriques, contractType, joursTravailes, false, 0);
    }

    /**
     * @param isMarried whether the employee is married, for the family IRPP-base deduction
     *                  ({@code ParameterSet.familyDeductionMarriedAmount}); null/false = not applied.
     * @param children  number of dependent children, capped at {@code ParameterSet.familyDeductionMaxChildren};
     *                  null/0 = not applied.
     */
    public PayrollResult computeFromGross(BigDecimal gross,
                                          ParameterSet ps,
                                          List<SocialChargeRate> rates,
                                          List<BenefitCatalogue> benefits,
                                          List<PayrollRubrique> rubriques,
                                          String contractType,
                                          int joursTravailes,
                                          Boolean isMarried,
                                          Integer children) {
        return computeFromGross(gross, ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, FULL_YEAR);
    }

    /**
     * @param taxMonths months of the tax year the employee is paid (1–12, null = 12). The IRPP is
     *                  computed on the salary × taxMonths and spread over those months — so an
     *                  employee hired in July (6 months) is not taxed as if paid all year. The
     *                  barème, the abattement cap and the family deductions stay annual.
     */
    public PayrollResult computeFromGross(BigDecimal gross,
                                          ParameterSet ps,
                                          List<SocialChargeRate> rates,
                                          List<BenefitCatalogue> benefits,
                                          List<PayrollRubrique> rubriques,
                                          String contractType,
                                          int joursTravailes,
                                          Boolean isMarried,
                                          Integer children,
                                          Integer taxMonths) {
        return computeFromGross(gross, ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, TaxOptions.ofTaxMonths(taxMonths));
    }

    /**
     * Fills what the request left empty with the parameter set's saved TR settings
     * (request field > saved setting > engine default). {@code s == null}: options unchanged.
     */
    static TaxOptions withSavedTr(TaxOptions o, com.daf360.payroll.modules.parameterset.entity.PayrollTrSettings s) {
        if (s == null) return o;
        TrRule r = o.trRule();
        GrossUpMethod g = o.grossUp() != null ? o.grossUp() : GrossUpMethod.parse(s.getGrossUpMethod());
        TrRule merged = new TrRule(
                r.faceValuePerDay() != null ? r.faceValuePerDay() : s.getFaceValuePerDay(),
                r.cnssExemptPerDay() != null ? r.cnssExemptPerDay() : s.getCnssExemptPerDay(),
                r.cnssOnTrExcessMode() != null ? r.cnssOnTrExcessMode() : TrCnssExcessMode.parse(s.getCnssExcessMode()),
                r.settleTrCnssInDecember() != null ? r.settleTrCnssInDecember() : s.getSettleCnssInDecember(),
                r.priorAccruedEmployee(), r.priorAccruedEmployer(),
                r.fullMonthDays() != null ? r.fullMonthDays() : s.getFullMonthDays());
        return new TaxOptions(o.taxMonths(), o.payMonth(), o.priorTaxableYtd(), g, o.voucherDays(), merged,
                o.priorIrppYtd(), o.priorCssYtd());
    }

    /** See {@link TaxOptions}. */
    public PayrollResult computeFromGross(BigDecimal gross,
                                          ParameterSet ps,
                                          List<SocialChargeRate> rates,
                                          List<BenefitCatalogue> benefits,
                                          List<PayrollRubrique> rubriques,
                                          String contractType,
                                          int joursTravailes,
                                          Boolean isMarried,
                                          Integer children,
                                          TaxOptions options) {
        TaxOptions o = withSavedTr(options != null ? options : TaxOptions.DEFAULT, ps.trSettings());
        TaxPeriod months = o.period();
        BigDecimal contractNet = null;
        // Sage rule with the month's cumuls: the contract net is the salary-only cash net on the plain « × 12 »
        // year (how Sage set the salary gross), rounded up — not the regularised month's.
        boolean hasVoucher = rubriques.stream().anyMatch(r -> isNetGaranti(r) && appliesTo(r, contractType));
        if (o.balanceToContractNet() && hasVoucher && months.regularisation()) {
            List<PayrollRubrique> salaryOnly = rubriques.stream().filter(r -> !isNetGaranti(r)).toList();
            contractNet = topDown(gross, ps, rates, benefits, salaryOnly, contractType, joursTravailes, isMarried,
                    children, new TaxPeriod(BigDecimal.ZERO, TWELVE), o.exactGrossUp(), o, null, 0, true)
                    .netInHand().subtract(MILLIME_SLACK).setScale(0, RoundingMode.CEILING);
        }
        return topDown(gross, ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, months, o.exactGrossUp(), o, contractNet, 0, true);
    }

    public PayrollResult computeFromNet(BigDecimal targetNet,
                                        ParameterSet ps,
                                        List<SocialChargeRate> rates,
                                        List<BenefitCatalogue> benefits,
                                        List<PayrollRubrique> rubriques,
                                        String contractType,
                                        int joursTravailes) {
        return computeFromNet(targetNet, ps, rates, benefits, rubriques, contractType, joursTravailes, false, 0);
    }

    /** See {@link #computeFromGross} for {@code isMarried}/{@code children}. */
    public PayrollResult computeFromNet(BigDecimal targetNet,
                                        ParameterSet ps,
                                        List<SocialChargeRate> rates,
                                        List<BenefitCatalogue> benefits,
                                        List<PayrollRubrique> rubriques,
                                        String contractType,
                                        int joursTravailes,
                                        Boolean isMarried,
                                        Integer children) {
        return computeFromNet(targetNet, ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, FULL_YEAR);
    }

    /** See {@link #computeFromGross} for {@code isMarried}/{@code children}/{@code taxMonths}. */
    public PayrollResult computeFromNet(BigDecimal targetNet,
                                        ParameterSet ps,
                                        List<SocialChargeRate> rates,
                                        List<BenefitCatalogue> benefits,
                                        List<PayrollRubrique> rubriques,
                                        String contractType,
                                        int joursTravailes,
                                        Boolean isMarried,
                                        Integer children,
                                        Integer taxMonths) {
        return computeFromNet(targetNet, ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, TaxOptions.ofTaxMonths(taxMonths));
    }

    /** See {@link TaxOptions}. */
    public PayrollResult computeFromNet(BigDecimal targetNet,
                                        ParameterSet ps,
                                        List<SocialChargeRate> rates,
                                        List<BenefitCatalogue> benefits,
                                        List<PayrollRubrique> rubriques,
                                        String contractType,
                                        int joursTravailes,
                                        Boolean isMarried,
                                        Integer children,
                                        TaxOptions options) {
        TaxOptions o = withSavedTr(options != null ? options : TaxOptions.DEFAULT, ps.trSettings());
        TaxPeriod months = o.period();
        boolean exact = o.exactGrossUp();

        // Sage rule (default) with a meal voucher: the salary gross is found like Sage — bisection on
        // [N, 2N] of the salary-only cash net (no voucher), stopping just under N — then the voucher
        // gross balances the cash net to N.
        boolean hasVoucher = rubriques.stream().anyMatch(r -> isNetGaranti(r) && appliesTo(r, contractType));
        if (o.balanceToContractNet() && hasVoucher) {
            List<PayrollRubrique> salaryOnly = rubriques.stream().filter(r -> !isNetGaranti(r)).toList();
            // the salary gross comes from the contract: Sage finds it on the plain « × 12 » year, even when the
            // month's cumuls (regularisation) are given — they only shape this month's tax on the voucher
            TaxPeriod salaryPeriod = months.regularisation() ? new TaxPeriod(BigDecimal.ZERO, TWELVE) : months;
            // Sage bisects the salary TOTAL (base + fixed monthly primes such as PR PRES / PR TRANS): the
            // engine's gross is the base, the primes come on top — so evaluate at (point − fixed primes).
            BigDecimal fixedPrimes = fixedSalaryPrimes(salaryOnly, contractType);
            BigDecimal n = targetNet;
            BigDecimal lo = n, hi = n.multiply(BigDecimal.valueOf(2)), mid = lo;
            int it = 0;
            boolean found = false;
            for (; it < 60; it++) {
                mid = lo.add(hi).divide(BigDecimal.valueOf(2));
                BigDecimal v = topDown(mid.subtract(fixedPrimes), ps, rates, benefits, salaryOnly, contractType, joursTravailes,
                        isMarried, children, salaryPeriod, exact, o, null, 0, true).netInHand();
                if (sageStop(n, v)) { found = true; break; }
                if (v.compareTo(n) < 0) lo = mid; else hi = mid;
            }
            return topDown(mid.subtract(fixedPrimes), ps, rates, benefits, rubriques, contractType, joursTravailes,
                    isMarried, children, months, exact, o, n, it + 1, found);
        }

        BigDecimal tolerance = ps.getConvergenceTolerance() != null
                ? ps.getConvergenceTolerance()
                : new BigDecimal("0.01");
        int maxIter = ps.getMaxConvergenceIterations() != null
                ? ps.getMaxConvergenceIterations()
                : 50;

        // lo=0, not targetNet: an always-on taxable rubrique (e.g. Tunisia's meal voucher)
        // can make net(0) > targetNet for a low target, putting the true root below
        // targetNet and outside a [targetNet, 3x] bracket — the degenerate bisection that
        // follows then walks toward `hi` and reports that as a "converged" net.
        BigDecimal lo = BigDecimal.ZERO;
        BigDecimal hi = targetNet.multiply(new BigDecimal("3"));

        // EXACT gross-up: « net garanti » items (meal voucher) are left out while solving and come on
        // top in the final pass — their gross-up leaves the cash net unchanged, so they never change
        // the base gross found. SAGE one-pass gross-up: the employee keeps a bit less than the net, so
        // the cash net does move — the items stay in while solving (the target is still the cash net).
        // Fewer voucher days than a full month (or an explicit face value): the amount withheld differs
        // from the net, so the cash net moves — keep the items in while solving then too. Same for the
        // December settlement of the accrued TR CNSS, which lowers the cash net.
        // MONTHLY CNSS on the TR excess needs no special case: the EXACT gross covers it (G = H + C_ee).
        List<PayrollRubrique> salaryRubriques = exact && o.fullVoucher() && !o.settlesTrCnss()
                ? rubriques.stream().filter(r -> !isNetGaranti(r)).toList()
                : rubriques;

        ConvergenceEngine.Result cr;
        try {
            cr = convergenceEngine.solve(
                    gross -> topDown(gross, ps, rates, benefits, salaryRubriques, contractType, joursTravailes,
                                    isMarried, children, months, exact, o, null, 0, true)
                            .netInHand().subtract(targetNet),
                    targetNet.multiply(new BigDecimal("1.5")),
                    lo, hi,
                    tolerance, maxIter);
        } catch (ConvergenceException ex) {
            return topDown(ex.getLastEstimate(), ps, rates, benefits, rubriques,
                    contractType, joursTravailes, isMarried, children, months, exact, o, null, ex.getIterations(), false);
        }

        BigDecimal solved = cr.value();
        if (cr.converged() && coarseIrppRounding(ps)) {
            // A coarse base rounding (Egypt: 10 EGP) makes net(gross) a saw-tooth: several grosses
            // pay the same net to the cent. Payroll (ARX Egypt payslip) takes the smallest — the
            // « gross up » is the deductions of the smallest gross that pays the net. Fixed-point
            // iteration from below converges to it: g ← g + (net − net(g)).
            BigDecimal least = leastGrossFor(targetNet, solved, tolerance,
                    g -> topDown(g, ps, rates, benefits, salaryRubriques, contractType, joursTravailes,
                            isMarried, children, months, exact, o, null, 0, true).netInHand());
            if (least != null) solved = least;
        }
        return topDown(solved, ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, months, exact, o, null, cr.iterations(), cr.converged());
    }

    private static boolean coarseIrppRounding(ParameterSet ps) {
        return ps.getIrppBaseRoundingStep() != null && ps.getIrppBaseRoundingStep().compareTo(BigDecimal.ONE) > 0;
    }

    /**
     * Smallest gross paying {@code targetNet} (± tolerance), by fixed-point iteration from 0: while the
     * deductions do not decrease with the gross, the iterates rise monotonically to the least root. Null
     * when that does not apply (net(0) already above the target) or the result is not better than
     * {@code solved}.
     */
    private static BigDecimal leastGrossFor(BigDecimal targetNet, BigDecimal solved, BigDecimal tolerance,
                                            java.util.function.Function<BigDecimal, BigDecimal> netOf) {
        BigDecimal g = BigDecimal.ZERO;
        BigDecimal net = netOf.apply(g);
        if (net.compareTo(targetNet) > 0) return null;
        BigDecimal stop = new BigDecimal("0.0001");
        for (int i = 0; i < 200; i++) {
            BigDecimal next = g.add(targetNet.subtract(net)).setScale(SCALE, RoundingMode.HALF_UP);
            boolean settled = next.subtract(g).abs().compareTo(stop) < 0;
            g = next;
            net = netOf.apply(g);
            if (settled) break;
        }
        return net.subtract(targetNet).abs().compareTo(tolerance) <= 0 && g.compareTo(solved) <= 0 ? g : null;
    }

    // -----------------------------------------------------------------------
    //  5-strata top-down computation
    // -----------------------------------------------------------------------

    private PayrollResult topDown(BigDecimal gross,
                                   ParameterSet ps,
                                   List<SocialChargeRate> rates,
                                   List<BenefitCatalogue> benefits,
                                   List<PayrollRubrique> rubriques,
                                   String contractType,
                                   int joursTravailes,
                                   Boolean isMarried,
                                   Integer children,
                                   TaxPeriod months,
                                   boolean exactGrossUp,
                                   TaxOptions options,
                                   BigDecimal contractNet,
                                   int iterations,
                                   boolean convergenceOk) {

        // The convergence engine's raw iterate carries MathContext(20,...) precision — round
        // it once here so every downstream figure (and the gross reported in the result) is a
        // normal currency amount, not e.g. 242.7723279758915118027.
        gross = gross.setScale(SCALE, RoundingMode.HALF_UP);
        // Assembly formulas: the salary given (or found by the solver), before the meal-voucher gross is added
        // to `gross` below; custom formulas of the parameter set (none = the computation below, unchanged).
        final BigDecimal baseSalary = gross;
        final Map<String, String> customFormulas = ps.customFormulas();

        // TAXABLE_BASE2 charges (e.g. Tunisia's CSS) are computed after IRPP on the
        // post-abattement/family-deduction base, not on gross — see below. Keep them out of
        // the ordinary gross-based evaluation entirely.
        List<SocialChargeRate> ordinaryRates = rates.stream()
                .filter(r -> !"TAXABLE_BASE2".equals(r.getBaseCalculation()))
                .toList();
        List<SocialChargeRate> base2Rates = rates.stream()
                .filter(r -> "TAXABLE_BASE2".equals(r.getBaseCalculation()))
                .filter(r -> contractType.equals(r.getContractType()))
                .toList();

        // « Net garanti » items (meal voucher) are grossed up separately, after the salary — see
        // grossUp. Kept out of the evaluator, which would value them at 0.
        List<PayrollRubrique> netGaranti = rubriques.stream()
                .filter(PayrollSimulatorService::isNetGaranti)
                .filter(r -> appliesTo(r, contractType))
                .toList();
        List<PayrollRubrique> ordinaryRubriques = rubriques.stream().filter(r -> !isNetGaranti(r)).toList();

        // Evaluate all ordinary charges + rubriques in topological dependency order
        TopologicalEvaluator.EvaluationResult eval =
                topologicalEvaluator.evaluate(gross, ordinaryRates, contractType, ordinaryRubriques, joursTravailes);

        BigDecimal employeeCharges = eval.totalChargesEE();
        BigDecimal employerCharges = eval.totalChargesER();

        BigDecimal taxableCredit      = BigDecimal.ZERO;
        BigDecimal nonTaxableCredit   = BigDecimal.ZERO;
        BigDecimal totalDebit         = BigDecimal.ZERO;
        BigDecimal employerShareTotal = BigDecimal.ZERO;
        BigDecimal employeeShareTotal = BigDecimal.ZERO;
        BigDecimal socialChargeAdj    = BigDecimal.ZERO;
        // A gain with no share configured (both 0 %) is paid in full by the employer (a prime, an indemnity):
        // part of the loaded cost. With shares, the employer share below is its cost, as before.
        BigDecimal employerPaidCredit = BigDecimal.ZERO;

        for (TopologicalEvaluator.EvaluatedRubrique er : eval.evaluatedRubriques()) {
            PayrollRubrique r   = er.rubrique();
            BigDecimal     amt  = er.amount();

            if ("CREDIT".equals(r.getDirection())) {
                if (Boolean.TRUE.equals(r.getIsSubjectToIrpp())) {
                    taxableCredit = taxableCredit.add(amt);
                } else {
                    nonTaxableCredit = nonTaxableCredit.add(amt);
                }
                if (Boolean.TRUE.equals(r.getIsSubjectToSocialCharges())) {
                    socialChargeAdj = socialChargeAdj.add(amt);
                }
                BigDecimal erPct = r.getEmployerSharePct() != null ? r.getEmployerSharePct() : BigDecimal.ZERO;
                BigDecimal eePct = r.getEmployeeSharePct() != null ? r.getEmployeeSharePct() : BigDecimal.ZERO;
                employerShareTotal = employerShareTotal.add(amt.multiply(erPct).setScale(SCALE, RoundingMode.HALF_UP));
                employeeShareTotal = employeeShareTotal.add(amt.multiply(eePct).setScale(SCALE, RoundingMode.HALF_UP));
                if (erPct.signum() == 0 && eePct.signum() == 0) employerPaidCredit = employerPaidCredit.add(amt);
            } else {
                totalDebit = totalDebit.add(amt);
            }
        }

        // Recalculate charges if any rubrique widens the social charge base
        if (socialChargeAdj.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal adjustedBase = gross.add(socialChargeAdj);
            TopologicalEvaluator.EvaluationResult adjusted =
                    topologicalEvaluator.evaluate(adjustedBase, ordinaryRates, contractType, List.of(), joursTravailes);
            employeeCharges = adjusted.totalChargesEE();
            employerCharges = adjusted.totalChargesER();
        }

        // Legacy BenefitCatalogue (backward compatibility)
        BigDecimal taxableBenefits    = computeTaxableBenefits(benefits);
        BigDecimal nonTaxableBenefits = computeNonTaxableBenefits(benefits);

        // Strata 3 — Base imposable (monthly). Net in hand is based on THIS figure, not on
        // the annualized/abattement-reduced base below — only the IRPP computation uses that.
        BigDecimal taxableBase = gross
                .subtract(employeeCharges)
                .add(taxableBenefits)
                .add(taxableCredit)
                .setScale(SCALE, RoundingMode.HALF_UP);
        // Variables of the assembly formulas, salary part (meal voucher not yet added).
        Map<String, BigDecimal> salaryVars = new LinkedHashMap<>();
        salaryVars.put("SALAIRE_BASE", baseSalary);
        salaryVars.put("GAINS_SOUMIS_COTIS", socialChargeAdj);
        salaryVars.put("GAINS_IMPOSABLES", taxableCredit);
        salaryVars.put("GAINS_NON_IMPOSABLES", nonTaxableCredit);
        salaryVars.put("GAINS_PAYES_EMPLOYEUR", employerPaidCredit);
        salaryVars.put("AVANTAGES_IMPOSABLES", taxableBenefits);
        salaryVars.put("AVANTAGES_NON_IMPOSABLES", nonTaxableBenefits);
        salaryVars.put("RETENUES", totalDebit);
        salaryVars.put("PART_SAL_RUBRIQUES", employeeShareTotal);
        salaryVars.put("PART_PAT_RUBRIQUES", employerShareTotal);
        salaryVars.put("COTIS_SAL", employeeCharges);
        salaryVars.put("COTIS_PAT", employerCharges);
        salaryVars.put("TR_BRUT", BigDecimal.ZERO);
        salaryVars.put("TR_IMPOSABLE", BigDecimal.ZERO);
        if (customFormulas.containsKey(AssemblyFormulas.BASE_IMPOSABLE)) {
            // custom taxable base of the salary: the IRPP / CSS below (and the meal-voucher gross-up) start from it
            Map<String, BigDecimal> v = new LinkedHashMap<>(salaryVars);
            BigDecimal legacyBrut = baseSalary.add(socialChargeAdj);
            boolean usesBrut = AssemblyExpression.parse(customFormulas.get(AssemblyFormulas.BASE_IMPOSABLE))
                    .variables().contains(AssemblyFormulas.BRUT_MENSUEL);
            v.put(AssemblyFormulas.BRUT_MENSUEL, usesBrut
                    ? formula(customFormulas, AssemblyFormulas.BRUT_MENSUEL, v, legacyBrut) : legacyBrut);
            taxableBase = formula(customFormulas, AssemblyFormulas.BASE_IMPOSABLE, v, taxableBase);
        }
        final BigDecimal salaryTaxableBase = taxableBase;

        // Strata 2 — IRPP (annualized base2, see irppOn)
        Irpp irppCalc = irppOn(taxableBase, ps, isMarried, children, months);
        BigDecimal irpp = irppCalc.monthly();
        BigDecimal netTaxable = taxableBase;

        // TAXABLE_BASE2 charges (e.g. CSS): base = base2Rounded / 12, computed after IRPP,
        // never folded into the employeeCharges that reduced taxableBase above. Employee side
        // reduces net in hand directly below; employer side adds to employerCharges like any
        // other charge, for the loaded-cost total.
        Base2Charges base2Charges = base2Charges(irppCalc, base2Rates);
        BigDecimal base2EmployeeTotal = base2Charges.employee();
        // final employee CSS (variable CSS of the formulas): + the CSS the meal-voucher gross adds below
        BigDecimal reportedCss = base2EmployeeTotal;
        employerCharges = employerCharges.add(base2Charges.employer());

        // Strata 1 — Net in hand
        BigDecimal netInHand = netTaxable
                .subtract(irpp)
                .subtract(base2EmployeeTotal)
                .add(nonTaxableBenefits)
                .add(nonTaxableCredit)
                .subtract(totalDebit)
                .subtract(employeeShareTotal)
                .setScale(SCALE, RoundingMode.HALF_UP);

        // Strata 5 — Coût chargé
        BigDecimal loadedCost = gross
                .add(employerPaidCredit)
                .add(employerCharges)
                .add(employerShareTotal)
                .setScale(SCALE, RoundingMode.HALF_UP);

        // Reported employee charges include TAXABLE_BASE2 charges (e.g. CSS) for transparency,
        // even though only the ordinary portion reduced the IRPP base above.
        BigDecimal reportedEmployeeCharges = employeeCharges.add(base2EmployeeTotal);

        // « Net garanti » items (meal voucher): grossed up on top of the salary computed above.
        // Social (CNSS) base of the salary: gross widened by the credits subject to social charges.
        BigDecimal socialBase = gross.add(socialChargeAdj.signum() > 0 ? socialChargeAdj : BigDecimal.ZERO);
        TrCnssExcessMode cnssMode = options.trRule().mode();
        List<NetGarantiLine> netGarantiLines = new ArrayList<>();
        BigDecimal excessBaseTotal = BigDecimal.ZERO;
        BigDecimal excessEeTotal = BigDecimal.ZERO, excessErTotal = BigDecimal.ZERO;
        boolean balance = options.balanceToContractNet();
        // Sage rule: the contractual net N — given (net → gross) or, from a gross, the salary-only cash
        // net rounded up to the dinar (Sage found the salary gross just under N).
        BigDecimal targetNet = !balance || netGaranti.isEmpty() ? null
                : contractNet != null ? contractNet : netInHand.subtract(MILLIME_SLACK).setScale(0, RoundingMode.CEILING);
        BigDecimal runningCash = netInHand;
        if (!netGaranti.isEmpty()) {
            final Map<String, String> customTr = ps.customTrFormulas();
            BigDecimal runningTaxable = taxableBase;
            Irpp runningIrpp = irppCalc;
            Base2Charges runningBase2 = base2Charges;
            BigDecimal totalWithheld = BigDecimal.ZERO;
            BigDecimal totalGross = BigDecimal.ZERO, totalCss = BigDecimal.ZERO;
            for (PayrollRubrique r : netGaranti) {
                BigDecimal amount = r.getAmount() != null ? r.getAmount() : BigDecimal.ZERO;
                if (amount.signum() <= 0) continue;
                // TR formulas: variables of this voucher; custom formulas replace the engine's value
                Map<String, BigDecimal> tv = new LinkedHashMap<>();
                tv.put("TR_MONTANT", amount);
                tv.put("TR_JOURS", BigDecimal.valueOf(options.days()));
                tv.put("TR_JOURS_MOIS", BigDecimal.valueOf(options.trRule().fullDays()));
                tv.put("TR_VALEUR_FACIALE", options.faceValue(amount));
                tv.put("TR_EXONERE_JOUR", options.trRule().exemptPerDay());
                BigDecimal net = formula(customTr, TrFormulas.TR_NET, tv, options.voucherNet(amount));
                tv.put(TrFormulas.TR_NET, net);
                // Sage rule: « AVANCE TR » = days × face value (the journal); other methods: the configured amount
                // Sage rule: no voucher day this month → no voucher line at all (no residual bisection amount)
                if (balance && net.signum() <= 0) continue;
                BigDecimal withheld = formula(customTr, TrFormulas.TR_RETENUE, tv, balance ? net : amount);
                tv.put(TrFormulas.TR_RETENUE, withheld);
                totalWithheld = totalWithheld.add(withheld);

                // CNSS on the part above the exempt amount per day: the increase of the salary-based
                // charges when the excess is added to the social base (NONE: not computed at all).
                BigDecimal excessBase = BigDecimal.ZERO, excessEe = BigDecimal.ZERO, excessEr = BigDecimal.ZERO;
                if (cnssMode != TrCnssExcessMode.NONE) {
                    // legacy fallback from the engine's own withheld amount, not from a custom TR_RETENUE / TR_NET
                    BigDecimal legacyWithheld = balance ? options.voucherNet(amount) : amount;
                    excessBase = formula(customTr, TrFormulas.TR_BASE_EXCEDENT, tv,
                            options.cnssExcessBase(legacyWithheld)).max(BigDecimal.ZERO);
                    if (excessBase.signum() > 0) {
                        Charges before = chargesOn(socialBase.add(excessBaseTotal), ordinaryRates, contractType, joursTravailes);
                        Charges after = chargesOn(socialBase.add(excessBaseTotal).add(excessBase),
                                ordinaryRates, contractType, joursTravailes);
                        excessEe = after.employee().subtract(before.employee());
                        excessEr = after.employer().subtract(before.employer());
                    }
                }
                tv.put(TrFormulas.TR_BASE_EXCEDENT, excessBase);
                boolean monthly = cnssMode == TrCnssExcessMode.MONTHLY;

                // H = taxable part of the gross (taxes on H only); MONTHLY adds the CNSS it bears on top.
                BigDecimal taxablePart = balance
                        ? balanceToNet(targetNet, runningCash, withheld, runningTaxable, runningIrpp, runningBase2,
                                  ps, isMarried, children, months, base2Rates)
                        : exactGrossUp
                        ? grossUp(net, runningTaxable, runningIrpp, runningBase2,
                                  ps, isMarried, children, months, base2Rates)
                        : grossUpOnePass(net, runningTaxable,
                                  ps, isMarried, children, months, base2Rates);
                tv.put("TR_PART_IMPOSABLE", taxablePart);
                tv.put("TR_CNSS_EXC_SAL", monthly ? excessEe : BigDecimal.ZERO);
                tv.put("TR_CNSS_EXC_PAT", excessEr);
                BigDecimal lineGross = formula(customTr, TrFormulas.TR_BRUT_LIGNE, tv,
                        monthly ? taxablePart.add(excessEe) : taxablePart);
                tv.put(TrFormulas.TR_BRUT_LIGNE, lineGross);
                BigDecimal nextTaxable = runningTaxable.add(taxablePart);
                Irpp nextIrpp = irppOn(nextTaxable, ps, isMarried, children, months);
                Base2Charges nextBase2 = base2Charges(nextIrpp, base2Rates);
                BigDecimal irppPart = nextIrpp.monthly().subtract(runningIrpp.monthly());
                BigDecimal cssPart = nextBase2.employee().subtract(runningBase2.employee());

                netGarantiLines.add(new NetGarantiLine(r, net, irppPart, cssPart, lineGross,
                        excessBase, excessEe, excessEr, monthly, tv));
                totalGross = totalGross.add(lineGross);
                totalCss = totalCss.add(cssPart);
                runningCash = runningCash.add(taxablePart).subtract(irppPart).subtract(cssPart).subtract(withheld);
                excessBaseTotal = excessBaseTotal.add(excessBase);
                excessEeTotal = excessEeTotal.add(excessEe);
                excessErTotal = excessErTotal.add(excessEr);
                runningTaxable = nextTaxable;
                runningIrpp = nextIrpp;
                runningBase2 = nextBase2;
            }

            if (!netGarantiLines.isEmpty()) {
                reportedCss = runningBase2.employee();  // = initial CSS + Σ cssPart
                BigDecimal base2ErDelta = runningBase2.employer().subtract(base2Charges.employer());
                BigDecimal irppDelta = runningIrpp.monthly().subtract(irpp);
                // CNSS on the excess applied on this payslip only in MONTHLY mode.
                BigDecimal appliedEe = cnssMode == TrCnssExcessMode.MONTHLY ? excessEeTotal : BigDecimal.ZERO;
                BigDecimal appliedEr = cnssMode == TrCnssExcessMode.MONTHLY ? excessErTotal : BigDecimal.ZERO;

                // The whole gross is added; the taxable base grows by the gross less the CNSS it bears;
                // the net (paid in vouchers) is withheld from the cash net — the payslip's « TICKETS
                // RESTAURANTS » retenue.
                gross = gross.add(totalGross);
                taxableBase = runningTaxable;
                netTaxable = runningTaxable;
                irpp = runningIrpp.monthly();
                reportedEmployeeCharges = reportedEmployeeCharges.add(totalCss).add(appliedEe);
                totalDebit = totalDebit.add(totalWithheld);
                employerCharges = employerCharges.add(base2ErDelta).add(appliedEr);
                // EXACT gross-up keeps the cash net unchanged (to the rounding of the IRPP base)
                netInHand = netInHand.add(totalGross).subtract(appliedEe).subtract(irppDelta).subtract(totalCss)
                        .subtract(totalWithheld)
                        .setScale(SCALE, RoundingMode.HALF_UP);
                loadedCost = loadedCost.add(totalGross).add(base2ErDelta).add(appliedEr);
            }
        }

        // Report of the CNSS on the TR excess (« CNSS TR à régulariser »), and the optional December
        // settlement of the accrued employee share (ACCRUED_YEAR_END only, cash net only).
        TrCnssExcess trCnss = null;
        if (cnssMode != TrCnssExcessMode.NONE && (!netGarantiLines.isEmpty() || options.settlesTrCnss())) {
            TrRule rule = options.trRule();
            boolean accrued = cnssMode == TrCnssExcessMode.ACCRUED_YEAR_END;
            BigDecimal ytdEe = rule.priorEmployee().add(accrued ? excessEeTotal : BigDecimal.ZERO);
            BigDecimal ytdEr = rule.priorEmployer().add(accrued ? excessErTotal : BigDecimal.ZERO);
            BigDecimal settled = BigDecimal.ZERO;
            if (options.settlesTrCnss() && ytdEe.signum() > 0) {
                settled = ytdEe;
                reportedEmployeeCharges = reportedEmployeeCharges.add(settled);
                netInHand = netInHand.subtract(settled).setScale(SCALE, RoundingMode.HALF_UP);
            }
            BigDecimal cnssBase = cnssMode == TrCnssExcessMode.MONTHLY ? socialBase.add(excessBaseTotal) : socialBase;
            trCnss = new TrCnssExcess(cnssMode, rule.exemptPerDay(), excessBaseTotal, excessEeTotal, excessErTotal,
                    ytdEe, ytdEr, settled, cnssBase);
        }

        // Reported gross = the payslip BRUT: the gross given + the gains subject to social charges (PR PRES,
        // PR TRANS, primes…) + the meal-voucher gross added above.
        BigDecimal reportedGross = gross.add(socialChargeAdj).setScale(SCALE, RoundingMode.HALF_UP);

        // Assembly formulas: final variables of the month; custom formulas replace the engine's values.
        Map<String, BigDecimal> vars = new LinkedHashMap<>(salaryVars);
        vars.put("RETENUES", totalDebit);
        vars.put("COTIS_PAT", employerCharges);
        BigDecimal trGross = netGarantiLines.stream().map(NetGarantiLine::gross).reduce(BigDecimal.ZERO, BigDecimal::add);
        vars.put("TR_BRUT", trGross);
        vars.put("TR_IMPOSABLE", taxableBase.subtract(salaryTaxableBase));
        vars.put("IRPP", irpp);
        vars.put("CSS", reportedCss);
        vars.put("REGUL_TR", trCnss != null && trCnss.settledEmployee() != null ? trCnss.settledEmployee() : BigDecimal.ZERO);
        if (!customFormulas.isEmpty()) {
            reportedGross = formula(customFormulas, AssemblyFormulas.BRUT_MENSUEL, vars, reportedGross);
            vars.put(AssemblyFormulas.BRUT_MENSUEL, reportedGross);
            if (customFormulas.containsKey(AssemblyFormulas.BASE_IMPOSABLE)) {
                taxableBase = formula(customFormulas, AssemblyFormulas.BASE_IMPOSABLE, vars, taxableBase);
                netTaxable = taxableBase;
            }
            vars.put(AssemblyFormulas.BASE_IMPOSABLE, taxableBase);
            netInHand = formula(customFormulas, AssemblyFormulas.NET, vars, netInHand);
            vars.put(AssemblyFormulas.NET, netInHand);
            loadedCost = formula(customFormulas, AssemblyFormulas.COUT_CHARGE, vars, loadedCost);
        }
        vars.keySet().removeAll(AssemblyFormulas.CODES);
        return new PayrollResult(
                netInHand, netTaxable, taxableBase, reportedGross, loadedCost,
                irpp, reportedEmployeeCharges, employerCharges,
                taxableCredit.add(nonTaxableCredit), totalDebit, employerShareTotal,
                iterations, convergenceOk,
                eval.evaluatedRubriques(), List.copyOf(netGarantiLines), trCnss, vars);
    }

    /** Custom formula {@code code} if the parameter set has one, else the engine's value; result at SCALE. */
    private static BigDecimal formula(Map<String, String> custom, String code, Map<String, BigDecimal> vars,
                                      BigDecimal engineValue) {
        String expression = custom.get(code);
        if (expression == null) return engineValue;
        try {
            return AssemblyExpression.parse(expression).evaluate(vars).setScale(SCALE, RoundingMode.HALF_UP);
        } catch (AssemblyFormulaException | ArithmeticException e) {
            throw new AssemblyFormulaException("Formule " + code + " invalide : " + e.getMessage());
        }
    }

    private record Charges(BigDecimal employee, BigDecimal employer) {}

    /** Fixed monthly gains subject to social charges (e.g. PR PRES, PR TRANS): part of Sage's salary total. */
    static BigDecimal fixedSalaryPrimes(List<PayrollRubrique> rubriques, String contractType) {
        return rubriques.stream()
                .filter(r -> "FIXE_MENSUEL".equals(r.getCalcMode()) && "CREDIT".equals(r.getDirection()))
                .filter(r -> Boolean.TRUE.equals(r.getIsSubjectToSocialCharges()))
                .filter(r -> !Boolean.FALSE.equals(r.getIsActive()))
                .filter(r -> appliesTo(r, contractType))
                .map(r -> r.getAmount() != null ? r.getAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Sage bisection stop: the cash net is just under the contractual net, by less than one dinar. */
    private static boolean sageStop(BigDecimal target, BigDecimal value) {
        BigDecimal gap = target.subtract(value);
        return gap.signum() >= 0 && gap.compareTo(BigDecimal.ONE) < 0;
    }

    /**
     * Sage rule for the meal voucher: the taxable gross H (no CNSS on it) such that the cash net — the cash net
     * before the voucher + H − the IRPP and CSS it adds − the amount withheld — lands just under the contractual
     * net N. Bisection on [0, N] exactly as Sage does (the payslip amounts are its midpoints).
     */
    private BigDecimal balanceToNet(BigDecimal target, BigDecimal cashBefore, BigDecimal withheld,
                                    BigDecimal taxable, Irpp irppBefore, Base2Charges base2Before,
                                    ParameterSet ps, Boolean isMarried, Integer children, TaxPeriod months,
                                    List<SocialChargeRate> base2Rates) {
        BigDecimal lo = BigDecimal.ZERO, hi = target, mid = BigDecimal.ZERO;
        for (int i = 0; i < 60; i++) {
            mid = lo.add(hi).divide(BigDecimal.valueOf(2));
            Irpp after = irppOn(taxable.add(mid), ps, isMarried, children, months);
            BigDecimal cssDelta = base2Charges(after, base2Rates).employee().subtract(base2Before.employee());
            BigDecimal cash = cashBefore.add(mid).subtract(after.monthly().subtract(irppBefore.monthly()))
                    .subtract(cssDelta).subtract(withheld);
            if (sageStop(target, cash)) break;
            if (cash.compareTo(target) < 0) lo = mid; else hi = mid;
        }
        return mid.setScale(SCALE, RoundingMode.HALF_UP);
    }

    /** Ordinary (salary-based) social charges on a social base — same evaluation as the salary's. */
    private Charges chargesOn(BigDecimal base, List<SocialChargeRate> ordinaryRates, String contractType,
                              int joursTravailes) {
        TopologicalEvaluator.EvaluationResult r =
                topologicalEvaluator.evaluate(base, ordinaryRates, contractType, List.of(), joursTravailes);
        return new Charges(r.totalChargesEE(), r.totalChargesER());
    }

    /**
     * Monthly IRPP, monthly share of base2 (CSS base) and the annual base2 of the projected year, with the
     * tax period they were computed for (needed for the CSS regularisation).
     */
    private record Irpp(BigDecimal monthly, BigDecimal base2Monthly, BigDecimal base2Annual, TaxPeriod period) {}

    /**
     * IRPP base ("base2"): project the year's taxable income, apply abattement + family deductions,
     * round up to the next whole currency unit — compute the annual IRPP, and give this month its
     * share of it (taxable of the month / projected year). IRPP brackets are annual values;
     * {@code taxableBase} is monthly. Projected year = {@code period.prior} (already paid this year)
     * + taxable × {@code period.months} (months left including this one) — the method read from the
     * Sage payslips. With no prior and 12 months this is the plain « monthly × 12, then ÷ 12 ».
     *
     * <p>With {@code period.priorIrpp} (Sage regularisation, read from the 2026 payroll journal): the month's
     * IRPP = (annual IRPP of the projected year − IRPP already withheld) / months left. For a salary constant
     * since January (prior IRPP withheld the same way) this equals the plain « × 12 ÷ 12 ».
     */
    private Irpp irppOn(BigDecimal taxableBase, ParameterSet ps, Boolean isMarried, Integer children,
                        TaxPeriod period) {
        BigDecimal annualBase = period.prior().add(taxableBase.multiply(period.months()));

        BigDecimal abattementRate = ps.getAbattementRatePct() != null ? ps.getAbattementRatePct() : BigDecimal.ZERO;
        BigDecimal abattement = annualBase.multiply(abattementRate);
        if (ps.getAbattementAnnualCap() != null) abattement = abattement.min(ps.getAbattementAnnualCap());
        if (abattement.signum() < 0) abattement = BigDecimal.ZERO;

        BigDecimal familyDeduction = BigDecimal.ZERO;
        if (Boolean.TRUE.equals(isMarried) && ps.getFamilyDeductionMarriedAmount() != null) {
            familyDeduction = familyDeduction.add(ps.getFamilyDeductionMarriedAmount());
        }
        int maxChildren = ps.getFamilyDeductionMaxChildren() != null ? ps.getFamilyDeductionMaxChildren() : 0;
        int countedChildren = Math.min(Math.max(children != null ? children : 0, 0), maxChildren);
        if (countedChildren > 0 && ps.getFamilyDeductionPerChildAmount() != null) {
            familyDeduction = familyDeduction.add(
                    ps.getFamilyDeductionPerChildAmount().multiply(BigDecimal.valueOf(countedChildren)));
        }

        BigDecimal base2 = annualBase.subtract(abattement).subtract(familyDeduction);
        if (base2.signum() < 0) base2 = BigDecimal.ZERO;
        BigDecimal base2Rounded = roundIrppBase(base2, ps);

        BigDecimal annualIrpp = irppCalculator.compute(ps.getIrppBrackets(), base2Rounded);
        if (annualBase.signum() <= 0) return new Irpp(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, period);
        BigDecimal base2Monthly = base2Rounded.multiply(taxableBase).divide(annualBase, SCALE, RoundingMode.HALF_UP);
        BigDecimal monthly = period.regularisation()
                ? annualIrpp.subtract(period.priorIrpp()).divide(period.months(), SCALE, RoundingMode.HALF_UP)
                : annualIrpp.multiply(taxableBase).divide(annualBase, SCALE, RoundingMode.HALF_UP);
        return new Irpp(monthly, base2Monthly, base2Rounded, period);
    }

    /**
     * Annual IRPP base rounded as the parameter set says: to a multiple of {@code irppBaseRoundingStep}
     * (null or ≤ 0 = 1), up (CEILING, the default — Tunisia: next dinar) or down (FLOOR — Egypt: the
     * taxable income is rounded to the 10 EGP below, read from a real ARX payslip).
     */
    static BigDecimal roundIrppBase(BigDecimal base2, ParameterSet ps) {
        BigDecimal step = ps.getIrppBaseRoundingStep();
        if (step == null || step.signum() <= 0) step = BigDecimal.ONE;
        RoundingMode mode = "FLOOR".equalsIgnoreCase(ps.getIrppBaseRoundingMode())
                ? RoundingMode.FLOOR : RoundingMode.CEILING;
        return base2.divide(step, 0, mode).multiply(step).setScale(0, RoundingMode.HALF_UP);
    }

    private record Base2Charges(BigDecimal employee, BigDecimal employer) {}

    /**
     * Smallest gross G such that {@code G − ΔIRPP(G) − ΔCSS(G) ≥ net}, where the deltas are the
     * increase caused by adding G to {@code taxable}. Bisection: the left side is non-decreasing
     * in G (marginal tax < 100 %), but stepwise because the IRPP base is rounded up.
     */
    private BigDecimal grossUp(BigDecimal net, BigDecimal taxable, Irpp irppBefore, Base2Charges base2Before,
                               ParameterSet ps, Boolean isMarried, Integer children, TaxPeriod months,
                               List<SocialChargeRate> base2Rates) {
        BigDecimal lo = net, hi = net.multiply(BigDecimal.TEN);
        BigDecimal tolerance = new BigDecimal("0.0001");
        for (int i = 0; i < 100 && hi.subtract(lo).compareTo(tolerance) > 0; i++) {
            BigDecimal mid = lo.add(hi).divide(BigDecimal.valueOf(2), SCALE, RoundingMode.HALF_UP);
            Irpp irppAfter = irppOn(taxable.add(mid), ps, isMarried, children, months);
            BigDecimal cssDelta = base2Charges(irppAfter, base2Rates).employee()
                    .subtract(base2Before.employee());
            BigDecimal kept = mid.subtract(irppAfter.monthly().subtract(irppBefore.monthly())).subtract(cssDelta);
            if (kept.compareTo(net) >= 0) hi = mid; else lo = mid;
        }
        return hi.setScale(SCALE, RoundingMode.HALF_UP);
    }

    /**
     * One-pass gross-up, as on the Sage payslips: gross = net + the IRPP and CSS that adding the net
     * to {@code taxable} causes. The tax on that tax is not grossed up, so the employee keeps a bit
     * less than the net (≈ 194 of 198 at a 15 % bracket). The net is taxed at this month's rate:
     * the year is seen as the month × (projected year / taxable before the voucher), frozen — which
     * is what reproduces the August payslip (225.63 vs 225.514; letting the year-to-date stay fixed
     * instead gives 223.42).
     */
    private BigDecimal grossUpOnePass(BigDecimal net, BigDecimal taxable,
                                      ParameterSet ps, Boolean isMarried, Integer children, TaxPeriod months,
                                      List<SocialChargeRate> base2Rates) {
        if (taxable.signum() <= 0) return net;
        if (months.regularisation()) {
            // regularisation: the month's tax is a plain function of the month's taxable — no freezing needed
            Irpp before = irppOn(taxable, ps, isMarried, children, months);
            Irpp after = irppOn(taxable.add(net), ps, isMarried, children, months);
            BigDecimal cssDelta = base2Charges(after, base2Rates).employee()
                    .subtract(base2Charges(before, base2Rates).employee());
            return net.add(after.monthly().subtract(before.monthly())).add(cssDelta)
                    .setScale(SCALE, RoundingMode.HALF_UP);
        }
        BigDecimal projectedYear = months.prior().add(taxable.multiply(months.months()));
        TaxPeriod frozen = new TaxPeriod(BigDecimal.ZERO,
                projectedYear.divide(taxable, 10, RoundingMode.HALF_UP));
        Irpp before = irppOn(taxable, ps, isMarried, children, frozen);
        Irpp after = irppOn(taxable.add(net), ps, isMarried, children, frozen);
        BigDecimal cssDelta = base2Charges(after, base2Rates).employee()
                .subtract(base2Charges(before, base2Rates).employee());
        return net.add(after.monthly().subtract(before.monthly())).add(cssDelta)
                .setScale(SCALE, RoundingMode.HALF_UP);
    }

    /**
     * TAXABLE_BASE2 charges (CSS) of the month. In the Sage regularisation mode with the CSS already withheld,
     * the employee share is (rate × annual base2 − CSS already withheld) / months left; otherwise rate × the
     * month's share of base2. The employer share always uses the month's share.
     */
    private static Base2Charges base2Charges(Irpp irpp, List<SocialChargeRate> base2Rates) {
        Base2Charges monthly = base2Charges(irpp.base2Monthly(), base2Rates);
        TaxPeriod period = irpp.period();
        if (period == null || !period.regularisation() || period.priorCss() == null) return monthly;
        BigDecimal annualEe = BigDecimal.ZERO;
        for (SocialChargeRate r : base2Rates) {
            BigDecimal annualCap = r.getCapAmount() != null ? r.getCapAmount().multiply(TWELVE) : null;
            annualEe = annualEe.add(applyBase2Rate(irpp.base2Annual(), r.getEmployeeRate(), annualCap));
        }
        BigDecimal ee = annualEe.subtract(period.priorCss()).divide(period.months(), SCALE, RoundingMode.HALF_UP);
        return new Base2Charges(ee, monthly.employer());
    }

    /**
     * Sage leaves the salary-only net a few millimes above the contract net at times (e.g. 2000.004 for 2000):
     * the contract net is the salary-only net rounded up after this slack, not 2001.
     */
    private static final BigDecimal MILLIME_SLACK = new BigDecimal("0.01");

    private static Base2Charges base2Charges(BigDecimal base2Monthly, List<SocialChargeRate> base2Rates) {
        BigDecimal ee = BigDecimal.ZERO, er = BigDecimal.ZERO;
        for (SocialChargeRate r : base2Rates) {
            ee = ee.add(applyBase2Rate(base2Monthly, r.getEmployeeRate(), r.getCapAmount()));
            er = er.add(applyBase2Rate(base2Monthly, r.getEmployerRate(), r.getCapAmount()));
        }
        return new Base2Charges(ee, er);
    }

    static boolean isNetGaranti(PayrollRubrique r) {
        return CALC_MODE_NET_GARANTI.equals(r.getCalcMode());
    }

    /** Same active / contract-type filter as {@link TopologicalEvaluator} applies to rubriques. */
    private static boolean appliesTo(PayrollRubrique r, String contractType) {
        return Boolean.TRUE.equals(r.getIsActive())
                && (r.getContractTypes() == null || r.getContractTypes().isBlank()
                    || Arrays.asList(r.getContractTypes().split(",")).contains(contractType));
    }

    /** Rate-based charge computation on an arbitrary base: {@code min(base, cap) × rate}. */
    private static BigDecimal applyBase2Rate(BigDecimal base, BigDecimal rate, BigDecimal cap) {
        if (rate == null) return BigDecimal.ZERO;
        BigDecimal effectiveBase = cap != null ? base.min(cap) : base;
        return effectiveBase.multiply(rate).setScale(SCALE, RoundingMode.HALF_UP);
    }

    // -----------------------------------------------------------------------
    //  Legacy BenefitCatalogue helpers
    // -----------------------------------------------------------------------

    private BigDecimal computeTaxableBenefits(List<BenefitCatalogue> benefits) {
        return benefits.stream()
                .filter(b -> Boolean.TRUE.equals(b.getIsTaxable()))
                .map(b -> b.getMonthlyValue() != null ? b.getMonthlyValue() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal computeNonTaxableBenefits(List<BenefitCatalogue> benefits) {
        return benefits.stream()
                .filter(b -> Boolean.FALSE.equals(b.getIsTaxable()))
                .map(b -> b.getMonthlyValue() != null ? b.getMonthlyValue() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // -----------------------------------------------------------------------
    //  Result record
    // -----------------------------------------------------------------------

    public record PayrollResult(
            BigDecimal netInHand,
            BigDecimal netTaxable,
            BigDecimal taxableBase,
            BigDecimal gross,
            BigDecimal loadedCost,
            BigDecimal irppAmount,
            BigDecimal employeeCharges,
            BigDecimal employerCharges,
            BigDecimal rubriquesCredit,        // total CREDIT rubriques applied
            BigDecimal rubriquesDebit,         // total DEBIT rubriques applied
            BigDecimal employerShareRubriques, // employer contribution included in loadedCost
            int iterationsUsed,
            boolean convergenceOk,
            List<TopologicalEvaluator.EvaluatedRubrique> evaluatedRubriques,
            /** « Net garanti » items applied (meal voucher), with their gross-up breakdown. */
            List<NetGarantiLine> netGarantiLines,
            /** CNSS on the meal voucher excess (null: mode NONE or no voucher). */
            TrCnssExcess trCnssExcess,
            /** Variables des formules d'assemblage (valeurs finales du mois) ; vide pour un résultat construit à la main. */
            Map<String, BigDecimal> formulaVariables
    ) {
        public PayrollResult {
            if (formulaVariables == null || formulaVariables.isEmpty()) {
                formulaVariables = Map.of();
            } else {
                Map<String, BigDecimal> ordered = new LinkedHashMap<>();
                for (com.daf360.payroll.engine.formula.AssemblyFormulas.Variable var
                        : com.daf360.payroll.engine.formula.AssemblyFormulas.VARIABLES)
                    if (formulaVariables.containsKey(var.code())) ordered.put(var.code(), formulaVariables.get(var.code()));
                formulaVariables.forEach(ordered::putIfAbsent);
                formulaVariables = java.util.Collections.unmodifiableMap(ordered);
            }
        }

        /** Résultat sans variables de formules (compatibilité). */
        public PayrollResult(BigDecimal netInHand, BigDecimal netTaxable, BigDecimal taxableBase,
                             BigDecimal gross, BigDecimal loadedCost, BigDecimal irppAmount,
                             BigDecimal employeeCharges, BigDecimal employerCharges,
                             BigDecimal rubriquesCredit, BigDecimal rubriquesDebit,
                             BigDecimal employerShareRubriques, int iterationsUsed, boolean convergenceOk,
                             List<TopologicalEvaluator.EvaluatedRubrique> evaluatedRubriques,
                             List<NetGarantiLine> netGarantiLines, TrCnssExcess trCnssExcess) {
            this(netInHand, netTaxable, taxableBase, gross, loadedCost, irppAmount, employeeCharges,
                    employerCharges, rubriquesCredit, rubriquesDebit, employerShareRubriques,
                    iterationsUsed, convergenceOk, evaluatedRubriques, netGarantiLines, trCnssExcess, Map.of());
        }

        /**
         * The gross the engine was given (the « salaire brut » to type in): {@link #gross} — the payslip
         * BRUT — less the gains subject to social charges (PR PRES, PR TRANS, primes) and the meal-voucher
         * gross the engine added. Feed THIS back as an input gross, never {@link #gross}, or those items
         * are counted twice.
         */
        public BigDecimal baseGross() {
            BigDecimal fromFormulas = formulaVariables.get("SALAIRE_BASE");
            if (fromFormulas != null) return fromFormulas.setScale(SCALE, RoundingMode.HALF_UP);
            BigDecimal added = BigDecimal.ZERO;
            for (TopologicalEvaluator.EvaluatedRubrique er : evaluatedRubriques) {
                PayrollRubrique r = er.rubrique();
                if ("CREDIT".equals(r.getDirection()) && Boolean.TRUE.equals(r.getIsSubjectToSocialCharges()))
                    added = added.add(er.amount());
            }
            for (NetGarantiLine l : netGarantiLines) added = added.add(l.gross());
            return gross.subtract(added).setScale(SCALE, RoundingMode.HALF_UP);
        }

        /** Result without any « net garanti » item. */
        public PayrollResult(BigDecimal netInHand, BigDecimal netTaxable, BigDecimal taxableBase,
                             BigDecimal gross, BigDecimal loadedCost, BigDecimal irppAmount,
                             BigDecimal employeeCharges, BigDecimal employerCharges,
                             BigDecimal rubriquesCredit, BigDecimal rubriquesDebit,
                             BigDecimal employerShareRubriques, int iterationsUsed, boolean convergenceOk,
                             List<TopologicalEvaluator.EvaluatedRubrique> evaluatedRubriques) {
            this(netInHand, netTaxable, taxableBase, gross, loadedCost, irppAmount, employeeCharges,
                    employerCharges, rubriquesCredit, rubriquesDebit, employerShareRubriques,
                    iterationsUsed, convergenceOk, evaluatedRubriques, List.of(), null);
        }

        /** Result without the TR CNSS report. */
        public PayrollResult(BigDecimal netInHand, BigDecimal netTaxable, BigDecimal taxableBase,
                             BigDecimal gross, BigDecimal loadedCost, BigDecimal irppAmount,
                             BigDecimal employeeCharges, BigDecimal employerCharges,
                             BigDecimal rubriquesCredit, BigDecimal rubriquesDebit,
                             BigDecimal employerShareRubriques, int iterationsUsed, boolean convergenceOk,
                             List<TopologicalEvaluator.EvaluatedRubrique> evaluatedRubriques,
                             List<NetGarantiLine> netGarantiLines) {
            this(netInHand, netTaxable, taxableBase, gross, loadedCost, irppAmount, employeeCharges,
                    employerCharges, rubriquesCredit, rubriquesDebit, employerShareRubriques,
                    iterationsUsed, convergenceOk, evaluatedRubriques, netGarantiLines, null);
        }
    }

    /**
     * One « net garanti » item grossed up: {@code gross ≈ net + irppPart + cssPart (+ cnssExcessEmployee
     * when cnssApplied)}.
     *
     * @param net                guaranteed net (e.g. 198), withheld from the cash net (paid in vouchers)
     * @param irppPart           IRPP increase caused by the gross
     * @param cssPart            employee CSS increase caused by the gross
     * @param gross              amount added to the salary's gross (payslip line 600)
     * @param cnssExcessBase     days × (face value − CNSS-exempt part per day), 0 in mode NONE
     * @param cnssExcessEmployee employee CNSS on that excess for the month (applied or only accrued)
     * @param cnssExcessEmployer employer CNSS on that excess for the month (applied or only accrued)
     * @param cnssApplied        true in mode MONTHLY: the CNSS is on this payslip, the gross covers it
     * @param variables          variables and results of the TR formulas for this line
     */
    public record NetGarantiLine(PayrollRubrique rubrique, BigDecimal net,
                                 BigDecimal irppPart, BigDecimal cssPart, BigDecimal gross,
                                 BigDecimal cnssExcessBase, BigDecimal cnssExcessEmployee,
                                 BigDecimal cnssExcessEmployer, boolean cnssApplied,
                                 /** Variables and results of the TR formulas for this line (empty when built by hand). */
                                 Map<String, BigDecimal> variables) {
        public NetGarantiLine {
            variables = variables == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(variables));
        }
        public NetGarantiLine(PayrollRubrique rubrique, BigDecimal net, BigDecimal irppPart, BigDecimal cssPart,
                              BigDecimal gross, BigDecimal cnssExcessBase, BigDecimal cnssExcessEmployee,
                              BigDecimal cnssExcessEmployer, boolean cnssApplied) {
            this(rubrique, net, irppPart, cssPart, gross, cnssExcessBase, cnssExcessEmployee, cnssExcessEmployer,
                    cnssApplied, Map.of());
        }
        public NetGarantiLine(PayrollRubrique rubrique, BigDecimal net,
                              BigDecimal irppPart, BigDecimal cssPart, BigDecimal gross) {
            this(rubrique, net, irppPart, cssPart, gross, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, Map.of());
        }
    }

    /**
     * CNSS on the meal voucher part above the exempt amount per day, for the month simulated.
     *
     * @param mode                MONTHLY (on the payslip) or ACCRUED_YEAR_END (reported only)
     * @param exemptPerDay        CNSS-exempt part of the face value per day used (8)
     * @param excessBase          days × max(0, face value − exemptPerDay) of the month
     * @param employee            employee CNSS on the excess of the month
     * @param employer            employer CNSS on the excess of the month (always reported separately)
     * @param accruedEmployeeYtd  ACCRUED_YEAR_END: employee share accrued this year including this month
     *                            (« CNSS TR à régulariser »); MONTHLY: the prior accrued given, unchanged
     * @param accruedEmployerYtd  same for the employer share
     * @param settledEmployee     employee share deducted on this payslip by the December settlement, else 0
     * @param cnssBase            CNSS base of the payslip (salary social base, + the excess in MONTHLY)
     */
    public record TrCnssExcess(TrCnssExcessMode mode, BigDecimal exemptPerDay, BigDecimal excessBase,
                               BigDecimal employee, BigDecimal employer,
                               BigDecimal accruedEmployeeYtd, BigDecimal accruedEmployerYtd,
                               BigDecimal settledEmployee, BigDecimal cnssBase) {}
}

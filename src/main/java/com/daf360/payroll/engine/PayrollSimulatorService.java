package com.daf360.payroll.engine;

import com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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
 * <h3>« Net garanti » pay items (calc mode {@value #CALC_MODE_NET_GARANTI})</h3>
 * A fixed NET the employee receives in vouchers, grossed up on top of the salary — the Tunisian
 * meal voucher, rule read from the ARX payslips (« TICKETS RESTAURANTS » lines 600 / 800):
 * <pre>
 *   EXACT (default): Gross TR = smallest G with G − ΔIRPP(G) − ΔCSS(G) = net earned
 *   SAGE           : Gross TR = net + ΔIRPP(net) + ΔCSS(net)          (one pass)
 * </pre>
 * EXACT matches the April 2026 Sage payslips (full voucher: 332.76 vs 332.48–333.49). The net earned
 * is the configured amount (198) × voucher days / {@value #FULL_VOUCHER_DAYS} (all days by default);
 * the full configured amount is still withheld (« AVANCE TR »), so a short month lowers the cash net.
 * No CNSS (employee or employer) on the voucher: the CNSS base stays the salary without it. The
 * whole gross TR is added to the taxable base (IRPP and CSS), and the net is withheld from the
 * cash net, since it is paid in vouchers — so the cash net is the same as without the voucher.
 * A net→gross simulation therefore targets the cash net, exactly as without the voucher.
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
     * How the meal voucher (« net garanti ») gross is computed.
     * <ul>
     *   <li>{@code EXACT} (default): smallest gross that leaves exactly the net after IRPP and CSS —
     *       what the April 2026 Sage payslips show.</li>
     *   <li>{@code SAGE}: one pass — gross = net + the IRPP and CSS due on the net (the tax on that
     *       tax is not grossed up). Kept as an option; it matched one August payslip only.</li>
     * </ul>
     */
    public enum GrossUpMethod { SAGE, EXACT }

    /**
     * Tax-period options of a simulation (all optional).
     *
     * @param taxMonths       months of the tax year paid when no year-to-date is given (1–12, null = 12):
     *                        the salary is assumed constant over those months.
     * @param payMonth        month simulated (1–12). Used with {@code priorTaxableYtd}.
     * @param priorTaxableYtd taxable income already paid this year before {@code payMonth}. When given
     *                        (with payMonth), the year's income is projected like Sage does:
     *                        priorTaxableYtd + taxable × months left (payMonth..December), and the month
     *                        bears its share of the IRPP of that projected year.
     * @param grossUp         meal voucher gross-up method, null = {@link GrossUpMethod#EXACT}.
     * @param voucherDays     meal voucher days earned this month (null = {@value #FULL_VOUCHER_DAYS},
     *                        a full month): the net grossed up is amount × days / {@value #FULL_VOUCHER_DAYS}.
     */
    public record TaxOptions(Integer taxMonths, Integer payMonth, BigDecimal priorTaxableYtd,
                             GrossUpMethod grossUp, Integer voucherDays) {
        public static final TaxOptions DEFAULT = new TaxOptions(null, null, null, null, null);

        public TaxOptions(Integer taxMonths, Integer payMonth, BigDecimal priorTaxableYtd, GrossUpMethod grossUp) {
            this(taxMonths, payMonth, priorTaxableYtd, grossUp, null);
        }

        public static TaxOptions ofTaxMonths(Integer taxMonths) {
            return new TaxOptions(taxMonths, null, null, null, null);
        }

        /** Net earned for a voucher of the given configured amount. */
        BigDecimal voucherNet(BigDecimal amount) {
            if (voucherDays == null || voucherDays < 0) return amount;
            return amount.multiply(BigDecimal.valueOf(voucherDays))
                    .divide(BigDecimal.valueOf(FULL_VOUCHER_DAYS), SCALE, RoundingMode.HALF_UP);
        }

        /** True when the voucher earned equals the amount withheld (the cash net does not move). */
        boolean fullVoucher() {
            return voucherDays == null || voucherDays == FULL_VOUCHER_DAYS;
        }

        TaxPeriod period() {
            if (payMonth != null && payMonth >= 1 && payMonth <= 12
                    && priorTaxableYtd != null && priorTaxableYtd.signum() >= 0) {
                return new TaxPeriod(priorTaxableYtd, BigDecimal.valueOf(13L - payMonth));
            }
            return new TaxPeriod(BigDecimal.ZERO, months(taxMonths));
        }

        boolean exactGrossUp() {
            return grossUp != GrossUpMethod.SAGE;
        }
    }

    /**
     * The tax year as seen from the simulated month: taxable already paid this year ({@code prior})
     * and the months left including this one ({@code months}). Projected year = prior + taxable × months.
     */
    record TaxPeriod(BigDecimal prior, BigDecimal months) {}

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
        TaxOptions o = options != null ? options : TaxOptions.DEFAULT;
        return topDown(gross, ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, o.period(), o.exactGrossUp(), o, 0, true);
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
        TaxOptions o = options != null ? options : TaxOptions.DEFAULT;
        TaxPeriod months = o.period();
        boolean exact = o.exactGrossUp();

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
        // Fewer voucher days than a full month: the full amount is still withheld, so the cash net
        // moves — keep the items in while solving then too.
        List<PayrollRubrique> salaryRubriques = exact && o.fullVoucher()
                ? rubriques.stream().filter(r -> !isNetGaranti(r)).toList()
                : rubriques;

        ConvergenceEngine.Result cr;
        try {
            cr = convergenceEngine.solve(
                    gross -> topDown(gross, ps, rates, benefits, salaryRubriques, contractType, joursTravailes,
                                    isMarried, children, months, exact, o, 0, true)
                            .netInHand().subtract(targetNet),
                    targetNet.multiply(new BigDecimal("1.5")),
                    lo, hi,
                    tolerance, maxIter);
        } catch (ConvergenceException ex) {
            return topDown(ex.getLastEstimate(), ps, rates, benefits, rubriques,
                    contractType, joursTravailes, isMarried, children, months, exact, o, ex.getIterations(), false);
        }

        return topDown(cr.value(), ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, months, exact, o, cr.iterations(), cr.converged());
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
                                   int iterations,
                                   boolean convergenceOk) {

        // The convergence engine's raw iterate carries MathContext(20,...) precision — round
        // it once here so every downstream figure (and the gross reported in the result) is a
        // normal currency amount, not e.g. 242.7723279758915118027.
        gross = gross.setScale(SCALE, RoundingMode.HALF_UP);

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

        // Strata 2 — IRPP (annualized base2, see irppOn)
        Irpp irppCalc = irppOn(taxableBase, ps, isMarried, children, months);
        BigDecimal irpp = irppCalc.monthly();
        BigDecimal netTaxable = taxableBase;

        // TAXABLE_BASE2 charges (e.g. CSS): base = base2Rounded / 12, computed after IRPP,
        // never folded into the employeeCharges that reduced taxableBase above. Employee side
        // reduces net in hand directly below; employer side adds to employerCharges like any
        // other charge, for the loaded-cost total.
        Base2Charges base2Charges = base2Charges(irppCalc.base2Monthly(), base2Rates);
        BigDecimal base2EmployeeTotal = base2Charges.employee();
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
                .add(employerCharges)
                .add(employerShareTotal)
                .setScale(SCALE, RoundingMode.HALF_UP);

        // Reported employee charges include TAXABLE_BASE2 charges (e.g. CSS) for transparency,
        // even though only the ordinary portion reduced the IRPP base above.
        BigDecimal reportedEmployeeCharges = employeeCharges.add(base2EmployeeTotal);

        // « Net garanti » items (meal voucher): grossed up on top of the salary computed above.
        List<NetGarantiLine> netGarantiLines = new ArrayList<>();
        if (!netGaranti.isEmpty()) {
            BigDecimal runningTaxable = taxableBase;
            Irpp runningIrpp = irppCalc;
            Base2Charges runningBase2 = base2Charges;
            BigDecimal totalWithheld = BigDecimal.ZERO;
            BigDecimal totalNet = BigDecimal.ZERO, totalGross = BigDecimal.ZERO, totalCss = BigDecimal.ZERO;
            for (PayrollRubrique r : netGaranti) {
                BigDecimal withheld = r.getAmount() != null ? r.getAmount() : BigDecimal.ZERO;
                if (withheld.signum() <= 0) continue;
                BigDecimal net = options.voucherNet(withheld);
                totalWithheld = totalWithheld.add(withheld);

                BigDecimal lineGross = exactGrossUp
                        ? grossUp(net, runningTaxable, runningIrpp, runningBase2,
                                  ps, isMarried, children, months, base2Rates)
                        : grossUpOnePass(net, runningTaxable,
                                  ps, isMarried, children, months, base2Rates);
                BigDecimal nextTaxable = runningTaxable.add(lineGross);
                Irpp nextIrpp = irppOn(nextTaxable, ps, isMarried, children, months);
                Base2Charges nextBase2 = base2Charges(nextIrpp.base2Monthly(), base2Rates);
                BigDecimal irppPart = nextIrpp.monthly().subtract(runningIrpp.monthly());
                BigDecimal cssPart = nextBase2.employee().subtract(runningBase2.employee());

                netGarantiLines.add(new NetGarantiLine(r, net, irppPart, cssPart, lineGross));
                totalNet = totalNet.add(net);
                totalGross = totalGross.add(lineGross);
                totalCss = totalCss.add(cssPart);
                runningTaxable = nextTaxable;
                runningIrpp = nextIrpp;
                runningBase2 = nextBase2;
            }

            if (!netGarantiLines.isEmpty()) {
                BigDecimal base2ErDelta = runningBase2.employer().subtract(base2Charges.employer());
                BigDecimal irppDelta = runningIrpp.monthly().subtract(irpp);

                // No CNSS on the voucher: the whole gross is taxable, the net (paid in vouchers)
                // is withheld from the cash net — like the payslip's « TICKETS RESTAURANTS » retenue.
                gross = gross.add(totalGross);
                taxableBase = runningTaxable;
                netTaxable = runningTaxable;
                irpp = runningIrpp.monthly();
                reportedEmployeeCharges = reportedEmployeeCharges.add(totalCss);
                totalDebit = totalDebit.add(totalWithheld);
                employerCharges = employerCharges.add(base2ErDelta);
                // gross-up keeps the cash net unchanged (to the rounding of the IRPP base)
                netInHand = netInHand.add(totalGross).subtract(irppDelta).subtract(totalCss).subtract(totalWithheld)
                        .setScale(SCALE, RoundingMode.HALF_UP);
                loadedCost = loadedCost.add(totalGross).add(base2ErDelta);
            }
        }

        return new PayrollResult(
                netInHand, netTaxable, taxableBase, gross, loadedCost,
                irpp, reportedEmployeeCharges, employerCharges,
                taxableCredit.add(nonTaxableCredit), totalDebit, employerShareTotal,
                iterations, convergenceOk,
                eval.evaluatedRubriques(), List.copyOf(netGarantiLines));
    }

    /** Monthly IRPP and monthly base2 (CSS base) for a monthly taxable base. */
    private record Irpp(BigDecimal monthly, BigDecimal base2Monthly) {}

    /**
     * IRPP base ("base2"): project the year's taxable income, apply abattement + family deductions,
     * round up to the next whole currency unit — compute the annual IRPP, and give this month its
     * share of it (taxable of the month / projected year). IRPP brackets are annual values;
     * {@code taxableBase} is monthly. Projected year = {@code period.prior} (already paid this year)
     * + taxable × {@code period.months} (months left including this one) — the method read from the
     * Sage payslips. With no prior and 12 months this is the plain « monthly × 12, then ÷ 12 ».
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
        BigDecimal base2Rounded = base2.setScale(0, RoundingMode.CEILING);

        BigDecimal annualIrpp = irppCalculator.compute(ps.getIrppBrackets(), base2Rounded);
        if (annualBase.signum() <= 0) return new Irpp(BigDecimal.ZERO, BigDecimal.ZERO);
        return new Irpp(
                annualIrpp.multiply(taxableBase).divide(annualBase, SCALE, RoundingMode.HALF_UP),
                base2Rounded.multiply(taxableBase).divide(annualBase, SCALE, RoundingMode.HALF_UP));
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
            BigDecimal cssDelta = base2Charges(irppAfter.base2Monthly(), base2Rates).employee()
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
        BigDecimal projectedYear = months.prior().add(taxable.multiply(months.months()));
        TaxPeriod frozen = new TaxPeriod(BigDecimal.ZERO,
                projectedYear.divide(taxable, 10, RoundingMode.HALF_UP));
        Irpp before = irppOn(taxable, ps, isMarried, children, frozen);
        Irpp after = irppOn(taxable.add(net), ps, isMarried, children, frozen);
        BigDecimal cssDelta = base2Charges(after.base2Monthly(), base2Rates).employee()
                .subtract(base2Charges(before.base2Monthly(), base2Rates).employee());
        return net.add(after.monthly().subtract(before.monthly())).add(cssDelta)
                .setScale(SCALE, RoundingMode.HALF_UP);
    }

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
            List<NetGarantiLine> netGarantiLines
    ) {
        /** Result without any « net garanti » item. */
        public PayrollResult(BigDecimal netInHand, BigDecimal netTaxable, BigDecimal taxableBase,
                             BigDecimal gross, BigDecimal loadedCost, BigDecimal irppAmount,
                             BigDecimal employeeCharges, BigDecimal employerCharges,
                             BigDecimal rubriquesCredit, BigDecimal rubriquesDebit,
                             BigDecimal employerShareRubriques, int iterationsUsed, boolean convergenceOk,
                             List<TopologicalEvaluator.EvaluatedRubrique> evaluatedRubriques) {
            this(netInHand, netTaxable, taxableBase, gross, loadedCost, irppAmount, employeeCharges,
                    employerCharges, rubriquesCredit, rubriquesDebit, employerShareRubriques,
                    iterationsUsed, convergenceOk, evaluatedRubriques, List.of());
        }
    }

    /**
     * One « net garanti » item grossed up: {@code gross ≈ net + irppPart + cssPart}.
     *
     * @param net      guaranteed net (e.g. 198), withheld from the cash net (paid in vouchers)
     * @param irppPart IRPP increase caused by the gross
     * @param cssPart  employee CSS increase caused by the gross
     * @param gross    amount added to the salary's gross (and to the taxable base — no CNSS)
     */
    public record NetGarantiLine(PayrollRubrique rubrique, BigDecimal net,
                                 BigDecimal irppPart, BigDecimal cssPart, BigDecimal gross) {}
}

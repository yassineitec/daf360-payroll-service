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
 * A fixed NET the employee must receive, grossed up on top of the salary — the Tunisian meal
 * voucher, rule validated by the payroll team on 2026-11-30:
 * <pre>
 *   Gross TR = net + (1) IRPP on net + (2) employer CNSS on net + (3) employee CNSS on (net − exempt)
 *   e.g. net 198, exempt 176 (amount / cnssEeExemptAmount of the pay item)
 * </pre>
 * (1) is the IRPP increase caused by adding the net to the taxable base (employee's own bracket,
 * abattement included). (2) and (3) use the {@value #CNSS_CHARGE_CODE} line only (no accident du
 * travail). CSS is NOT part of (1): it stays computed on the whole taxable base, so the net rises
 * by slightly less than the voucher. The salary itself is computed exactly as without the voucher
 * — no charge is recomputed on the voucher's gross — and a net→gross simulation targets the
 * SALARY net, the voucher coming on top.
 */
@Service
public class PayrollSimulatorService {

    /** Pay item calc mode: a guaranteed net grossed up on top of the salary (meal voucher). */
    public static final String CALC_MODE_NET_GARANTI = "NET_GARANTI";
    /** Social charge line whose rates give (2) and (3) of a « net garanti » pay item. */
    static final String CNSS_CHARGE_CODE = "CNSS";

    private static final int SCALE = 4;
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);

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
        return topDown(gross, ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, 0, true);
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

        // The target is the SALARY net: « net garanti » items (meal voucher) are left out while
        // solving and come on top in the final pass — they never change the base gross found.
        List<PayrollRubrique> salaryRubriques = rubriques.stream().filter(r -> !isNetGaranti(r)).toList();

        ConvergenceEngine.Result cr;
        try {
            cr = convergenceEngine.solve(
                    gross -> topDown(gross, ps, rates, benefits, salaryRubriques, contractType, joursTravailes,
                                    isMarried, children, 0, true)
                            .netInHand().subtract(targetNet),
                    targetNet.multiply(new BigDecimal("1.5")),
                    lo, hi,
                    tolerance, maxIter);
        } catch (ConvergenceException ex) {
            return topDown(ex.getLastEstimate(), ps, rates, benefits, rubriques,
                    contractType, joursTravailes, isMarried, children, ex.getIterations(), false);
        }

        return topDown(cr.value(), ps, rates, benefits, rubriques, contractType, joursTravailes,
                isMarried, children, cr.iterations(), cr.converged());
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
        // applyNetGaranti. Kept out of the evaluator, which would value them at 0.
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
        Irpp irppCalc = irppOn(taxableBase, ps, isMarried, children);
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
            SocialChargeRate cnss = ordinaryRates.stream()
                    .filter(r -> contractType.equals(r.getContractType()))
                    .filter(r -> CNSS_CHARGE_CODE.equalsIgnoreCase(r.getChargeCode()))
                    .findFirst().orElse(null);
            BigDecimal cnssEeRate = cnss != null && cnss.getEmployeeRate() != null ? cnss.getEmployeeRate() : BigDecimal.ZERO;
            BigDecimal cnssErRate = cnss != null && cnss.getEmployerRate() != null ? cnss.getEmployerRate() : BigDecimal.ZERO;

            BigDecimal runningTaxable = taxableBase;
            BigDecimal runningIrpp = irpp;
            BigDecimal totalNet = BigDecimal.ZERO, totalGross = BigDecimal.ZERO, totalDeductions = BigDecimal.ZERO;
            for (PayrollRubrique r : netGaranti) {
                BigDecimal net = r.getAmount() != null ? r.getAmount() : BigDecimal.ZERO;
                if (net.signum() <= 0) continue;
                BigDecimal exempt = r.getCnssEeExemptAmount() != null
                        ? r.getCnssEeExemptAmount().max(BigDecimal.ZERO).min(net) : BigDecimal.ZERO;

                // (1) IRPP increase from adding the net to the taxable base (own bracket, abattement included)
                BigDecimal nextTaxable = runningTaxable.add(net);
                BigDecimal nextIrpp = irppOn(nextTaxable, ps, isMarried, children).monthly();
                BigDecimal irppPart = nextIrpp.subtract(runningIrpp);
                // (2) employer CNSS on the whole net, (3) employee CNSS on the non-exempt part
                BigDecimal erPart = net.multiply(cnssErRate).setScale(SCALE, RoundingMode.HALF_UP);
                BigDecimal eePart = net.subtract(exempt).multiply(cnssEeRate).setScale(SCALE, RoundingMode.HALF_UP);
                BigDecimal lineGross = net.add(irppPart).add(erPart).add(eePart);

                netGarantiLines.add(new NetGarantiLine(r, net, exempt, irppPart, erPart, eePart, lineGross));
                totalNet = totalNet.add(net);
                totalGross = totalGross.add(lineGross);
                totalDeductions = totalDeductions.add(erPart).add(eePart);
                runningTaxable = nextTaxable;
                runningIrpp = nextIrpp;
            }

            if (!netGarantiLines.isEmpty()) {
                // CSS (TAXABLE_BASE2) stays on the whole taxable base, voucher included — the rule
                // grosses up IRPP only, so this small increase lowers the net.
                Base2Charges withVoucher = base2Charges(irppOn(runningTaxable, ps, isMarried, children).base2Monthly(), base2Rates);
                BigDecimal base2EeDelta = withVoucher.employee().subtract(base2Charges.employee());
                BigDecimal base2ErDelta = withVoucher.employer().subtract(base2Charges.employer());

                gross = gross.add(totalGross);
                taxableBase = runningTaxable;
                netTaxable = runningTaxable;
                irpp = runningIrpp;
                // (2) is deducted from the voucher's gross like (3): reporting it with the employee
                // deductions keeps gross − employee charges − IRPP = net.
                reportedEmployeeCharges = reportedEmployeeCharges.add(totalDeductions).add(base2EeDelta);
                employerCharges = employerCharges.add(base2ErDelta);
                netInHand = netInHand.add(totalNet).subtract(base2EeDelta);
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
     * IRPP base ("base2"): annualize, apply abattement + family deductions, round up to the next
     * whole currency unit — then compute IRPP annually and divide back to a monthly amount.
     * IRPP brackets are annual values; {@code taxableBase} is monthly.
     */
    private Irpp irppOn(BigDecimal taxableBase, ParameterSet ps, Boolean isMarried, Integer children) {
        BigDecimal annualBase = taxableBase.multiply(TWELVE);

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
        return new Irpp(annualIrpp.divide(TWELVE, SCALE, RoundingMode.HALF_UP),
                base2Rounded.divide(TWELVE, SCALE, RoundingMode.HALF_UP));
    }

    private record Base2Charges(BigDecimal employee, BigDecimal employer) {}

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
     * One « net garanti » item grossed up: {@code gross = net + irppPart + employerCnssPart + employeeCnssPart}.
     *
     * @param net              guaranteed net (e.g. 198)
     * @param cnssEeExempt     part of it exempt from employee CNSS (e.g. 176)
     * @param irppPart         (1) IRPP caused by the net
     * @param employerCnssPart (2) employer CNSS on the net
     * @param employeeCnssPart (3) employee CNSS on net − exempt
     * @param gross            amount added to the salary's gross
     */
    public record NetGarantiLine(PayrollRubrique rubrique, BigDecimal net, BigDecimal cnssEeExempt,
                                 BigDecimal irppPart, BigDecimal employerCnssPart,
                                 BigDecimal employeeCnssPart, BigDecimal gross) {}
}

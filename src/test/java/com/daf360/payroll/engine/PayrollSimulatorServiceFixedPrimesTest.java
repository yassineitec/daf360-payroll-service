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
 * Fixed monthly primes of every Tunisian payslip (PR PRES 2.080, PR TRANS 36.112): subject to CNSS and IRPP, part of
 * the payslip BRUT and of the employer cost; the gross typed in is the BASE. Synthetic amounts.
 *
 * Default meal-voucher rule = the Sage rule read from the 2026 payroll journal (synthetic amounts here):
 * the contract net N is paid; the salary gross is found by bisection on [N, 2N] (salary-only cash net just
 * under N), the voucher gross by bisection on [0, N] (cash net just under N), then the net is rounded up.
 */
class PayrollSimulatorServiceFixedPrimesTest {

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

    private static PayrollRubrique prime(String code, String amount) {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode(code);
        r.setLabelFr(code);
        r.setNature("PRIME");
        r.setCalcMode("FIXE_MENSUEL");
        r.setAmount(new BigDecimal(amount));
        r.setDirection("CREDIT");
        r.setIsSubjectToSocialCharges(true);
        r.setIsSubjectToIrpp(true);
        r.setIsActive(true);
        return r;
    }

    private static final BigDecimal PRIMES = new BigDecimal("38.192");

    private static List<PayrollRubrique> withPrimes() {
        return List.of(prime("PR_PRES", "2.080"), prime("PR_TRANS", "36.112"), tr());
    }

    private PayrollResult gross(String g, List<PayrollRubrique> rubriques) {
        return simulator.computeFromGross(new BigDecimal(g), tunisia(), rates(), List.of(), rubriques, "CDI", 22,
                false, 0, TaxOptions.DEFAULT);
    }

    @Test
    @DisplayName("Brut → net : BASE + primes fixes = le même bulletin que le total saisi sans rubrique")
    void grossToNet_primesOnTopOfTheBase() {
        PayrollResult withRubriques = gross("9689.769", withPrimes());
        PayrollResult total = gross("9727.961", List.of(tr()));
        assertThat(withRubriques.netInHand()).isCloseTo(total.netInHand(), within(new BigDecimal("0.001")));
        assertThat(withRubriques.irppAmount()).isCloseTo(total.irppAmount(), within(new BigDecimal("0.001")));
        assertThat(withRubriques.employeeCharges()).isCloseTo(total.employeeCharges(), within(new BigDecimal("0.001")));
        assertThat(withRubriques.employerCharges()).isCloseTo(total.employerCharges(), within(new BigDecimal("0.001")));
        // the payslip BRUT and the employer cost include the primes
        assertThat(withRubriques.gross()).isCloseTo(total.gross(), within(new BigDecimal("0.001")));
        assertThat(withRubriques.loadedCost()).isCloseTo(total.loadedCost(), within(new BigDecimal("0.001")));
        // the gross typed in comes back without the primes nor the meal voucher
        assertThat(withRubriques.baseGross()).isEqualByComparingTo("9689.769");
        assertThat(total.baseGross()).isEqualByComparingTo("9727.961");
    }

    @Test
    @DisplayName("Net → brut (Sage) : la dichotomie porte sur le total BASE + primes, la BASE = ce total − 38,192")
    void netToGross_bisectsTheSalaryTotal() {
        PayrollResult withRubriques = simulator.computeFromNet(new BigDecimal("5900"), tunisia(), rates(), List.of(),
                withPrimes(), "CDI", 22, false, 0, TaxOptions.DEFAULT);
        PayrollResult total = simulator.computeFromNet(new BigDecimal("5900"), tunisia(), rates(), List.of(),
                List.of(tr()), "CDI", 22, false, 0, TaxOptions.DEFAULT);
        assertThat(withRubriques.convergenceOk()).isTrue();
        assertThat(withRubriques.gross()).isCloseTo(total.gross(), within(new BigDecimal("0.001")));
        assertThat(withRubriques.netInHand()).isCloseTo(total.netInHand(), within(new BigDecimal("0.001")));
        assertThat(withRubriques.baseGross()).isCloseTo(total.baseGross().subtract(PRIMES), within(new BigDecimal("0.001")));
    }

    @Test
    @DisplayName("Coût employeur : un gain sans part configurée est payé en entier par l'employeur ; avec parts, inchangé")
    void loadedCost_creditsPaidByTheEmployer() {
        PayrollRubrique indemnity = prime("INDEMNITE", "100");
        indemnity.setIsSubjectToSocialCharges(false);
        indemnity.setIsSubjectToIrpp(false);
        PayrollResult with = gross("3000", List.of(indemnity));
        PayrollResult without = gross("3000", List.of());
        assertThat(with.loadedCost().subtract(without.loadedCost())).isEqualByComparingTo("100");
        assertThat(with.gross()).isEqualByComparingTo(without.gross());   // not subject to social charges: not in BRUT

        PayrollRubrique shared = prime("SHARED", "100");
        shared.setEmployeeSharePct(BigDecimal.ONE);
        PayrollResult sharedResult = gross("3000", List.of(shared));
        PayrollResult sharedBase = gross("3100", List.of());
        // configured shares keep their former reading: employer share 0 % → no cost beyond the charges
        assertThat(sharedResult.loadedCost()).isEqualByComparingTo(sharedBase.loadedCost().subtract(new BigDecimal("100")));
    }
}

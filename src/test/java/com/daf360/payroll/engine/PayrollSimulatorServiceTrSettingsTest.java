package com.daf360.payroll.engine;

import com.daf360.payroll.engine.PayrollSimulatorService.*;
import com.daf360.payroll.engine.formula.TrFormulas;
import com.daf360.payroll.modules.parameterset.entity.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;

class PayrollSimulatorServiceTrSettingsTest {

    private final PayrollSimulatorService simulator = new PayrollSimulatorService(
            new IrppCalculatorService(new ObjectMapper()), new ConvergenceEngine(),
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
    private static final PayrollRubrique TR = tr198();

    private static PayrollRubrique tr198() {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("TICKETS_RESTO"); r.setLabelFr("Tickets restaurant"); r.setNature("AVANTAGE");
        r.setCalcMode("NET_GARANTI"); r.setAmount(new BigDecimal("198")); r.setDirection("CREDIT");
        r.setIsSubjectToIrpp(true); r.setIsSubjectToSocialCharges(false); r.setIsActive(true);
        return r;
    }

    private PayrollResult gross(ParameterSet ps, TaxOptions o) {
        return simulator.computeFromGross(new BigDecimal("1768.173"), ps, rates(), List.of(), List.of(TR),
                "CDI", 22, false, 0, o);
    }

    private static PayrollTrSettings settings(String method, Integer days, String face, String mode) {
        PayrollTrSettings s = new PayrollTrSettings();
        s.setGrossUpMethod(method); s.setFullMonthDays(days);
        s.setFaceValuePerDay(face == null ? null : new BigDecimal(face)); s.setCnssExcessMode(mode);
        return s;
    }

    @Test void noRowMeansTodaysResult() {
        ParameterSet noRow = tunisia();
        ParameterSet nullRow = tunisia(); nullRow.setTrSettingsRows(Set.of(settings(null, null, null, null)));
        PayrollResult a = gross(noRow, TaxOptions.DEFAULT), b = gross(nullRow, TaxOptions.DEFAULT);
        assertThat(b.netInHand()).isEqualByComparingTo(a.netInHand());
        assertThat(b.gross()).isEqualByComparingTo(a.gross());
        assertThat(b.loadedCost()).isEqualByComparingTo(a.loadedCost());
        assertThat(b.irppAmount()).isEqualByComparingTo(a.irppAmount());
        NetGarantiLine la = a.netGarantiLines().get(0), lb = b.netGarantiLines().get(0);
        assertThat(lb.gross()).isEqualByComparingTo(la.gross());
        assertThat(lb.net()).isEqualByComparingTo(la.net());
        assertThat(lb.cnssExcessBase()).isEqualByComparingTo(la.cnssExcessBase());
    }

    @Test void savedMethodIsUsedWhenRequestHasNone() {
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", null, null, null)));
        PayrollResult saved = gross(ps, TaxOptions.DEFAULT);
        PayrollResult explicit = gross(tunisia(), new TaxOptions(null, null, null, GrossUpMethod.EXACT));
        assertThat(saved.netGarantiLines().get(0).gross()).isEqualByComparingTo(explicit.netGarantiLines().get(0).gross());
    }

    @Test void requestFieldWinsOverSavedSetting() {
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", null, null, null)));
        PayrollResult r = gross(ps, new TaxOptions(null, null, null, GrossUpMethod.ONE_PASS));
        PayrollResult onePass = gross(tunisia(), new TaxOptions(null, null, null, GrossUpMethod.ONE_PASS));
        assertThat(r.netGarantiLines().get(0).gross()).isEqualByComparingTo(onePass.netGarantiLines().get(0).gross());
    }

    @Test void fullMonthDaysDrivesDefaultFaceValue() {
        // 198 over 18 days a month = 11 / day; 22 voucher days → net 242 (EXACT: net = days × face value, withheld = 198)
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", 18, null, null)));
        PayrollResult r = gross(ps, new TaxOptions(null, null, null, null, 22));
        assertThat(r.netGarantiLines().get(0).net()).isEqualByComparingTo("242");
        // full month of 18 days: net = configured amount
        PayrollResult full = gross(ps, TaxOptions.DEFAULT);
        assertThat(full.netGarantiLines().get(0).net()).isEqualByComparingTo("198");
    }

    @Test void savedCnssModeMonthlyAddsTheExcessCnssToTheGross() {
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", null, null, "MONTHLY")));
        NetGarantiLine l = gross(ps, TaxOptions.DEFAULT).netGarantiLines().get(0);
        assertThat(l.cnssApplied()).isTrue();
        assertThat(l.cnssExcessBase()).isEqualByComparingTo("22");
    }

    @Test void computeFromNetWithSavedFullMonthDaysTreatsThemAsFullVoucher() {
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", 18, null, null)));
        PayrollResult r = simulator.computeFromNet(new BigDecimal("1500"), ps, rates(), List.of(), List.of(TR),
                "CDI", 22, false, 0, new TaxOptions(null, null, null, null, 18));
        assertThat(r.netGarantiLines().get(0).net()).isEqualByComparingTo("198");
    }
}

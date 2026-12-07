package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.engine.ConvergenceEngine;
import com.daf360.payroll.engine.FormulaEvaluatorService;
import com.daf360.payroll.engine.IrppCalculatorService;
import com.daf360.payroll.engine.PayrollSimulatorService;
import com.daf360.payroll.engine.TopologicalEvaluator;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.daf360.payroll.modules.simulation.dto.SimulationRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** API names of the meal voucher (TR) settings and the report stored with the simulation lines. */
class SimulationTrRuleWiringTest {

    @Test
    @DisplayName("Requête : payrollMonth / ytdImposablePaid / trGrossMethod acceptés, réglages TR lus")
    void requestAliases() throws Exception {
        SimulationRequest r = new ObjectMapper().readValue("""
                {"paysId":179,"mode":"BRUT_TO_NET","inputGross":1768.173,
                 "payrollMonth":8,"ytdImposablePaid":1458.02,"trGrossMethod":"EXACT",
                 "trFaceValuePerDay":9,"cnssExemptPerDay":8,"cnssOnTrExcessMode":"MONTHLY",
                 "settleTrCnssInDecember":true,"priorTrCnssAccruedEmployee":2.13,"priorTrCnssAccruedEmployer":3.87}
                """, SimulationRequest.class);
        assertThat(r.payMonth()).isEqualTo(8);
        assertThat(r.priorTaxableYtd()).isEqualByComparingTo("1458.02");
        assertThat(r.voucherGrossUp()).isEqualTo("EXACT");
        assertThat(r.trFaceValuePerDay()).isEqualByComparingTo("9");
        assertThat(r.cnssExemptPerDay()).isEqualByComparingTo("8");
        assertThat(r.cnssOnTrExcessMode()).isEqualTo("MONTHLY");
        assertThat(r.settleTrCnssInDecember()).isTrue();
        assertThat(r.priorTrCnssAccruedEmployee()).isEqualByComparingTo("2.13");
        assertThat(r.priorTrCnssAccruedEmployer()).isEqualByComparingTo("3.87");

        SimulationRequest old = new ObjectMapper().readValue(
                "{\"paysId\":179,\"payMonth\":8,\"priorTaxableYtd\":10,\"voucherGrossUp\":\"SAGE\"}", SimulationRequest.class);
        assertThat(old.payMonth()).isEqualTo(8);
        assertThat(old.priorTaxableYtd()).isEqualByComparingTo("10");
        assertThat(old.voucherGrossUp()).isEqualTo("SAGE");
    }

    @Test
    @DisplayName("Lignes enregistrées : la ligne TR porte la CNSS du dépassement et le rapport « à régulariser »")
    @SuppressWarnings("unchecked")
    void storedLinesCarryTheReport() {
        PayrollSimulatorService sim = new PayrollSimulatorService(new IrppCalculatorService(new ObjectMapper()),
                new ConvergenceEngine(), new TopologicalEvaluator(new FormulaEvaluatorService()));
        ParameterSet ps = new ParameterSet();
        ps.setIrppBrackets("[{\"lower\":0,\"upper\":5000,\"rate\":0},{\"lower\":5000,\"upper\":null,\"rate\":0.15}]");
        ps.setAbattementRatePct(new BigDecimal("0.10"));
        ps.setAbattementAnnualCap(new BigDecimal("2000"));
        SocialChargeRate cnss = new SocialChargeRate();
        cnss.setContractType("CDI");
        cnss.setChargeCode("CNSS");
        cnss.setChargeLabel("CNSS");
        cnss.setEmployeeRate(new BigDecimal("0.0968"));
        cnss.setEmployerRate(new BigDecimal("0.1657"));
        cnss.setBaseCalculation("GROSS");
        cnss.setEvalOrder(0);
        PayrollRubrique tr = new PayrollRubrique();
        tr.setCode("TICKETS_RESTO");
        tr.setLabelFr("Tickets restaurant");
        tr.setNature("AVANTAGE");
        tr.setCalcMode(PayrollSimulatorService.CALC_MODE_NET_GARANTI);
        tr.setAmount(new BigDecimal("198"));
        tr.setDirection("CREDIT");
        tr.setIsActive(true);

        PayrollSimulatorService.PayrollResult r = sim.computeFromGross(new BigDecimal("1768.173"), ps, List.of(cnss),
                List.of(), List.of(tr), "CDI", 22, false, 0, PayrollSimulatorService.TaxOptions.DEFAULT);
        List<Map<String, Object>> lines = SimulationRubriqueLines.of(r);
        Map<String, Object> line = lines.get(0);
        assertThat((BigDecimal) line.get("cnssExcessBase")).isEqualByComparingTo("22");
        assertThat((BigDecimal) line.get("cnssExcessEmployee")).isEqualByComparingTo("2.1296");
        assertThat(line.get("cnssApplied")).isEqualTo(false);
        Map<String, Object> report = (Map<String, Object>) line.get("trCnssExcess");
        assertThat(report.get("mode")).isEqualTo("ACCRUED_YEAR_END");
        assertThat((BigDecimal) report.get("accruedEmployeeYtd")).isEqualByComparingTo("2.1296");
        assertThat((BigDecimal) report.get("employer")).isEqualByComparingTo("3.6454");
    }
}

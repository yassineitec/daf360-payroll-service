package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.engine.PayrollSimulatorService;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lines stored in {@code simulation_results.rubriques_applied} (JSON), shared by the individual
 * and cohort simulations: ordinary pay items with their amount, then « net garanti » items (meal
 * voucher) whose {@code amount} is the gross added to the salary, with the gross-up breakdown
 * ({@code net}, {@code irppPart}, {@code cssPart}, and the CNSS on the part above the exempt amount
 * per day: {@code cnssExcess*}, plus the month / year-to-date report {@code trCnssExcess}).
 */
final class SimulationRubriqueLines {

    private SimulationRubriqueLines() {}

    static List<Map<String, Object>> of(PayrollSimulatorService.PayrollResult result) {
        List<Map<String, Object>> lines = new ArrayList<>();
        result.evaluatedRubriques().forEach(er -> {
            Map<String, Object> m = base(er.rubrique());
            m.put("amount", er.amount());
            lines.add(m);
        });
        result.netGarantiLines().forEach(l -> {
            Map<String, Object> m = base(l.rubrique());
            m.put("amount",   l.gross());
            m.put("net",      l.net());
            m.put("irppPart", l.irppPart());
            m.put("cssPart",  l.cssPart());
            if (l.cnssExcessBase().signum() > 0) {
                m.put("cnssExcessBase",     l.cnssExcessBase());
                m.put("cnssExcessEmployee", l.cnssExcessEmployee());
                m.put("cnssExcessEmployer", l.cnssExcessEmployer());
                m.put("cnssApplied",        l.cnssApplied());
            }
            lines.add(m);
        });
        // CNSS on the meal voucher excess (« CNSS TR à régulariser »): on the first voucher line.
        PayrollSimulatorService.TrCnssExcess tr = result.trCnssExcess();
        if (tr != null) {
            Map<String, Object> report = new HashMap<>();
            report.put("mode",               tr.mode().name());
            report.put("exemptPerDay",       tr.exemptPerDay());
            report.put("excessBase",         tr.excessBase());
            report.put("employee",           tr.employee());
            report.put("employer",           tr.employer());
            report.put("accruedEmployeeYtd", tr.accruedEmployeeYtd());
            report.put("accruedEmployerYtd", tr.accruedEmployerYtd());
            report.put("settledEmployee",    tr.settledEmployee());
            report.put("cnssBase",           tr.cnssBase());
            lines.stream().filter(m -> PayrollSimulatorService.CALC_MODE_NET_GARANTI.equals(m.get("calcMode")))
                    .findFirst().ifPresent(m -> m.put("trCnssExcess", report));
        }
        return lines;
    }

    private static Map<String, Object> base(PayrollRubrique r) {
        Map<String, Object> m = new HashMap<>();
        m.put("code",      r.getCode());
        m.put("labelFr",   r.getLabelFr());
        m.put("labelEn",   r.getLabelEn());
        m.put("nature",    r.getNature());
        m.put("calcMode",  r.getCalcMode());
        m.put("direction", r.getDirection());
        // part of the payslip BRUT on top of the gross typed in (PR PRES, PR TRANS…): lets a screen get back
        // to the gross typed in (gross − these lines − the meal voucher)
        m.put("subjectToSocialCharges", Boolean.TRUE.equals(r.getIsSubjectToSocialCharges()));
        return m;
    }
}

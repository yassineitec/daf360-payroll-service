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
 * ({@code net}, {@code irppPart}, {@code employerCnssPart}, {@code employeeCnssPart}).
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
            m.put("amount",           l.gross());
            m.put("net",              l.net());
            m.put("cnssEeExempt",     l.cnssEeExempt());
            m.put("irppPart",         l.irppPart());
            m.put("employerCnssPart", l.employerCnssPart());
            m.put("employeeCnssPart", l.employeeCnssPart());
            lines.add(m);
        });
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
        return m;
    }
}

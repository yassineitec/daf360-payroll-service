package com.daf360.payroll.modules.parameterset.entity;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;

class ParameterSetTrTest {
    @Test void trSettingsAndCustomTrFormulas() {
        ParameterSet ps = new ParameterSet();
        assertThat(ps.trSettings()).isNull();
        PayrollTrSettings s = new PayrollTrSettings();
        s.setGrossUpMethod("EXACT");
        ps.setTrSettingsRows(Set.of(s));
        assertThat(ps.trSettings().getGrossUpMethod()).isEqualTo("EXACT");

        PayrollFormula net = new PayrollFormula(); net.setCode("NET"); net.setExpression("1");
        PayrollFormula tr = new PayrollFormula(); tr.setCode("TR_NET"); tr.setExpression("TR_JOURS * 10");
        ps.setFormulas(List.of(net, tr));
        assertThat(ps.customFormulas()).containsOnlyKeys("NET");
        assertThat(ps.customTrFormulas()).containsOnlyKeys("TR_NET");
    }
}

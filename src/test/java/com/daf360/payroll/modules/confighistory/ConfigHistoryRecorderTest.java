package com.daf360.payroll.modules.confighistory;

import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder.Change;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The before → after of a configuration save: changed fields, added / removed / changed rows. */
class ConfigHistoryRecorderTest {

    private static Map<String, String> row(String key, String label, String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("_key", key);
        m.put("_label", label);
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static Map<String, String> visible(Map<String, String> r) {
        Map<String, String> m = new LinkedHashMap<>(r);
        m.keySet().removeIf(k -> k.startsWith("_"));
        return m;
    }

    @Test
    void diff_keepsOnlyTheFieldsThatChanged() {
        Map<String, String> before = new LinkedHashMap<>(Map.of("maxInstallments", "3", "currency", "TND"));
        Map<String, String> after  = new LinkedHashMap<>(Map.of("maxInstallments", "6", "currency", "TND"));

        assertThat(ConfigHistoryRecorder.diff(before, after))
                .containsExactly(new Change("maxInstallments", null, "3", "6"));
    }

    @Test
    void diffRows_tellsWhichRowChanged_andAddedOrRemovedRows() {
        List<Map<String, String>> before = List.of(
                row("CDI|CNSS", "CNSS (CDI)", "employeeRate", "9.18", "employerRate", "16.57"),
                row("CDI|ACCIDENT", "Accident (CDI)", "employerRate", "0.4"));
        List<Map<String, String>> after = List.of(
                row("CDI|CNSS", "CNSS (CDI)", "employeeRate", "9.68", "employerRate", "16.57"),
                row("CDI|FOPROLOS", "FOPROLOS (CDI)", "employerRate", "1"));

        List<Change> changes = ConfigHistoryRecorder.diffRows(before, after,
                m -> m.get("_key"), m -> m.get("_label"), ConfigHistoryRecorderTest::visible);

        assertThat(changes).containsExactly(
                new Change("employeeRate", "CNSS (CDI)", "9.18", "9.68"),
                new Change("ROW_ADDED", "FOPROLOS (CDI)", null, "{\"employerRate\":\"1\"}"),
                new Change("ROW_REMOVED", "Accident (CDI)", "{\"employerRate\":\"0.4\"}", null));
    }

    @Test
    void identicalLists_giveNoChange() {
        List<Map<String, String>> same = List.of(row("A", "A", "rate", "1"));
        assertThat(ConfigHistoryRecorder.diffRows(same, same,
                m -> m.get("_key"), m -> m.get("_label"), ConfigHistoryRecorderTest::visible)).isEmpty();
    }

    @Test
    void irppScale_isComparedBracketByBracket() {
        var before = com.daf360.payroll.modules.parameterset.service.ParameterSetServiceTestAccess.brackets(
                "[{\"lower\":0,\"upper\":5000,\"rate\":0},{\"lower\":5000,\"upper\":null,\"rate\":26}]");
        var after = com.daf360.payroll.modules.parameterset.service.ParameterSetServiceTestAccess.brackets(
                "[{\"lower\":0,\"upper\":5000,\"rate\":0},{\"lower\":5000,\"upper\":null,\"rate\":28}]");

        assertThat(ConfigHistoryRecorder.diffRows(before, after,
                m -> m.get("_key"), m -> m.get("_label"), ConfigHistoryRecorderTest::visible))
                .containsExactly(new Change("bracketRate", "#2", "26", "28"));
    }
}

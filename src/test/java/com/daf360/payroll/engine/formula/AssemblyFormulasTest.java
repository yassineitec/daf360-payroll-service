package com.daf360.payroll.engine.formula;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

class AssemblyFormulasTest {

    @Test void defaultsAreValid() {
        for (String code : AssemblyFormulas.CODES)
            assertThat(AssemblyFormulas.validate(code, AssemblyFormulas.defaultOf(code))).isEmpty();
    }

    @Test void unknownVariableIsRejected() {
        assertThat(AssemblyFormulas.validate("NET", "BASE_IMPOSABLE - FOO")).anyMatch(e -> e.contains("FOO"));
    }

    @Test void forwardReferenceIsRejected() {
        assertThat(AssemblyFormulas.validate("BASE_IMPOSABLE", "NET - 1")).anyMatch(e -> e.contains("NET"));
        assertThat(AssemblyFormulas.validate("BRUT_MENSUEL", "BASE_IMPOSABLE + 1")).isNotEmpty();
    }

    @Test void baseImposableCannotUseTaxesComputedFromIt() {
        assertThat(AssemblyFormulas.validate("BASE_IMPOSABLE", "SALAIRE_BASE - IRPP")).anyMatch(e -> e.contains("IRPP"));
    }

    @Test void syntaxLengthAndDivisionByZeroAreRejected() {
        assertThat(AssemblyFormulas.validate("NET", "BASE_IMPOSABLE -")).isNotEmpty();
        assertThat(AssemblyFormulas.validate("NET", "BASE_IMPOSABLE + " + "1+".repeat(300) + "1")).isNotEmpty();
        assertThat(AssemblyFormulas.validate("NET", "BASE_IMPOSABLE / (IRPP - IRPP)")).isNotEmpty();
    }

    @Test void unknownCodeIsRejected() {
        assertThat(AssemblyFormulas.validate("FOO", "1")).isNotEmpty();
    }

    @Test void effectiveKeepsOnlyCustomRows() {
        Map<String, String> eff = AssemblyFormulas.custom(Map.of("NET", "BASE_IMPOSABLE - IRPP", "COUT_CHARGE", " "));
        assertThat(eff).containsOnlyKeys("NET");
    }

    @Test void controlValuesCoverEveryVariable() {
        assertThat(AssemblyFormulas.controlValues().keySet())
                .containsAll(AssemblyFormulas.VARIABLES.stream().map(AssemblyFormulas.Variable::code).toList());
        assertThat(AssemblyFormulas.controlValues().get("SALAIRE_BASE")).isEqualByComparingTo(new BigDecimal("1000"));
    }

    @Test void divisionByLegitimateVariableIsAccepted() {
        assertThat(AssemblyFormulas.validate("NET", "BASE_IMPOSABLE + 100 / TR_BRUT")).isEmpty();
    }

    @Test void afterTaxNamesForbiddenInBrutMensuel() {
        assertThat(AssemblyFormulas.validate("BRUT_MENSUEL", "SALAIRE_BASE + IRPP")).isNotEmpty();
    }
}

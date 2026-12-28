package com.daf360.payroll.engine.formula;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

class TrFormulasTest {

    @Test void codesInEvaluationOrder() {
        assertThat(TrFormulas.CODES).containsExactly("TR_NET", "TR_RETENUE", "TR_BASE_EXCEDENT", "TR_BRUT_LIGNE");
    }

    @Test void retenueDefaultDependsOnMethod() {
        assertThat(TrFormulas.defaultOf("TR_RETENUE", null)).isEqualTo("TR_NET");
        assertThat(TrFormulas.defaultOf("TR_RETENUE", "NET_CONTRACTUEL")).isEqualTo("TR_NET");
        assertThat(TrFormulas.defaultOf("TR_RETENUE", "EXACT")).isEqualTo("TR_MONTANT");
        assertThat(TrFormulas.defaultOf("TR_RETENUE", "ONE_PASS")).isEqualTo("TR_MONTANT");
        assertThat(TrFormulas.defaultOf("TR_NET", "EXACT")).isEqualTo("TR_JOURS * TR_VALEUR_FACIALE");
        assertThat(TrFormulas.defaultOf("TR_BASE_EXCEDENT", null))
                .isEqualTo("TR_JOURS * max(0, TR_VALEUR_FACIALE - TR_EXONERE_JOUR)");
        assertThat(TrFormulas.defaultOf("TR_BRUT_LIGNE", null)).isEqualTo("TR_PART_IMPOSABLE + TR_CNSS_EXC_SAL");
    }

    @Test void defaultsEvaluateOnControlCase() {
        Map<String, java.math.BigDecimal> v = TrFormulas.controlValues();
        assertThat(AssemblyExpression.parse(TrFormulas.defaultOf("TR_NET", null)).evaluate(v)).isEqualByComparingTo("198");
        v.put("TR_NET", new java.math.BigDecimal("198"));
        assertThat(AssemblyExpression.parse(TrFormulas.defaultOf("TR_BASE_EXCEDENT", null)).evaluate(v)).isEqualByComparingTo("22");
    }

    @Test void engineVariablesOnlyInBrutLigne() {
        assertThat(TrFormulas.allowedNames("TR_NET")).doesNotContain("TR_PART_IMPOSABLE", "TR_NET", "TR_RETENUE");
        assertThat(TrFormulas.allowedNames("TR_RETENUE")).contains("TR_NET").doesNotContain("TR_CNSS_EXC_SAL");
        assertThat(TrFormulas.allowedNames("TR_BRUT_LIGNE"))
                .contains("TR_PART_IMPOSABLE", "TR_CNSS_EXC_SAL", "TR_CNSS_EXC_PAT", "TR_NET", "TR_RETENUE", "TR_BASE_EXCEDENT");
        assertThat(TrFormulas.allowedNames("TR_BRUT_LIGNE")).doesNotContain("SALAIRE_BASE", "IRPP");
    }

    @Test void validateRejectsEngineVariableForwardRefAndAssemblyNames() {
        assertThat(TrFormulas.validate("TR_NET", "TR_PART_IMPOSABLE * 2")).singleElement()
                .asString().contains("calculée par le moteur");
        assertThat(TrFormulas.validate("TR_NET", "TR_RETENUE + 1")).singleElement()
                .asString().contains("calculée après");
        assertThat(TrFormulas.validate("TR_NET", "SALAIRE_BASE")).singleElement()
                .asString().contains("Variable inconnue");
        assertThat(TrFormulas.validate("TR_NET", "TR_JOURS * 10")).isEmpty();
        assertThat(TrFormulas.validate("TR_BRUT_LIGNE", "round(TR_PART_IMPOSABLE, 3) + TR_CNSS_EXC_SAL")).isEmpty();
        assertThat(TrFormulas.validate("TR_NET", "x".repeat(501))).isNotEmpty();
        assertThat(TrFormulas.validate("NET", "1")).singleElement().asString().contains("Formule inconnue");
    }

    @Test void customKeepsOnlyTrCodes() {
        assertThat(TrFormulas.custom(Map.of("TR_NET", " TR_JOURS * 10 ", "NET", "1", "TR_RETENUE", " ")))
                .containsExactly(Map.entry("TR_NET", "TR_JOURS * 10"));
    }

    @Test void selfReferenceHasItsOwnMessage() {
        assertThat(TrFormulas.validate("TR_RETENUE", "TR_RETENUE + 1")).singleElement()
                .asString().contains("ne peut pas s'utiliser elle-même");
    }
}

package com.daf360.payroll.engine.formula;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;

class AssemblyExpressionTest {

    private static BigDecimal eval(String f, Map<String, BigDecimal> v) {
        return AssemblyExpression.parse(f).evaluate(v);
    }

    @Test void addsAndSubtractsExactly() {
        assertThat(eval("A - B + C", Map.of("A", new BigDecimal("462"), "B", new BigDecimal("44.7216"),
                "C", new BigDecimal("0.1001")))).isEqualByComparingTo("417.3785");
    }

    @Test void respectsPrecedenceAndParentheses() {
        assertThat(eval("2 + 3 * 4", Map.of())).isEqualByComparingTo("14");
        assertThat(eval("(2 + 3) * 4", Map.of())).isEqualByComparingTo("20");
        assertThat(eval("-A + 1", Map.of("A", BigDecimal.TEN))).isEqualByComparingTo("-9");
    }

    @Test void functions() {
        assertThat(eval("max(A, 100)", Map.of("A", BigDecimal.ONE))).isEqualByComparingTo("100");
        assertThat(eval("min(A, 100)", Map.of("A", BigDecimal.ONE))).isEqualByComparingTo("1");
        assertThat(eval("abs(0 - 5)", Map.of())).isEqualByComparingTo("5");
        assertThat(eval("round(10.12345, 3)", Map.of())).isEqualByComparingTo("10.123");
    }

    @Test void listsVariables() {
        assertThat(AssemblyExpression.parse("A + max(B, 2) * C").variables()).isEqualTo(Set.of("A", "B", "C"));
    }

    @Test void rejectsSyntaxErrors() {
        assertThatThrownBy(() -> AssemblyExpression.parse("A + ")).isInstanceOf(AssemblyFormulaException.class);
        assertThatThrownBy(() -> AssemblyExpression.parse("(A + B")).isInstanceOf(AssemblyFormulaException.class);
        assertThatThrownBy(() -> AssemblyExpression.parse("A $ B")).isInstanceOf(AssemblyFormulaException.class);
        assertThatThrownBy(() -> AssemblyExpression.parse("foo(A)")).isInstanceOf(AssemblyFormulaException.class);
    }

    @Test void rejectsUnknownVariableAndDivisionByZero() {
        assertThatThrownBy(() -> eval("A + X", Map.of("A", BigDecimal.ONE)))
                .isInstanceOf(AssemblyFormulaException.class).hasMessageContaining("X");
        assertThatThrownBy(() -> eval("A / 0", Map.of("A", BigDecimal.ONE)))
                .isInstanceOf(AssemblyFormulaException.class);
    }

    @Test void roundRejectsBadDigits() {
        assertThatThrownBy(() -> eval("round(A, 1.5)", Map.of("A", BigDecimal.ONE)))
                .isInstanceOf(AssemblyFormulaException.class);
        assertThatThrownBy(() -> eval("round(1, 2000000000)", Map.of()))
                .isInstanceOf(AssemblyFormulaException.class);
    }
}

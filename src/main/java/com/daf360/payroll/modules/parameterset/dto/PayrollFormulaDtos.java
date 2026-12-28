package com.daf360.payroll.modules.parameterset.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class PayrollFormulaDtos {
    private PayrollFormulaDtos() {}

    public record FormulaView(String code, String expression, String defaultExpression, boolean custom,
                              List<String> allowedNames) {}
    public record VariableView(String code, String labelFr, String labelEn, String definitionFr, String configLink) {}
    public record FormulasResponse(Long parameterSetId, String status, List<FormulaView> formulas,
                                   List<VariableView> variables) {}

    /** expression null ou vide = retour au défaut. */
    public record FormulaInput(String code, String expression) {}

    public record PreviewCase(String label, String direction, BigDecimal amount, String contractType,
                              Boolean married, Integer children) {}
    public record PreviewRequest(List<FormulaInput> formulas, List<PreviewCase> cases) {}
    public record PreviewSide(Map<String, BigDecimal> variables, BigDecimal brutMensuel, BigDecimal baseImposable,
                              BigDecimal net, BigDecimal coutCharge, BigDecimal salaireBase) {}
    public record PreviewResult(String label, PreviewSide before, PreviewSide after, String error) {}
}

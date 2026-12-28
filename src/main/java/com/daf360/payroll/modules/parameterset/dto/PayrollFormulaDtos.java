package com.daf360.payroll.modules.parameterset.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class PayrollFormulaDtos {
    private PayrollFormulaDtos() {}

    public record FormulaView(String code, String expression, String defaultExpression, boolean custom,
                              List<String> allowedNames, String group) {
        public FormulaView(String code, String expression, String defaultExpression, boolean custom, List<String> allowedNames) {
            this(code, expression, defaultExpression, custom, allowedNames, "ASSEMBLY");
        }
    }
    public record VariableView(String code, String labelFr, String labelEn, String definitionFr, String configLink,
                               String group) {
        public VariableView(String code, String labelFr, String labelEn, String definitionFr, String configLink) {
            this(code, labelFr, labelEn, definitionFr, configLink, "ASSEMBLY");
        }
    }
    public record FormulasResponse(Long parameterSetId, String status, List<FormulaView> formulas,
                                   List<VariableView> variables) {}

    /** expression null ou vide = retour au défaut. */
    public record FormulaInput(String code, String expression) {}

    public record PreviewCase(String label, String direction, BigDecimal amount, String contractType,
                              Boolean married, Integer children) {}
    /** trSettings null = réglages TR enregistrés ; valeurs toutes nulles = défauts. */
    public record PreviewRequest(List<FormulaInput> formulas, List<PreviewCase> cases,
                                 com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.TrSettingsValues trSettings) {
        public PreviewRequest(List<FormulaInput> formulas, List<PreviewCase> cases) { this(formulas, cases, null); }
    }
    public record TrLineSide(String rubriqueCode, Map<String, BigDecimal> variables, BigDecimal irppPart, BigDecimal cssPart,
                             BigDecimal cnssExcessEmployee, BigDecimal cnssExcessEmployer) {
        public TrLineSide(String rubriqueCode, Map<String, BigDecimal> variables, BigDecimal irppPart, BigDecimal cssPart) {
            this(rubriqueCode, variables, irppPart, cssPart, null, null);
        }
    }
    public record PreviewSide(Map<String, BigDecimal> variables, BigDecimal brutMensuel, BigDecimal baseImposable,
                              BigDecimal net, BigDecimal coutCharge, BigDecimal salaireBase, List<TrLineSide> tr) {
        public PreviewSide(Map<String, BigDecimal> variables, BigDecimal brutMensuel, BigDecimal baseImposable,
                           BigDecimal net, BigDecimal coutCharge, BigDecimal salaireBase) {
            this(variables, brutMensuel, baseImposable, net, coutCharge, salaireBase, List.of());
        }
    }
    public record PreviewResult(String label, PreviewSide before, PreviewSide after, String error) {}
}

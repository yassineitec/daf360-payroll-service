package com.daf360.payroll.engine.formula;

/** Formule d'assemblage invalide (syntaxe, variable inconnue, division par zéro). */
public class AssemblyFormulaException extends RuntimeException {
    public AssemblyFormulaException(String message) { super(message); }
}

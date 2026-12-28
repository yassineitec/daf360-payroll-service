package com.daf360.payroll.engine.formula;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.*;

/**
 * Expression arithmétique évaluée en BigDecimal exact (addition / soustraction sans perte,
 * multiplication exacte, division en DECIMAL64). Stricte : toute erreur lève
 * {@link AssemblyFormulaException} — jamais de 0 silencieux (contrairement à
 * {@code FormulaEvaluatorService}). Grammaire :
 * expr := term (('+'|'-') term)* ; term := unary (('*'|'/') unary)* ;
 * unary := '-' unary | primary ; primary := NUMBER | NAME | NAME '(' args ')' | '(' expr ')'.
 * Fonctions : min(a,b), max(a,b), abs(a), round(a, décimales).
 */
public final class AssemblyExpression {

    private interface Node { BigDecimal eval(Map<String, BigDecimal> v); }

    private final String source;
    private final Node root;
    private final Set<String> variables;

    private AssemblyExpression(String source, Node root, Set<String> variables) {
        this.source = source; this.root = root; this.variables = Collections.unmodifiableSet(variables);
    }

    public static AssemblyExpression parse(String source) {
        if (source == null || source.isBlank()) throw new AssemblyFormulaException("Formule vide");
        Parser p = new Parser(source);
        Node n = p.expr();
        p.skipSpaces();
        if (p.pos < source.length())
            throw new AssemblyFormulaException("Caractère inattendu « " + source.charAt(p.pos) + " » en position " + (p.pos + 1));
        return new AssemblyExpression(source, n, p.vars);
    }

    public Set<String> variables() { return variables; }
    public String source() { return source; }

    public BigDecimal evaluate(Map<String, BigDecimal> values) {
        return root.eval(values);
    }

    private static final class Parser {
        final String s; int pos; final Set<String> vars = new LinkedHashSet<>();
        Parser(String s) { this.s = s; }

        void skipSpaces() { while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++; }
        boolean eat(char c) { skipSpaces(); if (pos < s.length() && s.charAt(pos) == c) { pos++; return true; } return false; }

        Node expr() {
            Node left = term();
            while (true) {
                if (eat('+')) { Node l = left, r = term(); left = v -> l.eval(v).add(r.eval(v)); }
                else if (eat('-')) { Node l = left, r = term(); left = v -> l.eval(v).subtract(r.eval(v)); }
                else return left;
            }
        }

        Node term() {
            Node left = unary();
            while (true) {
                if (eat('*')) { Node l = left, r = unary(); left = v -> l.eval(v).multiply(r.eval(v)); }
                else if (eat('/')) {
                    Node l = left, r = unary();
                    left = v -> {
                        BigDecimal d = r.eval(v);
                        if (d.signum() == 0) throw new AssemblyFormulaException("Division par zéro");
                        return l.eval(v).divide(d, MathContext.DECIMAL64);
                    };
                }
                else return left;
            }
        }

        Node unary() {
            if (eat('-')) { Node n = unary(); return v -> n.eval(v).negate(); }
            return primary();
        }

        Node primary() {
            skipSpaces();
            if (pos >= s.length()) throw new AssemblyFormulaException("Formule incomplète");
            char c = s.charAt(pos);
            if (c == '(') {
                pos++;
                Node n = expr();
                if (!eat(')')) throw new AssemblyFormulaException("Parenthèse fermante manquante");
                return n;
            }
            if (Character.isDigit(c) || c == '.') {
                int start = pos;
                while (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) pos++;
                BigDecimal value;
                try { value = new BigDecimal(s.substring(start, pos)); }
                catch (NumberFormatException e) { throw new AssemblyFormulaException("Nombre invalide « " + s.substring(start, pos) + " »"); }
                return v -> value;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = pos;
                while (pos < s.length() && (Character.isLetterOrDigit(s.charAt(pos)) || s.charAt(pos) == '_')) pos++;
                String name = s.substring(start, pos);
                if (eat('(')) return function(name);
                vars.add(name);
                return v -> {
                    BigDecimal x = v.get(name);
                    if (x == null) throw new AssemblyFormulaException("Variable inconnue : " + name);
                    return x;
                };
            }
            throw new AssemblyFormulaException("Caractère inattendu « " + c + " » en position " + (pos + 1));
        }

        Node function(String name) {
            List<Node> args = new ArrayList<>();
            if (!eat(')')) {
                do { args.add(expr()); } while (eat(','));
                if (!eat(')')) throw new AssemblyFormulaException("Parenthèse fermante manquante après " + name);
            }
            String f = name.toLowerCase(Locale.ROOT);
            switch (f) {
                case "min", "max" -> {
                    if (args.size() != 2) throw new AssemblyFormulaException(name + " attend 2 arguments");
                    Node a = args.get(0), b = args.get(1);
                    return f.equals("min") ? v -> a.eval(v).min(b.eval(v)) : v -> a.eval(v).max(b.eval(v));
                }
                case "abs" -> {
                    if (args.size() != 1) throw new AssemblyFormulaException("abs attend 1 argument");
                    Node a = args.get(0);
                    return v -> a.eval(v).abs();
                }
                case "round" -> {
                    if (args.size() != 2) throw new AssemblyFormulaException("round attend 2 arguments");
                    Node a = args.get(0), d = args.get(1);
                    return v -> {
                        BigDecimal digits = d.eval(v);
                        int n;
                        try { n = digits.intValueExact(); }
                        catch (ArithmeticException e) { throw new AssemblyFormulaException("round : le nombre de décimales doit être un entier"); }
                        if (n < -10 || n > 10) throw new AssemblyFormulaException("round : le nombre de décimales doit être compris entre -10 et 10");
                        return a.eval(v).setScale(n, RoundingMode.HALF_UP);
                    };
                }
                default -> throw new AssemblyFormulaException("Fonction inconnue : " + name);
            }
        }
    }
}

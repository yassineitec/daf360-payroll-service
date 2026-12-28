package com.daf360.payroll.engine.formula;

import java.math.BigDecimal;
import java.util.*;

/**
 * Les quatre formules d'assemblage du simulateur, leurs défauts (= calcul de
 * {@code PayrollSimulatorService.topDown}) et les variables qu'elles peuvent utiliser.
 * Ordre d'évaluation = ordre de {@link #CODES} ; une formule peut utiliser les précédentes.
 */
public final class AssemblyFormulas {
    private AssemblyFormulas() {}

    public static final String BRUT_MENSUEL = "BRUT_MENSUEL", BASE_IMPOSABLE = "BASE_IMPOSABLE",
            NET = "NET", COUT_CHARGE = "COUT_CHARGE";
    public static final List<String> CODES = List.of(BRUT_MENSUEL, BASE_IMPOSABLE, NET, COUT_CHARGE);
    public static final int MAX_LENGTH = 500;

    /** @param configLink onglet de configuration qui alimente la variable (charges, rubriques, benefits, irpp, input) */
    public record Variable(String code, String labelFr, String labelEn, String definitionFr, String configLink) {}

    public static final List<Variable> VARIABLES = List.of(
        new Variable("SALAIRE_BASE", "Salaire de base", "Base salary",
                "Brut saisi (BRUT → NET) ou trouvé par le solveur (NET → BRUT)", "input"),
        new Variable("GAINS_SOUMIS_COTIS", "Gains soumis aux cotisations", "Gains subject to contributions",
                "Somme des rubriques de gain soumises aux cotisations (PR PRES, PR TRANS, primes…)", "rubriques"),
        new Variable("GAINS_IMPOSABLES", "Gains imposables", "Taxable gains",
                "Somme des rubriques de gain soumises à l'IRPP", "rubriques"),
        new Variable("GAINS_NON_IMPOSABLES", "Gains non imposables", "Non-taxable gains",
                "Somme des rubriques de gain non soumises à l'IRPP", "rubriques"),
        new Variable("GAINS_PAYES_EMPLOYEUR", "Gains payés par l'employeur", "Employer-paid gains",
                "Rubriques de gain sans part salarié ni employeur configurée", "rubriques"),
        new Variable("AVANTAGES_IMPOSABLES", "Avantages imposables", "Taxable benefits",
                "Avantages du catalogue sélectionnés, imposables", "benefits"),
        new Variable("AVANTAGES_NON_IMPOSABLES", "Avantages non imposables", "Non-taxable benefits",
                "Avantages du catalogue sélectionnés, non imposables", "benefits"),
        new Variable("RETENUES", "Retenues", "Deductions",
                "Rubriques de retenue + retenue des tickets restaurant", "rubriques"),
        new Variable("PART_SAL_RUBRIQUES", "Part salarié des rubriques", "Employee share of items",
                "Part salarié configurée sur les rubriques de gain", "rubriques"),
        new Variable("PART_PAT_RUBRIQUES", "Part employeur des rubriques", "Employer share of items",
                "Part employeur configurée sur les rubriques de gain", "rubriques"),
        new Variable("COTIS_SAL", "Cotisations salariales", "Employee contributions",
                "Cotisations salariales ordinaires (CNSS…) sur salaire de base + gains soumis (hors CNSS sur l'excédent des tickets restaurant, incluse dans TR_BRUT − TR_IMPOSABLE)", "charges"),
        new Variable("COTIS_PAT", "Cotisations patronales", "Employer contributions",
                "Cotisations patronales (CNSS, accident du travail, CSS employeur, CNSS sur l'excédent TR)", "charges"),
        new Variable("TR_BRUT", "Brut tickets restaurant", "Meal voucher gross",
                "Brut ajouté par le grossissement des tickets restaurant", "rubriques"),
        new Variable("TR_IMPOSABLE", "Part imposable tickets restaurant", "Meal voucher taxable part",
                "Part du brut tickets restaurant ajoutée à la base imposable ; à garder dans une base imposable personnalisée, sinon le net perd la part imposable des tickets", "rubriques"),
        new Variable("IRPP", "IRPP", "Income tax",
                "IRPP du mois : barème annualisé, abattement, déductions familiales", "irpp"),
        new Variable("CSS", "CSS", "Social solidarity contribution",
                "Contributions sur la base 2 (CSS) côté salarié", "charges"),
        new Variable("REGUL_TR", "Régularisation CNSS TR", "Meal voucher CNSS settlement",
                "Régularisation annuelle de la CNSS des tickets restaurant retenue ce mois", "rubriques"));

    private static final Set<String> VARIABLE_CODES = new LinkedHashSet<>(VARIABLES.stream().map(Variable::code).toList());
    /** Calculées à partir de la base imposable : interdites dans BASE_IMPOSABLE. */
    private static final Set<String> AFTER_TAX = Set.of("IRPP", "CSS", "REGUL_TR");

    private static final Map<String, String> DEFAULTS = Map.of(
        BRUT_MENSUEL, "SALAIRE_BASE + GAINS_SOUMIS_COTIS + TR_BRUT",
        BASE_IMPOSABLE, "SALAIRE_BASE - COTIS_SAL + AVANTAGES_IMPOSABLES + GAINS_IMPOSABLES + TR_IMPOSABLE",
        NET, "BASE_IMPOSABLE - IRPP - CSS + AVANTAGES_NON_IMPOSABLES + GAINS_NON_IMPOSABLES - RETENUES - PART_SAL_RUBRIQUES - REGUL_TR",
        COUT_CHARGE, "SALAIRE_BASE + TR_BRUT + GAINS_PAYES_EMPLOYEUR + COTIS_PAT + PART_PAT_RUBRIQUES");

    public static String defaultOf(String code) { return DEFAULTS.get(code); }

    /** Noms autorisés dans la formule {@code code}. */
    public static Set<String> allowedNames(String code) {
        Set<String> allowed = new LinkedHashSet<>(VARIABLE_CODES);
        if (BRUT_MENSUEL.equals(code) || BASE_IMPOSABLE.equals(code)) allowed.removeAll(AFTER_TAX);
        allowed.addAll(CODES.subList(0, Math.max(0, CODES.indexOf(code))));
        return allowed;
    }

    /** Valeurs du cas de contrôle (brut 1 000) : chaque variable a une valeur distincte, positive et non nulle (évite les divisions par zéro légitimes). */
    public static Map<String, BigDecimal> controlValues() {
        Map<String, BigDecimal> v = new LinkedHashMap<>();
        int i = 0;
        for (String c : VARIABLE_CODES) v.put(c, BigDecimal.valueOf(10 + 5L * i++));
        v.put("SALAIRE_BASE", new BigDecimal("1000"));
        v.put("COTIS_SAL", new BigDecimal("96.8"));
        v.put("COTIS_PAT", new BigDecimal("175.7"));
        v.put("IRPP", new BigDecimal("80"));
        v.put("CSS", new BigDecimal("4"));
        return v;
    }

    /** Erreurs de la formule (vide = valide). Évalue aussi sur le cas de contrôle. */
    public static List<String> validate(String code, String expression) {
        List<String> errors = new ArrayList<>();
        if (!CODES.contains(code)) { errors.add("Formule inconnue : " + code); return errors; }
        if (expression == null || expression.isBlank()) { errors.add("Formule vide"); return errors; }
        if (expression.length() > MAX_LENGTH) errors.add("Formule trop longue (" + MAX_LENGTH + " caractères au plus)");
        AssemblyExpression parsed;
        try { parsed = AssemblyExpression.parse(expression); }
        catch (AssemblyFormulaException e) { errors.add(e.getMessage()); return errors; }
        Set<String> allowed = allowedNames(code);
        for (String name : parsed.variables()) {
            if (allowed.contains(name)) continue;
            if (CODES.contains(name)) errors.add(name + " est calculée après " + code + " : elle ne peut pas être utilisée ici");
            else if (AFTER_TAX.contains(name)) errors.add(name + " est calculée après la base imposable : interdite dans " + code);
            else errors.add("Variable inconnue : " + name);
        }
        if (!errors.isEmpty()) return errors;
        Map<String, BigDecimal> values = controlValues();
        for (String prior : CODES.subList(0, CODES.indexOf(code)))
            values.put(prior, AssemblyExpression.parse(DEFAULTS.get(prior)).evaluate(values));
        try { parsed.evaluate(values); }
        catch (AssemblyFormulaException | ArithmeticException e) { errors.add("Calcul impossible sur le cas de contrôle : " + e.getMessage()); }
        return errors;
    }

    /** Formules personnalisées seulement (expression non vide), par code connu. */
    public static Map<String, String> custom(Map<String, String> stored) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String code : CODES) {
            String e = stored == null ? null : stored.get(code);
            if (e != null && !e.isBlank()) out.put(code, e.trim());
        }
        return out;
    }
}

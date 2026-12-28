package com.daf360.payroll.engine.formula;

import com.daf360.payroll.engine.formula.AssemblyFormulas.Variable;
import java.math.BigDecimal;
import java.util.*;

/**
 * Les quatre formules du ticket restaurant (rubrique « net garanti »), évaluées par ligne de rubrique,
 * dans l'ordre de {@link #CODES}. Défauts = calcul de {@code PayrollSimulatorService}. Les variables
 * « moteur » (remontée IRPP/CSS, CNSS de l'excédent) ne sont permises que dans {@link #TR_BRUT_LIGNE}.
 */
public final class TrFormulas {
    private TrFormulas() {}

    public static final String TR_NET = "TR_NET", TR_RETENUE = "TR_RETENUE",
            TR_BASE_EXCEDENT = "TR_BASE_EXCEDENT", TR_BRUT_LIGNE = "TR_BRUT_LIGNE";
    public static final List<String> CODES = List.of(TR_NET, TR_RETENUE, TR_BASE_EXCEDENT, TR_BRUT_LIGNE);

    public static final List<Variable> VARIABLES = List.of(
        new Variable("TR_MONTANT", "Montant de la rubrique TR", "Meal voucher item amount",
                "Montant configuré sur la rubrique en net garanti (ex. 198)", "rubriques"),
        new Variable("TR_JOURS", "Jours de ticket du mois", "Voucher days of the month",
                "Jours de ticket restaurant du mois simulé (par défaut : jours d'un mois complet)", "input"),
        new Variable("TR_JOURS_MOIS", "Jours d'un mois complet", "Days of a full month",
                "Réglage du ticket restaurant (par défaut 22)", "tr"),
        new Variable("TR_VALEUR_FACIALE", "Valeur faciale par jour", "Face value per day",
                "Réglage, sinon montant de la rubrique ÷ jours d'un mois complet", "tr"),
        new Variable("TR_EXONERE_JOUR", "Part exonérée de CNSS par jour", "CNSS-exempt part per day",
                "Réglage du ticket restaurant (par défaut 8)", "tr"),
        new Variable("TR_PART_IMPOSABLE", "Partie imposable du TR", "Meal voucher taxable part",
                "Calculée par le moteur : remontée IRPP/CSS selon la méthode (net contractuel Sage, exacte, un seul passage)", "tr"),
        new Variable("TR_CNSS_EXC_SAL", "CNSS salariale sur l'excédent", "Employee CNSS on the excess",
                "Hausse des cotisations salariales quand la base de l'excédent est ajoutée ; vaut 0 sauf en mode CNSS mensuel", "charges"),
        new Variable("TR_CNSS_EXC_PAT", "CNSS patronale sur l'excédent", "Employer CNSS on the excess",
                "Hausse des cotisations patronales quand la base de l'excédent est ajoutée", "charges"));

    private static final List<String> CONFIG = List.of("TR_MONTANT", "TR_JOURS", "TR_JOURS_MOIS", "TR_VALEUR_FACIALE", "TR_EXONERE_JOUR");
    /** Calculées par le moteur à partir des trois premières formules. */
    public static final Set<String> ENGINE = Set.of("TR_PART_IMPOSABLE", "TR_CNSS_EXC_SAL", "TR_CNSS_EXC_PAT");
    private static final Set<String> KNOWN;
    static {
        Set<String> k = new LinkedHashSet<>();
        VARIABLES.forEach(v -> k.add(v.code()));
        k.addAll(CODES);
        KNOWN = Collections.unmodifiableSet(k);
    }

    /** Méthode de remontée « net contractuel » (Sage) : null, vide, inconnue ou NET_CONTRACTUEL. */
    public static boolean contractNetMethod(String method) {
        if (method == null) return true;
        String m = method.trim().toUpperCase(Locale.ROOT);
        return !(m.equals("EXACT") || m.equals("ONE_PASS") || m.equals("SAGE"));
    }

    /** Formule par défaut ; celle de la retenue dépend de la méthode de remontée. */
    public static String defaultOf(String code, String method) {
        return switch (code) {
            case TR_NET -> "TR_JOURS * TR_VALEUR_FACIALE";
            case TR_RETENUE -> contractNetMethod(method) ? "TR_NET" : "TR_MONTANT";
            case TR_BASE_EXCEDENT -> "TR_JOURS * max(0, TR_VALEUR_FACIALE - TR_EXONERE_JOUR)";
            case TR_BRUT_LIGNE -> "TR_PART_IMPOSABLE + TR_CNSS_EXC_SAL";
            default -> null;
        };
    }

    public static Set<String> allowedNames(String code) {
        Set<String> allowed = new LinkedHashSet<>(CONFIG);
        allowed.addAll(CODES.subList(0, Math.max(0, CODES.indexOf(code))));
        if (TR_BRUT_LIGNE.equals(code)) allowed.addAll(List.of("TR_PART_IMPOSABLE", "TR_CNSS_EXC_SAL", "TR_CNSS_EXC_PAT"));
        return allowed;
    }

    /** Cas de contrôle : TR de 198 sur 22 jours (valeur faciale 9), toutes les valeurs non nulles. */
    public static Map<String, BigDecimal> controlValues() {
        Map<String, BigDecimal> v = new LinkedHashMap<>();
        v.put("TR_MONTANT", new BigDecimal("198"));
        v.put("TR_JOURS", new BigDecimal("22"));
        v.put("TR_JOURS_MOIS", new BigDecimal("22"));
        v.put("TR_VALEUR_FACIALE", new BigDecimal("9"));
        v.put("TR_EXONERE_JOUR", new BigDecimal("8"));
        v.put("TR_PART_IMPOSABLE", new BigDecimal("230.1"));
        v.put("TR_CNSS_EXC_SAL", new BigDecimal("2.13"));
        v.put("TR_CNSS_EXC_PAT", new BigDecimal("3.65"));
        return v;
    }

    public static List<String> validate(String code, String expression) {
        List<String> errors = new ArrayList<>();
        if (!CODES.contains(code)) { errors.add("Formule inconnue : " + code); return errors; }
        if (expression == null || expression.isBlank()) { errors.add("Formule vide"); return errors; }
        if (expression.length() > AssemblyFormulas.MAX_LENGTH)
            errors.add("Formule trop longue (" + AssemblyFormulas.MAX_LENGTH + " caractères au plus)");
        AssemblyExpression parsed;
        try { parsed = AssemblyExpression.parse(expression); }
        catch (AssemblyFormulaException e) { errors.add(e.getMessage()); return errors; }
        Set<String> allowed = allowedNames(code);
        for (String name : parsed.variables()) {
            if (allowed.contains(name)) continue;
            if (name.equals(code)) errors.add(code + " ne peut pas s'utiliser elle-même");
            else if (CODES.contains(name)) errors.add(name + " est calculée après " + code + " : elle ne peut pas être utilisée ici");
            else if (ENGINE.contains(name)) errors.add(name + " est calculée par le moteur à partir de cette formule : interdite dans " + code);
            else if (!KNOWN.contains(name)) errors.add("Variable inconnue : " + name);
            else errors.add("Variable non autorisée dans " + code + " : " + name);
        }
        if (!errors.isEmpty()) return errors;
        Map<String, BigDecimal> values = controlValues();
        for (String prior : CODES.subList(0, CODES.indexOf(code)))
            values.put(prior, AssemblyExpression.parse(defaultOf(prior, null)).evaluate(values));
        try { parsed.evaluate(values); }
        catch (AssemblyFormulaException | ArithmeticException e) { errors.add("Calcul impossible sur le cas de contrôle : " + e.getMessage()); }
        return errors;
    }

    public static Map<String, String> custom(Map<String, String> stored) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String code : CODES) {
            String e = stored == null ? null : stored.get(code);
            if (e != null && !e.isBlank()) out.put(code, e.trim());
        }
        return out;
    }
}

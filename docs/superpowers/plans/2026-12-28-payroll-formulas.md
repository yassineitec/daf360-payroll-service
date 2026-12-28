# Formules de calcul du simulateur de paie — plan d'implémentation

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal :** rendre visibles et modifiables, par jeu de paramètres, les quatre formules d'assemblage du simulateur (`BRUT_MENSUEL`, `BASE_IMPOSABLE`, `NET`, `COUT_CHARGE`), avec validation, aperçu avant/après et historique.

**Architecture :** `PayrollSimulatorService.topDown` garde son calcul actuel comme référence et expose les variables intermédiaires ; une formule **personnalisée** (ligne dans `payroll_formulas`) remplace la valeur correspondante, évaluée par un petit évaluateur BigDecimal exact et strict (`AssemblyExpression`). Sans ligne personnalisée, rien ne change. Un service dédié (`PayrollFormulaService`) lit / enregistre / prévisualise ; l'écran ajoute un onglet « Formules » au détail d'un jeu.

**Tech stack :** Spring Boot 4 / Java 21 / JPA (payroll-service), JUnit 5 + Mockito + AssertJ, Angular 21 standalone + signaux + `@khalilrebhiitec/daf360` (payroll-frontend), vitest, SQL Server (daf360-sql).

Spec : `docs/superpowers/specs/2026-12-28-payroll-formulas-design.md` (commits d43c08b, d8aa30b).

**Règles du dépôt à respecter :** worktrees seulement (`C:/Temp/pay-formulas`, `C:/Temp/payf-formulas`, `C:/Temp/sql-formulas`), jamais le checkout principal (travail en attente) ; `git add` avec chemins explicites ; trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>` ; aucun push ; base locale seulement ; jamais `ng build` dans un checkout servi ; ne jamais afficher de mot de passe.

**Écart assumé avec la spec §7 :** la copie des formules vers une nouvelle version se fait côté écran par un `PUT …/formulas` juste après la création du jeu (le service `create` n'est pas modifié : moins de risque, même résultat).

---

## Structure des fichiers

payroll-service (`C:/Temp/pay-formulas`) :
- Create `src/main/java/com/daf360/payroll/engine/formula/AssemblyExpression.java` — évaluateur BigDecimal strict (+ − * / parenthèses, nombres, variables, `min`, `max`, `abs`, `round`).
- Create `src/main/java/com/daf360/payroll/engine/formula/AssemblyFormulaException.java`
- Create `src/main/java/com/daf360/payroll/engine/formula/AssemblyFormulas.java` — catalogue : codes, ordre, défauts, variables (libellés FR/EN, définition, lien config), validation, résolution des formules effectives d'un jeu.
- Create `src/main/java/com/daf360/payroll/modules/parameterset/entity/PayrollFormula.java`
- Create `src/main/java/com/daf360/payroll/modules/parameterset/repository/PayrollFormulaRepository.java`
- Modify `src/main/java/com/daf360/payroll/modules/parameterset/entity/ParameterSet.java` — association en lecture `formulas`.
- Modify `src/main/java/com/daf360/payroll/engine/PayrollSimulatorService.java` — variables + formules personnalisées dans `topDown`, champ `formulaVariables` du résultat, `baseGross()`.
- Create `src/main/java/com/daf360/payroll/modules/parameterset/dto/PayrollFormulaDtos.java`
- Create `src/main/java/com/daf360/payroll/modules/parameterset/service/PayrollFormulaService.java`
- Create `src/main/java/com/daf360/payroll/modules/parameterset/controller/PayrollFormulaController.java`
- Tests : `src/test/java/com/daf360/payroll/engine/formula/AssemblyExpressionTest.java`, `AssemblyFormulasTest.java`, `src/test/java/com/daf360/payroll/engine/PayrollSimulatorServiceFormulasTest.java`, `src/test/java/com/daf360/payroll/modules/parameterset/service/PayrollFormulaServiceTest.java`.

daf360-sql (`C:/Temp/sql-formulas`) :
- Create `db-payroll/migration/V49__payroll_formulas.sql`

payroll-frontend (`C:/Temp/payf-formulas`) :
- Modify `src/app/core/payroll-api.service.ts` — types + 3 appels.
- Create `src/app/modules/parameter-sets/formulas/formula-text.ts` — découpage d'une expression en jetons (puces) + validation locale (pur, testé).
- Create `src/app/modules/parameter-sets/formulas/formula-text.spec.ts`
- Create `src/app/modules/parameter-sets/formulas/payroll-formulas-panel.component.ts` (+ `.html`, `.scss`)
- Modify `src/app/modules/parameter-sets/parameter-sets.component.ts` / `.html` — onglet `formulas`, copie à la création.
- Modify `public/i18n/fr.json`, `public/i18n/en.json` — clés `PAYROLL.FORMULAS.*`.

---

### Task 0 : Worktrees

- [ ] **Step 1 : créer les worktrees front et sql depuis origin**

```bash
cd /c/Users/ITEC2/OneDrive/Documents/projects/daf360-payroll-frontend && git fetch -q origin && git worktree add -b feature/payroll-formulas C:/Temp/payf-formulas origin/main
cd /c/Users/ITEC2/OneDrive/Documents/projects/daf360-sql && git fetch -q origin && git worktree add -b feature/payroll-formulas C:/Temp/sql-formulas origin/master
ls C:/Temp/sql-formulas/db-payroll/migration | sed 's/^V\([0-9]*\)__.*/\1/' | sort -n | tail -1
```
Expected : la dernière migration est `48`. Si elle est plus grande, utiliser le numéro suivant partout où ce plan dit `V49`.

- [ ] **Step 2 : dépendances du front** — `cd C:/Temp/payf-formulas && npm ci` (le `.npmrc` du checkout principal est requis pour le registre privé : le copier dans le worktree sans l'afficher ni le committer : `cp /c/Users/ITEC2/OneDrive/Documents/projects/daf360-payroll-frontend/.npmrc C:/Temp/payf-formulas/.npmrc`).

---

### Task 1 : Évaluateur exact `AssemblyExpression`

**Files :** Create `engine/formula/AssemblyFormulaException.java`, `engine/formula/AssemblyExpression.java` ; Test `engine/formula/AssemblyExpressionTest.java` (chemins sous `src/main/java/com/daf360/payroll/` et `src/test/java/com/daf360/payroll/`).

- [ ] **Step 1 : test qui échoue**

```java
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
}
```

- [ ] **Step 2 : lancer** — `cd C:/Temp/pay-formulas && ./mvnw -q -o test -Dtest=AssemblyExpressionTest` → échec de compilation (classes absentes).

- [ ] **Step 3 : implémentation**

`AssemblyFormulaException.java` :
```java
package com.daf360.payroll.engine.formula;

/** Formule d'assemblage invalide (syntaxe, variable inconnue, division par zéro). */
public class AssemblyFormulaException extends RuntimeException {
    public AssemblyFormulaException(String message) { super(message); }
}
```

`AssemblyExpression.java` :
```java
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
                    return v -> a.eval(v).setScale(d.eval(v).intValueExact(), RoundingMode.HALF_UP);
                }
                default -> throw new AssemblyFormulaException("Fonction inconnue : " + name);
            }
        }
    }
}
```

- [ ] **Step 4 : lancer** — `./mvnw -q -o test -Dtest=AssemblyExpressionTest` → 6 tests PASS.

- [ ] **Step 5 : commit**
```bash
git add src/main/java/com/daf360/payroll/engine/formula/AssemblyExpression.java src/main/java/com/daf360/payroll/engine/formula/AssemblyFormulaException.java src/test/java/com/daf360/payroll/engine/formula/AssemblyExpressionTest.java
git commit -m "feat(formulas): exact BigDecimal assembly expression evaluator

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2 : Catalogue `AssemblyFormulas` (codes, défauts, variables, validation)

**Files :** Create `engine/formula/AssemblyFormulas.java` ; Test `engine/formula/AssemblyFormulasTest.java`.

- [ ] **Step 1 : test qui échoue**

```java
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
}
```

- [ ] **Step 2 : lancer** — `./mvnw -q -o test -Dtest=AssemblyFormulasTest` → échec de compilation.

- [ ] **Step 3 : implémentation**

```java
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
                "Cotisations salariales ordinaires (CNSS…) sur salaire de base + gains soumis", "charges"),
        new Variable("COTIS_PAT", "Cotisations patronales", "Employer contributions",
                "Cotisations patronales (CNSS, accident du travail, CSS employeur, CNSS sur l'excédent TR)", "charges"),
        new Variable("TR_BRUT", "Brut tickets restaurant", "Meal voucher gross",
                "Brut ajouté par le grossissement des tickets restaurant", "rubriques"),
        new Variable("TR_IMPOSABLE", "Part imposable tickets restaurant", "Meal voucher taxable part",
                "Part du brut tickets restaurant ajoutée à la base imposable", "rubriques"),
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
        if (BASE_IMPOSABLE.equals(code)) allowed.removeAll(AFTER_TAX);
        allowed.addAll(CODES.subList(0, Math.max(0, CODES.indexOf(code))));
        return allowed;
    }

    /** Valeurs du cas de contrôle (brut 1 000) : chaque variable a une valeur non nulle sauf les retenues. */
    public static Map<String, BigDecimal> controlValues() {
        Map<String, BigDecimal> v = new LinkedHashMap<>();
        for (String c : VARIABLE_CODES) v.put(c, BigDecimal.ZERO);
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
            else if (AFTER_TAX.contains(name)) errors.add(name + " dépend de la base imposable : interdite dans " + code);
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
```

- [ ] **Step 4 : lancer** — `./mvnw -q -o test -Dtest=AssemblyFormulasTest` → 8 tests PASS.

- [ ] **Step 5 : commit**
```bash
git add src/main/java/com/daf360/payroll/engine/formula/AssemblyFormulas.java src/test/java/com/daf360/payroll/engine/formula/AssemblyFormulasTest.java
git commit -m "feat(formulas): assembly formula catalogue, defaults and validation

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3 : Entité, dépôt, association au jeu de paramètres

**Files :** Create `modules/parameterset/entity/PayrollFormula.java`, `modules/parameterset/repository/PayrollFormulaRepository.java` ; Modify `modules/parameterset/entity/ParameterSet.java`.

- [ ] **Step 1 : entité**

```java
package com.daf360.payroll.modules.parameterset.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.OffsetDateTime;

/** Formule d'assemblage personnalisée d'un jeu de paramètres (absence = défaut). */
@Entity
@Table(name = "payroll_formulas")
@Getter @Setter
public class PayrollFormula {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "parameter_set_id", nullable = false)
    private Long parameterSetId;

    @Column(name = "code", nullable = false, length = 40)
    private String code;

    @Column(name = "expression", nullable = false, length = 500)
    private String expression;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();
}
```

```java
package com.daf360.payroll.modules.parameterset.repository;

import com.daf360.payroll.modules.parameterset.entity.PayrollFormula;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface PayrollFormulaRepository extends JpaRepository<PayrollFormula, Long> {
    List<PayrollFormula> findByParameterSetId(Long parameterSetId);
}
```

- [ ] **Step 2 : association en lecture sur `ParameterSet`** — ajouter après `createdAt` (et `import java.util.*;` si absent) :

```java
    /**
     * Formules d'assemblage personnalisées (table payroll_formulas), chargées avec le jeu pour que le
     * simulateur les voie quel que soit l'appelant. Lecture seule ici : l'écriture passe par
     * PayrollFormulaService. Liste vide = formules par défaut.
     */
    @OneToMany(fetch = FetchType.EAGER)
    @JoinColumn(name = "parameter_set_id", referencedColumnName = "id", insertable = false, updatable = false)
    private List<PayrollFormula> formulas = new ArrayList<>();

    /** code → expression des formules personnalisées. */
    public java.util.Map<String, String> customFormulas() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        if (formulas != null) for (PayrollFormula f : formulas) m.put(f.getCode(), f.getExpression());
        return com.daf360.payroll.engine.formula.AssemblyFormulas.custom(m);
    }
```

- [ ] **Step 3 : compiler** — `./mvnw -q -o compile` → BUILD SUCCESS.

- [ ] **Step 4 : commit**
```bash
git add src/main/java/com/daf360/payroll/modules/parameterset/entity/PayrollFormula.java src/main/java/com/daf360/payroll/modules/parameterset/repository/PayrollFormulaRepository.java src/main/java/com/daf360/payroll/modules/parameterset/entity/ParameterSet.java
git commit -m "feat(formulas): payroll_formulas entity, repository, parameter-set association

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4 : Moteur — variables et formules personnalisées dans `topDown`

**Files :** Modify `engine/PayrollSimulatorService.java` ; Test `engine/PayrollSimulatorServiceFormulasTest.java`.

Principe : le calcul actuel reste intact et sert de valeur quand aucune formule n'est personnalisée. On ajoute (a) une variable de travail `baseSalary = gross` au début ; (b) un remplacement de `taxableBase` avant l'IRPP si `BASE_IMPOSABLE` est personnalisée ; (c) en fin de calcul, la table des variables finales, puis le remplacement de `reportedGross`, `taxableBase/netTaxable`, `netInHand`, `loadedCost` par les formules personnalisées ; (d) un nouveau composant `formulaVariables` dans `PayrollResult`.

- [ ] **Step 1 : test qui échoue**

```java
package com.daf360.payroll.engine;

import com.daf360.payroll.engine.formula.AssemblyExpression;
import com.daf360.payroll.engine.formula.AssemblyFormulas;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollFormula;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class PayrollSimulatorServiceFormulasTest {

    private PayrollSimulatorService simulator;
    private ParameterSet ps;

    @BeforeEach
    void setUp() {
        simulator = new PayrollSimulatorService(new IrppCalculatorService(new ObjectMapper()),
                new ConvergenceEngine(), new TopologicalEvaluator(new FormulaEvaluatorService()));
        ps = new ParameterSet();
        ps.setIrppBrackets("[{\"lower\":0,\"upper\":5000,\"rate\":0},{\"lower\":5000,\"upper\":20000,\"rate\":0.26},"
                + "{\"lower\":20000,\"upper\":30000,\"rate\":0.28},{\"lower\":30000,\"upper\":50000,\"rate\":0.32},"
                + "{\"lower\":50000,\"upper\":null,\"rate\":0.35}]");
        ps.setConvergenceTolerance(new BigDecimal("0.01"));
        ps.setMaxConvergenceIterations(50);
        ps.setAbattementRatePct(new BigDecimal("0.10"));
        ps.setAbattementAnnualCap(new BigDecimal("2000"));
        ps.setFamilyDeductionMarriedAmount(new BigDecimal("300"));
        ps.setFamilyDeductionPerChildAmount(new BigDecimal("100"));
        ps.setFamilyDeductionMaxChildren(4);
    }

    private static List<SocialChargeRate> rates() {
        return List.of(rate("CNSS", "0.0968", "0.1657", "GROSS"), rate("AT", "0", "0.01", "GROSS"),
                rate("CSS", "0.005", "0", "TAXABLE_BASE2"));
    }

    private static SocialChargeRate rate(String code, String ee, String er, String base) {
        SocialChargeRate r = new SocialChargeRate();
        r.setContractType("CDI"); r.setChargeCode(code); r.setChargeLabel(code);
        r.setEmployeeRate(new BigDecimal(ee)); r.setEmployerRate(new BigDecimal(er));
        r.setBaseCalculation(base); r.setEvalOrder(0);
        return r;
    }

    private void custom(String code, String expression) {
        PayrollFormula f = new PayrollFormula();
        f.setCode(code); f.setExpression(expression);
        ps.getFormulas().add(f);
    }

    private PayrollSimulatorService.PayrollResult gross(String g) {
        return simulator.computeFromGross(new BigDecimal(g), ps, rates(), List.of(), List.of(), "CDI", 22,
                false, 0, PayrollSimulatorService.TaxOptions.DEFAULT);
    }

    @Test
    void defaultFormulasReproduceTheEngineOnEveryOutput() {
        for (String g : List.of("462", "1500", "3133.301", "15278.572")) {
            var r = gross(g);
            Map<String, BigDecimal> v = new HashMap<>(r.formulaVariables());
            BigDecimal brut = AssemblyExpression.parse(AssemblyFormulas.defaultOf("BRUT_MENSUEL")).evaluate(v);
            v.put("BRUT_MENSUEL", brut);
            BigDecimal base = AssemblyExpression.parse(AssemblyFormulas.defaultOf("BASE_IMPOSABLE")).evaluate(v);
            v.put("BASE_IMPOSABLE", base);
            BigDecimal net = AssemblyExpression.parse(AssemblyFormulas.defaultOf("NET")).evaluate(v);
            BigDecimal cout = AssemblyExpression.parse(AssemblyFormulas.defaultOf("COUT_CHARGE")).evaluate(v);
            assertThat(brut).as("brut " + g).isEqualByComparingTo(r.gross());
            assertThat(base).as("base " + g).isEqualByComparingTo(r.taxableBase());
            assertThat(net).as("net " + g).isCloseTo(r.netInHand(), within(new BigDecimal("0.0001")));
            assertThat(cout).as("coût " + g).isCloseTo(r.loadedCost(), within(new BigDecimal("0.0001")));
            assertThat(r.baseGross()).isEqualByComparingTo(g);
        }
    }

    @Test
    void customNetFormulaChangesTheNet() {
        BigDecimal before = gross("1500").netInHand();
        custom("NET", AssemblyFormulas.defaultOf("NET") + " - 10");
        assertThat(gross("1500").netInHand()).isEqualByComparingTo(before.subtract(BigDecimal.TEN));
    }

    @Test
    void customBaseImposableFeedsTheIrpp() {
        var before = gross("3000");
        custom("BASE_IMPOSABLE", "SALAIRE_BASE - COTIS_SAL - 200");
        var after = gross("3000");
        assertThat(after.taxableBase()).isEqualByComparingTo(before.taxableBase().subtract(new BigDecimal("200")));
        assertThat(after.irppAmount()).isLessThan(before.irppAmount());
    }

    @Test
    void netToGrossReachesTheTargetWithACustomNet() {
        custom("NET", AssemblyFormulas.defaultOf("NET") + " - 10");
        var r = simulator.computeFromNet(new BigDecimal("1200"), ps, rates(), List.of(), List.of(), "CDI", 22,
                false, 0, PayrollSimulatorService.TaxOptions.DEFAULT);
        assertThat(r.netInHand()).isCloseTo(new BigDecimal("1200"), within(new BigDecimal("0.01")));
        ps.getFormulas().clear();
        var plain = simulator.computeFromNet(new BigDecimal("1200"), ps, rates(), List.of(), List.of(), "CDI", 22,
                false, 0, PayrollSimulatorService.TaxOptions.DEFAULT);
        assertThat(r.baseGross()).isGreaterThan(plain.baseGross());
    }

    @Test
    void invalidStoredFormulaFailsLoudly() {
        custom("NET", "BASE_IMPOSABLE - INCONNUE");
        assertThatThrownBy(() -> gross("1500")).isInstanceOf(AssemblyFormulaException.class)
                .hasMessageContaining("NET");
    }
}
```

Vérifier avant de lancer : la signature exacte de `computeFromGross` / `computeFromNet` avec `TaxOptions` (lignes ~372 et ~438 de `PayrollSimulatorService`) — adapter l'ordre des arguments dans le test si besoin (gross/net, ps, rates, benefits, rubriques, contractType, joursTravailes, isMarried, children, options).

- [ ] **Step 2 : lancer** — `./mvnw -q -o test -Dtest=PayrollSimulatorServiceFormulasTest` → échec de compilation (`formulaVariables`, `getFormulas`).

- [ ] **Step 3 : `PayrollResult`** — ajouter le composant en dernier et un constructeur de compatibilité (les appels existants à 16 arguments continuent de compiler) :

```java
            /** CNSS on the meal voucher excess (null: mode NONE or no voucher). */
            TrCnssExcess trCnssExcess,
            /** Variables des formules d'assemblage (valeurs finales du mois) ; vide pour un résultat construit à la main. */
            java.util.Map<String, BigDecimal> formulaVariables
    ) {
        public PayrollResult {
            formulaVariables = formulaVariables == null ? java.util.Map.of() : java.util.Map.copyOf(formulaVariables);
        }

        /** Résultat sans variables de formules (compatibilité). */
        public PayrollResult(BigDecimal netInHand, BigDecimal netTaxable, BigDecimal taxableBase,
                             BigDecimal gross, BigDecimal loadedCost, BigDecimal irppAmount,
                             BigDecimal employeeCharges, BigDecimal employerCharges,
                             BigDecimal rubriquesCredit, BigDecimal rubriquesDebit,
                             BigDecimal employerShareRubriques, int iterationsUsed, boolean convergenceOk,
                             List<TopologicalEvaluator.EvaluatedRubrique> evaluatedRubriques,
                             List<NetGarantiLine> netGarantiLines, TrCnssExcess trCnssExcess) {
            this(netInHand, netTaxable, taxableBase, gross, loadedCost, irppAmount, employeeCharges,
                    employerCharges, rubriquesCredit, rubriquesDebit, employerShareRubriques,
                    iterationsUsed, convergenceOk, evaluatedRubriques, netGarantiLines, trCnssExcess, java.util.Map.of());
        }
```
Les deux constructeurs de compatibilité existants (14 et 15 arguments) délèguent déjà au 16 arguments : ne pas les toucher. `baseGross()` devient :

```java
        public BigDecimal baseGross() {
            BigDecimal fromFormulas = formulaVariables.get("SALAIRE_BASE");
            if (fromFormulas != null) return fromFormulas.setScale(SCALE, RoundingMode.HALF_UP);
            BigDecimal added = BigDecimal.ZERO;
            for (TopologicalEvaluator.EvaluatedRubrique er : evaluatedRubriques) {
                PayrollRubrique r = er.rubrique();
                if ("CREDIT".equals(r.getDirection()) && Boolean.TRUE.equals(r.getIsSubjectToSocialCharges()))
                    added = added.add(er.amount());
            }
            for (NetGarantiLine l : netGarantiLines) added = added.add(l.gross());
            return gross.subtract(added).setScale(SCALE, RoundingMode.HALF_UP);
        }
```
Si `ResultPersister` ou un test construit `PayrollResult` avec le nom pleinement qualifié d'une autre classe `PayrollResult` (entité du nouveau modèle), ne rien changer : seules les constructions de `PayrollSimulatorService.PayrollResult` sont concernées.

- [ ] **Step 4 : `topDown`** — modifications ciblées, dans l'ordre du code :

(a) juste après `gross = gross.setScale(SCALE, RoundingMode.HALF_UP);` :
```java
        final BigDecimal baseSalary = gross;
        final Map<String, String> customFormulas = ps.customFormulas();
```

(b) remplacer le bloc « Strata 3 — Base imposable » par :
```java
        BigDecimal taxableBase = gross
                .subtract(employeeCharges)
                .add(taxableBenefits)
                .add(taxableCredit)
                .setScale(SCALE, RoundingMode.HALF_UP);
        Map<String, BigDecimal> salaryVars = new LinkedHashMap<>();
        salaryVars.put("SALAIRE_BASE", baseSalary);
        salaryVars.put("GAINS_SOUMIS_COTIS", socialChargeAdj);
        salaryVars.put("GAINS_IMPOSABLES", taxableCredit);
        salaryVars.put("GAINS_NON_IMPOSABLES", nonTaxableCredit);
        salaryVars.put("GAINS_PAYES_EMPLOYEUR", employerPaidCredit);
        salaryVars.put("AVANTAGES_IMPOSABLES", taxableBenefits);
        salaryVars.put("AVANTAGES_NON_IMPOSABLES", nonTaxableBenefits);
        salaryVars.put("RETENUES", totalDebit);
        salaryVars.put("PART_SAL_RUBRIQUES", employeeShareTotal);
        salaryVars.put("PART_PAT_RUBRIQUES", employerShareTotal);
        salaryVars.put("COTIS_SAL", employeeCharges);
        salaryVars.put("COTIS_PAT", employerCharges);
        salaryVars.put("TR_BRUT", BigDecimal.ZERO);
        salaryVars.put("TR_IMPOSABLE", BigDecimal.ZERO);
        if (customFormulas.containsKey(AssemblyFormulas.BASE_IMPOSABLE)) {
            Map<String, BigDecimal> v = new LinkedHashMap<>(salaryVars);
            v.put(AssemblyFormulas.BRUT_MENSUEL, formula(customFormulas, AssemblyFormulas.BRUT_MENSUEL, v,
                    baseSalary.add(socialChargeAdj)));
            taxableBase = formula(customFormulas, AssemblyFormulas.BASE_IMPOSABLE, v, taxableBase);
        }
        final BigDecimal salaryTaxableBase = taxableBase;
```

(c) juste avant `BigDecimal reportedGross = …` en fin de méthode, puis remplacer le `return` :
```java
        BigDecimal reportedGross = gross.add(socialChargeAdj).setScale(SCALE, RoundingMode.HALF_UP);

        Map<String, BigDecimal> vars = new LinkedHashMap<>(salaryVars);
        vars.put("RETENUES", totalDebit);
        vars.put("COTIS_PAT", employerCharges);
        BigDecimal trGross = netGarantiLines.stream().map(NetGarantiLine::gross).reduce(BigDecimal.ZERO, BigDecimal::add);
        vars.put("TR_BRUT", trGross);
        vars.put("TR_IMPOSABLE", taxableBase.subtract(salaryTaxableBase));
        vars.put("IRPP", irpp);
        vars.put("CSS", reportedCss);
        vars.put("REGUL_TR", trCnss != null && trCnss.settledEmployee() != null ? trCnss.settledEmployee() : BigDecimal.ZERO);
        if (!customFormulas.isEmpty()) {
            reportedGross = formula(customFormulas, AssemblyFormulas.BRUT_MENSUEL, vars, reportedGross);
            vars.put(AssemblyFormulas.BRUT_MENSUEL, reportedGross);
            if (customFormulas.containsKey(AssemblyFormulas.BASE_IMPOSABLE)) {
                taxableBase = formula(customFormulas, AssemblyFormulas.BASE_IMPOSABLE, vars, taxableBase);
                netTaxable = taxableBase;
            }
            vars.put(AssemblyFormulas.BASE_IMPOSABLE, taxableBase);
            netInHand = formula(customFormulas, AssemblyFormulas.NET, vars, netInHand);
            vars.put(AssemblyFormulas.NET, netInHand);
            loadedCost = formula(customFormulas, AssemblyFormulas.COUT_CHARGE, vars, loadedCost);
        }
        vars.keySet().removeAll(AssemblyFormulas.CODES);
        return new PayrollResult(
                netInHand, netTaxable, taxableBase, reportedGross, loadedCost,
                irpp, reportedEmployeeCharges, employerCharges,
                taxableCredit.add(nonTaxableCredit), totalDebit, employerShareTotal,
                iterations, convergenceOk,
                eval.evaluatedRubriques(), List.copyOf(netGarantiLines), trCnss, vars);
```

`reportedCss` : la CSS salariale finale. Déclarer `BigDecimal reportedCss = base2EmployeeTotal;` juste après le calcul de `base2EmployeeTotal`, et dans le bloc `if (!netGarantiLines.isEmpty())` ajouter `reportedCss = runningBase2.employee();` (= CSS initiale + Σ `cssPart`, la somme télescopique de la boucle).

`trCnss.settledEmployee()` : accesseur du record `TrCnssExcess` (vérifié).

(d) méthode privée et imports (`java.util.LinkedHashMap`, `java.util.Map`, `com.daf360.payroll.engine.formula.*`) :
```java
    /** Formule personnalisée si présente, sinon la valeur du moteur ; résultat à SCALE. */
    private static BigDecimal formula(Map<String, String> custom, String code, Map<String, BigDecimal> vars,
                                      BigDecimal engineValue) {
        String expression = custom.get(code);
        if (expression == null) return engineValue;
        try {
            return AssemblyExpression.parse(expression).evaluate(vars).setScale(SCALE, RoundingMode.HALF_UP);
        } catch (AssemblyFormulaException | ArithmeticException e) {
            throw new AssemblyFormulaException("Formule " + code + " invalide : " + e.getMessage());
        }
    }
```

- [ ] **Step 5 : lancer le nouveau test** — `./mvnw -q -o test -Dtest=PayrollSimulatorServiceFormulasTest` → 5 PASS. Si `defaultFormulasReproduceTheEngineOnEveryOutput` échoue sur une variable, corriger la variable (pas la tolérance).

- [ ] **Step 6 : non-régression complète du moteur**
```bash
./mvnw -q -o test -Dtest='PayrollSimulatorService*Test,TopologicalEvaluatorTest,EmployeePayrollConfigServiceTest,RemunerationSimulationServiceTest,Cohort*Test,IndividualSimulation*Test'
```
Expected : tout PASS sans modifier de test existant (dont 462 → net 415,4005 / coût 543,1734 dans `PayrollSimulatorServiceTunisiaConfigTest`).

- [ ] **Step 7 : commit**
```bash
git add src/main/java/com/daf360/payroll/engine/PayrollSimulatorService.java src/test/java/com/daf360/payroll/engine/PayrollSimulatorServiceFormulasTest.java
git commit -m "feat(formulas): simulator exposes formula variables and applies custom assembly formulas

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5 : Service `PayrollFormulaService` (lecture, enregistrement, aperçu)

**Files :** Create `modules/parameterset/dto/PayrollFormulaDtos.java`, `modules/parameterset/service/PayrollFormulaService.java` ; Test `modules/parameterset/service/PayrollFormulaServiceTest.java`.

- [ ] **Step 1 : DTO**

```java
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
```

- [ ] **Step 2 : test qui échoue**

```java
package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollFormulaDtos.*;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollFormula;
import com.daf360.payroll.modules.parameterset.repository.ParameterSetRepository;
import com.daf360.payroll.modules.parameterset.repository.PayrollFormulaRepository;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PayrollFormulaServiceTest {

    @Mock ParameterSetRepository paramSetRepo;
    @Mock PayrollFormulaRepository formulaRepo;
    @Mock ConfigHistoryRecorder history;
    @Mock ParameterSetService parameterSetService;
    @Mock com.daf360.payroll.engine.PayrollSimulatorService simulator;
    PayrollFormulaService service;
    ParameterSet ps;

    @BeforeEach
    void setUp() {
        service = new PayrollFormulaService(paramSetRepo, formulaRepo, history, parameterSetService, simulator);
        ps = new ParameterSet();
        ps.setId(7L); ps.setPaysId(179L); ps.setVersion(5); ps.setFiscalYear(2026); ps.setStatus("ACTIVE");
        lenient().when(paramSetRepo.findById(7L)).thenReturn(Optional.of(ps));
    }

    @Test void getReturnsDefaultsWhenNothingIsStored() {
        when(formulaRepo.findByParameterSetId(7L)).thenReturn(List.of());
        FormulasResponse r = service.get(7L);
        assertThat(r.formulas()).extracting(FormulaView::code)
                .containsExactly("BRUT_MENSUEL", "BASE_IMPOSABLE", "NET", "COUT_CHARGE");
        assertThat(r.formulas()).allMatch(f -> !f.custom() && f.expression().equals(f.defaultExpression()));
        assertThat(r.variables()).isNotEmpty();
    }

    @Test void saveStoresCustomFormulaOnAnyStatusAndRecordsHistory() {
        when(formulaRepo.findByParameterSetId(7L)).thenReturn(List.of());
        service.save(7L, 42L, List.of(new FormulaInput("NET", "BASE_IMPOSABLE - IRPP - CSS")));
        verify(formulaRepo).saveAll(argThat((List<PayrollFormula> l) -> l.size() == 1
                && l.get(0).getCode().equals("NET") && l.get(0).getUpdatedBy().equals(42L)));
        verify(history).record(eq(ConfigHistoryRecorder.PARAMETER_SET), eq(7L), eq(179L), anyString(),
                eq("UPDATE_FORMULAS"), argThat(ch -> !ch.isEmpty()), isNull(), eq(false));
    }

    @Test void saveWithDefaultExpressionOrNullDeletesTheRow() {
        PayrollFormula stored = new PayrollFormula();
        stored.setParameterSetId(7L); stored.setCode("NET"); stored.setExpression("BASE_IMPOSABLE - IRPP");
        when(formulaRepo.findByParameterSetId(7L)).thenReturn(List.of(stored));
        service.save(7L, 42L, List.of(new FormulaInput("NET", null)));
        verify(formulaRepo).deleteAll(List.of(stored));
    }

    @Test void saveRejectsInvalidFormulasWithDetails() {
        assertThatThrownBy(() -> service.save(7L, 42L, List.of(new FormulaInput("NET", "BASE_IMPOSABLE - FOO"))))
                .isInstanceOf(AssemblyFormulaException.class).hasMessageContaining("FOO");
        verify(formulaRepo, never()).saveAll(any());
    }
}
```

Le service n'a pas d'exception métier dédiée : la validation lève `AssemblyFormulaException`, mappée en 422 à la Task 6. `ConfigHistoryRecorder.record(...)` prend 8 arguments (type, id, paysId, référence, action, changes, comment, always) comme dans `ParameterSetService.record`.

- [ ] **Step 3 : lancer** — `./mvnw -q -o test -Dtest=PayrollFormulaServiceTest` → échec de compilation.

- [ ] **Step 4 : implémentation**

```java
package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.engine.PayrollSimulatorService;
import com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.daf360.payroll.engine.formula.AssemblyFormulas;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollFormulaDtos.*;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollFormula;
import com.daf360.payroll.modules.parameterset.repository.ParameterSetRepository;
import com.daf360.payroll.modules.parameterset.repository.PayrollFormulaRepository;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/** Formules d'assemblage d'un jeu de paramètres : lecture, enregistrement (tout statut), aperçu. */
@Service
public class PayrollFormulaService {

    private final ParameterSetRepository paramSetRepo;
    private final PayrollFormulaRepository formulaRepo;
    private final ConfigHistoryRecorder history;
    private final ParameterSetService parameterSetService;
    private final PayrollSimulatorService simulator;

    public PayrollFormulaService(ParameterSetRepository paramSetRepo, PayrollFormulaRepository formulaRepo,
                                 ConfigHistoryRecorder history, ParameterSetService parameterSetService,
                                 PayrollSimulatorService simulator) {
        this.paramSetRepo = paramSetRepo; this.formulaRepo = formulaRepo; this.history = history;
        this.parameterSetService = parameterSetService; this.simulator = simulator;
    }

    @Transactional(readOnly = true)
    public FormulasResponse get(Long parameterSetId) {
        ParameterSet ps = find(parameterSetId);
        Map<String, String> stored = storedMap(parameterSetId);
        List<FormulaView> formulas = AssemblyFormulas.CODES.stream().map(code -> {
            String custom = stored.get(code);
            return new FormulaView(code, custom != null ? custom : AssemblyFormulas.defaultOf(code),
                    AssemblyFormulas.defaultOf(code), custom != null, List.copyOf(AssemblyFormulas.allowedNames(code)));
        }).toList();
        List<VariableView> variables = AssemblyFormulas.VARIABLES.stream()
                .map(v -> new VariableView(v.code(), v.labelFr(), v.labelEn(), v.definitionFr(), v.configLink())).toList();
        return new FormulasResponse(ps.getId(), ps.getStatus(), formulas, variables);
    }

    @Transactional
    public FormulasResponse save(Long parameterSetId, Long userId, List<FormulaInput> inputs) {
        ParameterSet ps = find(parameterSetId);
        List<String> errors = new ArrayList<>();
        Map<String, String> wanted = new LinkedHashMap<>();
        for (FormulaInput in : inputs == null ? List.<FormulaInput>of() : inputs) {
            String e = in.expression() == null ? "" : in.expression().trim();
            if (e.isEmpty() || e.equals(AssemblyFormulas.defaultOf(in.code()))) { wanted.put(in.code(), null); continue; }
            for (String err : AssemblyFormulas.validate(in.code(), e)) errors.add(in.code() + " : " + err);
            wanted.put(in.code(), e);
        }
        if (!errors.isEmpty()) throw new AssemblyFormulaException(String.join(" ; ", errors));

        List<PayrollFormula> current = formulaRepo.findByParameterSetId(parameterSetId);
        Map<String, PayrollFormula> byCode = new HashMap<>();
        current.forEach(f -> byCode.put(f.getCode(), f));
        Map<String, String> before = snapshot(current);
        List<PayrollFormula> toSave = new ArrayList<>();
        List<PayrollFormula> toDelete = new ArrayList<>();
        wanted.forEach((code, expr) -> {
            PayrollFormula f = byCode.get(code);
            if (expr == null) { if (f != null) toDelete.add(f); return; }
            if (f == null) { f = new PayrollFormula(); f.setParameterSetId(parameterSetId); f.setCode(code); }
            if (expr.equals(f.getExpression())) return;
            f.setExpression(expr); f.setUpdatedBy(userId); f.setUpdatedAt(OffsetDateTime.now());
            toSave.add(f);
        });
        if (!toDelete.isEmpty()) formulaRepo.deleteAll(toDelete);
        if (!toSave.isEmpty()) formulaRepo.saveAll(toSave);

        Map<String, String> after = new LinkedHashMap<>(before);
        wanted.forEach((code, expr) -> after.put(code, expr == null ? AssemblyFormulas.defaultOf(code) : expr));
        history.record(ConfigHistoryRecorder.PARAMETER_SET, ps.getId(), ps.getPaysId(),
                "v" + ps.getVersion() + " · " + ps.getFiscalYear(), "UPDATE_FORMULAS",
                ConfigHistoryRecorder.diff(before, after), null, false);
        return get(parameterSetId);
    }

    @Transactional(readOnly = true)
    public List<PreviewResult> preview(Long parameterSetId, PreviewRequest req) {
        ParameterSet stored = find(parameterSetId);
        Map<String, String> proposed = new LinkedHashMap<>(stored.customFormulas());
        for (FormulaInput in : req.formulas() == null ? List.<FormulaInput>of() : req.formulas()) {
            String e = in.expression() == null ? "" : in.expression().trim();
            if (e.isEmpty() || e.equals(AssemblyFormulas.defaultOf(in.code()))) proposed.remove(in.code());
            else proposed.put(in.code(), e);
        }
        ParameterSet candidate = detachedWith(stored, proposed);
        List<PreviewResult> out = new ArrayList<>();
        for (PreviewCase c : req.cases() == null ? List.<PreviewCase>of() : req.cases()) {
            PreviewSide before;
            try { before = side(run(stored, c)); }
            catch (RuntimeException e) { out.add(new PreviewResult(c.label(), null, null, e.getMessage())); continue; }
            try { out.add(new PreviewResult(c.label(), before, side(run(candidate, c)), null)); }
            catch (AssemblyFormulaException e) { out.add(new PreviewResult(c.label(), before, null, e.getMessage())); }
        }
        return out;
    }

    private PayrollResult run(ParameterSet ps, PreviewCase c) {
        String contract = c.contractType() == null ? "CDI" : c.contractType();
        var rates = parameterSetService.loadRates(ps.getId());
        var benefits = List.<com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue>of();
        var rubriques = parameterSetService.loadRubriques(ps.getId());
        boolean married = Boolean.TRUE.equals(c.married());
        int children = c.children() == null ? 0 : c.children();
        return "NET_TO_BRUT".equals(c.direction())
                ? simulator.computeFromNet(c.amount(), ps, rates, benefits, rubriques, contract, 22, married, children,
                        PayrollSimulatorService.TaxOptions.DEFAULT)
                : simulator.computeFromGross(c.amount(), ps, rates, benefits, rubriques, contract, 22, married, children,
                        PayrollSimulatorService.TaxOptions.DEFAULT);
    }

    private static PreviewSide side(PayrollResult r) {
        return new PreviewSide(r.formulaVariables(), r.gross(), r.taxableBase(), r.netInHand(), r.loadedCost(), r.baseGross());
    }

    /** Copie non gérée par JPA du jeu, avec les formules proposées : rien n'est jamais écrit. */
    private static ParameterSet detachedWith(ParameterSet stored, Map<String, String> formulas) {
        ParameterSet copy = new ParameterSet();
        BeanUtils.copyProperties(stored, copy, "formulas");
        List<PayrollFormula> list = new ArrayList<>();
        formulas.forEach((code, expr) -> {
            PayrollFormula f = new PayrollFormula();
            f.setParameterSetId(stored.getId()); f.setCode(code); f.setExpression(expr);
            list.add(f);
        });
        copy.setFormulas(list);
        return copy;
    }

    private Map<String, String> storedMap(Long id) {
        Map<String, String> m = new LinkedHashMap<>();
        formulaRepo.findByParameterSetId(id).forEach(f -> m.put(f.getCode(), f.getExpression()));
        return AssemblyFormulas.custom(m);
    }

    private static Map<String, String> snapshot(List<PayrollFormula> current) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String code : AssemblyFormulas.CODES) m.put(code, AssemblyFormulas.defaultOf(code));
        current.forEach(f -> m.put(f.getCode(), f.getExpression()));
        return m;
    }

    private ParameterSet find(Long id) {
        return paramSetRepo.findById(id).orElseThrow(() -> new NoSuchElementException("Jeu de paramètres introuvable : " + id));
    }
}
```

Avant de lancer : vérifier la signature de `computeFromNet`/`computeFromGross` (même ordre que dans `IndividualSimulationService` lignes ~182-189) et que `parameterSetService.loadRates` / `loadRubriques` existent bien (lignes ~341-360 de `ParameterSetService`) ; si `loadRubriques` ne renvoie que les actives, c'est le comportement voulu. `NoSuchElementException` est déjà mappée en 404 par `GlobalExceptionHandler` (comme `ParameterSetService.findOrThrow`).

- [ ] **Step 5 : lancer** — `./mvnw -q -o test -Dtest=PayrollFormulaServiceTest` → 4 PASS.

- [ ] **Step 6 : commit**
```bash
git add src/main/java/com/daf360/payroll/modules/parameterset/dto/PayrollFormulaDtos.java src/main/java/com/daf360/payroll/modules/parameterset/service/PayrollFormulaService.java src/test/java/com/daf360/payroll/modules/parameterset/service/PayrollFormulaServiceTest.java
git commit -m "feat(formulas): formula service (read, save on any status with history, preview)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 6 : Contrôleur

**Files :** Create `modules/parameterset/controller/PayrollFormulaController.java` ; Modify `web/GlobalExceptionHandler.java`.

- [ ] **Step 0 : 422 pour les formules invalides** — dans `GlobalExceptionHandler`, à côté du handler `CyclicDependencyException` :

```java
    @ExceptionHandler(com.daf360.payroll.engine.formula.AssemblyFormulaException.class)
    public ProblemDetail handleAssemblyFormula(com.daf360.payroll.engine.formula.AssemblyFormulaException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(422);
        pd.setDetail(ex.getMessage());
        return pd;
    }
```
Une simulation lancée avec une formule invalide en base renvoie donc aussi un 422 nommant la formule.

- [ ] **Step 1 : implémentation** (mêmes droits que `ParameterSetController` ; même contrôle de périmètre pays que `ParameterSetController.getById`, via `ParameterSetService.paysOf(id)`)

```java
package com.daf360.payroll.modules.parameterset.controller;

import com.daf360.payroll.modules.parameterset.dto.PayrollFormulaDtos.*;
import com.daf360.payroll.modules.parameterset.service.ParameterSetService;
import com.daf360.payroll.modules.parameterset.service.PayrollFormulaService;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeContext;
import com.daf360.payroll.security.PermissionCatalog;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/payroll/parameter-sets/{id}/formulas")
public class PayrollFormulaController {

    private final PayrollFormulaService service;
    private final ParameterSetService parameterSets;
    private final UserContextService userContext;

    public PayrollFormulaController(PayrollFormulaService service, ParameterSetService parameterSets,
                                    UserContextService userContext) {
        this.service = service; this.parameterSets = parameterSets; this.userContext = userContext;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET + "')")
    public FormulasResponse get(@PathVariable Long id) {
        assertInScope(id);
        return service.get(id);
    }

    @PutMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.APPROVE_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET_FAST_TRACK + "')")
    public FormulasResponse save(@PathVariable Long id, @RequestBody List<FormulaInput> formulas) {
        assertInScope(id);
        return service.save(id, userContext.currentUserId(), formulas);
    }

    @PostMapping("/preview")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.APPROVE_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET_FAST_TRACK + "')")
    public List<PreviewResult> preview(@PathVariable Long id, @RequestBody PreviewRequest req) {
        assertInScope(id);
        return service.preview(id, req);
    }

    /** Même règle que ParameterSetController.getById : hors super-admin, le pays du jeu doit être dans le périmètre. */
    private void assertInScope(Long id) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean superAdmin = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "PAYROLL_SUPER_ADMIN".equals(a.getAuthority()));
        if (superAdmin) return;
        Long paysId = parameterSets.paysOf(id);
        PaysScopeContext.PaysScope scope = userContext.getCurrentUserPaysScope();
        if (paysId == null || scope == null || !scope.allows(paysId))
            throw new AccessDeniedException("Jeu de paramètres hors de votre périmètre pays");
    }
}
```
Vérifier que `ParameterSetService.paysOf(Long)` renvoie bien le `paysId` du jeu (ligne ~377) ; sinon utiliser `getById(id).paysId()`.

- [ ] **Step 2 : suite complète** — `./mvnw -q -o test` → mêmes résultats qu'avant la branche (relever d'abord sur `origin/main` les éventuels échecs préexistants avec `git stash`-free : `git worktree add C:/Temp/pay-base origin/main && cd C:/Temp/pay-base && ./mvnw -q -o test` ; aucun nouvel échec toléré).

- [ ] **Step 3 : commit**
```bash
git add src/main/java/com/daf360/payroll/modules/parameterset/controller/PayrollFormulaController.java src/main/java/com/daf360/payroll/web/GlobalExceptionHandler.java
git commit -m "feat(formulas): REST endpoints for parameter-set formulas, 422 on invalid formula

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 7 : Migration SQL (daf360-sql)

**Files :** Create `C:/Temp/sql-formulas/db-payroll/migration/V49__payroll_formulas.sql`.

- [ ] **Step 1 : script idempotent**

```sql
-- V49 -- Formules d'assemblage du simulateur par jeu de paramètres (BRUT_MENSUEL, BASE_IMPOSABLE,
-- NET, COUT_CHARGE). Ligne absente = formule par défaut (calcul actuel). Idempotent.
IF OBJECT_ID(N'dbo.payroll_formulas', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.payroll_formulas (
        id               BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payroll_formulas PRIMARY KEY,
        parameter_set_id BIGINT         NOT NULL CONSTRAINT FK_payroll_formulas_set REFERENCES dbo.parameter_sets(id),
        code             VARCHAR(40)    NOT NULL CONSTRAINT CK_payroll_formulas_code
                             CHECK (code IN ('BRUT_MENSUEL','BASE_IMPOSABLE','NET','COUT_CHARGE')),
        expression       NVARCHAR(500)  NOT NULL,
        updated_by       BIGINT         NULL,
        updated_at       DATETIMEOFFSET NOT NULL CONSTRAINT DF_payroll_formulas_updated_at DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT UX_payroll_formulas_set_code UNIQUE (parameter_set_id, code)
    );
END
GO
```

- [ ] **Step 2 : appliquer en local et vérifier**
```powershell
cd C:\Temp\sql-formulas; .\apply.ps1 -Db payroll -Target local -Only db-payroll/migration/V49__payroll_formulas.sql
```
Puis une requête (fichier SQL passé au helper `q.sh` du scratchpad, `USE DAF360_PAYROLL;` dedans) : `SELECT COUNT(*) FROM dbo.payroll_formulas;` → `0`. Relancer `apply.ps1` une 2ᵉ fois → aucune erreur (idempotent).

- [ ] **Step 3 : commit**
```bash
cd C:/Temp/sql-formulas && git add db-payroll/migration/V49__payroll_formulas.sql
git commit -m "feat(payroll): V49 payroll_formulas table

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 8 : Front — appels API et utilitaire de texte de formule

**Files :** Modify `C:/Temp/payf-formulas/src/app/core/payroll-api.service.ts` ; Create `src/app/modules/parameter-sets/formulas/formula-text.ts` + `.spec.ts`.

- [ ] **Step 1 : types + appels** — ajouter près des autres types exportés du fichier :

```ts
export interface PayrollFormulaView { code: string; expression: string; defaultExpression: string; custom: boolean; allowedNames: string[]; }
export interface PayrollFormulaVariable { code: string; labelFr: string; labelEn: string; definitionFr: string; configLink: string; }
export interface PayrollFormulasResponse { parameterSetId: number; status: string; formulas: PayrollFormulaView[]; variables: PayrollFormulaVariable[]; }
export interface PayrollFormulaInput { code: string; expression: string | null; }
export interface PayrollFormulaPreviewCase { label: string; direction: 'BRUT_TO_NET' | 'NET_TO_BRUT'; amount: number; contractType: string; married: boolean; children: number; }
export interface PayrollFormulaPreviewSide { variables: Record<string, number>; brutMensuel: number; baseImposable: number; net: number; coutCharge: number; salaireBase: number; }
export interface PayrollFormulaPreviewResult { label: string; before: PayrollFormulaPreviewSide | null; after: PayrollFormulaPreviewSide | null; error: string | null; }
```
et dans la classe :
```ts
  getFormulas(parameterSetId: number): Observable<PayrollFormulasResponse> {
    return this.http.get<PayrollFormulasResponse>(`${this.base}/parameter-sets/${parameterSetId}/formulas`);
  }

  saveFormulas(parameterSetId: number, formulas: PayrollFormulaInput[]): Observable<PayrollFormulasResponse> {
    return this.http.put<PayrollFormulasResponse>(`${this.base}/parameter-sets/${parameterSetId}/formulas`, formulas);
  }

  previewFormulas(parameterSetId: number, formulas: PayrollFormulaInput[], cases: PayrollFormulaPreviewCase[]): Observable<PayrollFormulaPreviewResult[]> {
    return this.http.post<PayrollFormulaPreviewResult[]>(`${this.base}/parameter-sets/${parameterSetId}/formulas/preview`, { formulas, cases });
  }
```

- [ ] **Step 2 : test de l'utilitaire (qui échoue)** — `formula-text.spec.ts` :

```ts
import { describe, expect, it } from 'vitest';
import { checkFormula, tokenize } from './formula-text';

describe('formula-text', () => {
  it('splits a formula into names, operators and numbers', () => {
    expect(tokenize('NET - 10 * (IRPP)')).toEqual([
      { kind: 'name', text: 'NET' }, { kind: 'op', text: '-' }, { kind: 'number', text: '10' },
      { kind: 'op', text: '*' }, { kind: 'op', text: '(' }, { kind: 'name', text: 'IRPP' }, { kind: 'op', text: ')' },
    ]);
  });

  it('reports unknown names and unbalanced parentheses', () => {
    const allowed = ['BASE_IMPOSABLE', 'IRPP'];
    expect(checkFormula('BASE_IMPOSABLE - IRPP', allowed)).toEqual([]);
    expect(checkFormula('BASE_IMPOSABLE - FOO', allowed)).toEqual([{ key: 'UNKNOWN', name: 'FOO' }]);
    expect(checkFormula('(BASE_IMPOSABLE - IRPP', allowed)).toEqual([{ key: 'PARENS' }]);
    expect(checkFormula('   ', allowed)).toEqual([{ key: 'EMPTY' }]);
  });

  it('accepts the functions known by the server', () => {
    expect(checkFormula('max(IRPP, 0)', ['IRPP'])).toEqual([]);
  });
});
```

- [ ] **Step 3 : lancer** — `cd C:/Temp/payf-formulas && npx vitest run --globals src/app/modules/parameter-sets/formulas` → échec (module absent).

- [ ] **Step 4 : implémentation** — `formula-text.ts` :

```ts
/** Découpage et contrôle local d'une formule d'assemblage (le serveur refait la validation complète). */
export type FormulaToken = { kind: 'name' | 'number' | 'op'; text: string };
export type FormulaIssue = { key: 'EMPTY' | 'PARENS' | 'UNKNOWN'; name?: string };

const FUNCTIONS = new Set(['min', 'max', 'abs', 'round']);

export function tokenize(expression: string): FormulaToken[] {
  const out: FormulaToken[] = [];
  const re = /\s*([A-Za-z_][A-Za-z0-9_]*|\d+(?:\.\d+)?|[-+*/(),])/y;
  let m: RegExpExecArray | null;
  re.lastIndex = 0;
  while ((m = re.exec(expression)) !== null) {
    const t = m[1];
    out.push({ kind: /^[A-Za-z_]/.test(t) ? 'name' : /^\d/.test(t) ? 'number' : 'op', text: t });
    if (re.lastIndex >= expression.length) break;
  }
  return out;
}

export function checkFormula(expression: string, allowedNames: string[]): FormulaIssue[] {
  if (!expression.trim()) return [{ key: 'EMPTY' }];
  const issues: FormulaIssue[] = [];
  let depth = 0;
  for (const ch of expression) {
    if (ch === '(') depth++;
    if (ch === ')') depth--;
    if (depth < 0) break;
  }
  if (depth !== 0) issues.push({ key: 'PARENS' });
  const allowed = new Set(allowedNames);
  for (const t of tokenize(expression)) {
    if (t.kind === 'name' && !allowed.has(t.text) && !FUNCTIONS.has(t.text.toLowerCase())
        && !issues.some(i => i.name === t.text)) {
      issues.push({ key: 'UNKNOWN', name: t.text });
    }
  }
  return issues;
}
```

- [ ] **Step 5 : lancer** — `npx vitest run --globals src/app/modules/parameter-sets/formulas` → 3 PASS.

- [ ] **Step 6 : commit**
```bash
cd C:/Temp/payf-formulas && git add src/app/core/payroll-api.service.ts src/app/modules/parameter-sets/formulas/formula-text.ts src/app/modules/parameter-sets/formulas/formula-text.spec.ts
git commit -m "feat(formulas): API calls and local formula tokenizer/checker

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 9 : Front — panneau « Formules de calcul »

**Files :** Create `src/app/modules/parameter-sets/formulas/payroll-formulas-panel.component.ts`, `.html`, `.scss`.

Comportement :
- entrée `set` (`ParameterSetDto` : `id`, `status`, `version`) ; sortie `openConfig` (`'charges' | 'rubriques' | 'benefits' | 'irpp'`) pour basculer vers l'onglet lié ;
- au chargement : `getFormulas(set.id)` ; une carte par formule (ordre serveur) ; ligne « Salaire de base » en lecture : `BRUT_MENSUEL − GAINS_SOUMIS_COTIS − TR_BRUT` si `BRUT_MENSUEL` n'est pas personnalisée, sinon le texte `PAYROLL.FORMULAS.BASE_SOLVED` ;
- affichage : jetons de `tokenize()` ; un jeton `name` qui est une variable devient une puce cliquable qui affiche sa définition et un lien « Voir la configuration » (émet `openConfig` sauf `input`) ; badge « Personnalisée » / « Par défaut » ;
- bouton « Modifier » → zone de texte, puces `allowedNames` cliquables qui insèrent le nom à la position du curseur, erreurs de `checkFormula()` sous la zone, bouton « Revenir au défaut » (remet `defaultExpression`) ;
- bandeau si `set.status === 'ACTIVE'` : `PAYROLL.FORMULAS.ACTIVE_WARNING` ;
- section aperçu : 3 cas — référence A (`BRUT_TO_NET`, 462, CDI, célibataire, 0 enfant), référence B (`BRUT_TO_NET`, 15278.572, CDI, marié, 2 enfants), cas libre éditable (sens, montant, contrat, marié, enfants) ; bouton « Lancer l'aperçu » → `previewFormulas` ; tableau par cas : lignes Brut mensuel / Base imposable / Net / Coût chargé / Salaire de base puis les variables ; colonnes Avant / Après / Écart (écart ≠ 0 en couleur) ; une erreur de cas s'affiche à sa place ;
- « Enregistrer » actif seulement si aucune erreur locale, au moins une formule modifiée, et un aperçu lancé **après** la dernière frappe (signal `previewStale`) ; succès → recharge + notification ; erreur 422 → message serveur affiché.

- [ ] **Step 1 : composant** — `payroll-formulas-panel.component.ts` :

```ts
import { ChangeDetectionStrategy, Component, computed, effect, inject, input, output, signal } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  PayrollApiService, PayrollFormulaInput, PayrollFormulaPreviewCase, PayrollFormulaPreviewResult,
  PayrollFormulaVariable, PayrollFormulaView,
} from '../../../core/payroll-api.service';
import { checkFormula, FormulaIssue, tokenize } from './formula-text';

type ConfigLink = 'charges' | 'rubriques' | 'benefits' | 'irpp';
interface EditState { code: string; text: string; }

@Component({
  selector: 'app-payroll-formulas-panel',
  standalone: true,
  imports: [FormsModule, TranslateModule, DecimalPipe],
  templateUrl: './payroll-formulas-panel.component.html',
  styleUrl: './payroll-formulas-panel.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PayrollFormulasPanelComponent {
  private readonly api = inject(PayrollApiService);
  private readonly i18n = inject(TranslateService);

  readonly set = input.required<{ id: number; status: string; version: number }>();
  readonly openConfig = output<ConfigLink>();

  readonly loading = signal(true);
  readonly error = signal<string | null>(null);
  readonly formulas = signal<PayrollFormulaView[]>([]);
  readonly variables = signal<PayrollFormulaVariable[]>([]);
  /** code → texte en cours (formules modifiées seulement). */
  readonly drafts = signal<Record<string, string>>({});
  readonly editing = signal<EditState | null>(null);
  readonly selectedVar = signal<PayrollFormulaVariable | null>(null);
  readonly preview = signal<PayrollFormulaPreviewResult[] | null>(null);
  readonly previewStale = signal(true);
  readonly previewing = signal(false);
  readonly saving = signal(false);
  readonly freeCase = signal<PayrollFormulaPreviewCase>({
    label: 'LIBRE', direction: 'BRUT_TO_NET', amount: 2000, contractType: 'CDI', married: false, children: 0,
  });

  readonly varByCode = computed(() => new Map(this.variables().map(v => [v.code, v])));
  readonly isActive = computed(() => this.set().status === 'ACTIVE');
  readonly changed = computed(() => Object.keys(this.drafts()).length > 0);
  readonly issues = computed<Record<string, FormulaIssue[]>>(() => {
    const out: Record<string, FormulaIssue[]> = {};
    for (const f of this.formulas()) {
      const text = this.drafts()[f.code];
      if (text !== undefined) out[f.code] = checkFormula(text, f.allowedNames);
    }
    return out;
  });
  readonly hasIssues = computed(() => Object.values(this.issues()).some(l => l.length > 0));
  readonly canSave = computed(() => this.changed() && !this.hasIssues() && !this.previewStale() && !this.saving());
  readonly brutCustom = computed(() => {
    const brut = this.formulas().find(f => f.code === 'BRUT_MENSUEL');
    const draft = this.drafts()['BRUT_MENSUEL'];
    return draft !== undefined ? draft.trim() !== brut?.defaultExpression : !!brut?.custom;
  });

  constructor() {
    effect(() => { const id = this.set().id; this.load(id); });
  }

  textOf(f: PayrollFormulaView): string { return this.drafts()[f.code] ?? f.expression; }
  tokens(f: PayrollFormulaView) { return tokenize(this.textOf(f)); }
  label(v: PayrollFormulaVariable): string { return this.i18n.currentLang === 'en' ? v.labelEn : v.labelFr; }

  startEdit(f: PayrollFormulaView): void { this.editing.set({ code: f.code, text: this.textOf(f) }); }

  onEditText(text: string): void {
    const e = this.editing();
    if (!e) return;
    this.editing.set({ ...e, text });
    this.setDraft(e.code, text);
  }

  insert(name: string, area: HTMLTextAreaElement): void {
    const e = this.editing();
    if (!e) return;
    const start = area.selectionStart ?? e.text.length, end = area.selectionEnd ?? e.text.length;
    const text = e.text.slice(0, start) + name + e.text.slice(end);
    this.onEditText(text);
    queueMicrotask(() => { area.focus(); area.selectionStart = area.selectionEnd = start + name.length; });
  }

  resetToDefault(f: PayrollFormulaView): void {
    this.editing.set({ code: f.code, text: f.defaultExpression });
    this.setDraft(f.code, f.defaultExpression);
  }

  closeEdit(): void { this.editing.set(null); }

  cancelAll(): void {
    this.drafts.set({}); this.editing.set(null); this.preview.set(null); this.previewStale.set(true);
  }

  showVar(name: string): void { this.selectedVar.set(this.varByCode().get(name) ?? null); }

  goToConfig(v: PayrollFormulaVariable): void {
    if (v.configLink !== 'input') this.openConfig.emit(v.configLink as ConfigLink);
  }

  updateFreeCase(patch: Partial<PayrollFormulaPreviewCase>): void {
    this.freeCase.update(c => ({ ...c, ...patch }));
    this.previewStale.set(true);
  }

  runPreview(): void {
    const cases: PayrollFormulaPreviewCase[] = [
      { label: 'REF_A', direction: 'BRUT_TO_NET', amount: 462, contractType: 'CDI', married: false, children: 0 },
      { label: 'REF_B', direction: 'BRUT_TO_NET', amount: 15278.572, contractType: 'CDI', married: true, children: 2 },
      this.freeCase(),
    ];
    this.previewing.set(true);
    this.api.previewFormulas(this.set().id, this.inputs(), cases).subscribe({
      next: r => { this.preview.set(r); this.previewStale.set(false); this.previewing.set(false); },
      error: err => { this.error.set(this.message(err)); this.previewing.set(false); },
    });
  }

  save(): void {
    if (!this.canSave()) return;
    this.saving.set(true);
    this.api.saveFormulas(this.set().id, this.inputs()).subscribe({
      next: r => {
        this.formulas.set(r.formulas); this.variables.set(r.variables);
        this.cancelAll(); this.saving.set(false);
      },
      error: err => { this.error.set(this.message(err)); this.saving.set(false); },
    });
  }

  delta(before: number | undefined, after: number | undefined): number {
    return (after ?? 0) - (before ?? 0);
  }

  resultRows(r: PayrollFormulaPreviewResult): { key: string; before?: number; after?: number }[] {
    const main = [
      { key: 'BRUT_MENSUEL', before: r.before?.brutMensuel, after: r.after?.brutMensuel },
      { key: 'BASE_IMPOSABLE', before: r.before?.baseImposable, after: r.after?.baseImposable },
      { key: 'NET', before: r.before?.net, after: r.after?.net },
      { key: 'COUT_CHARGE', before: r.before?.coutCharge, after: r.after?.coutCharge },
      { key: 'SALAIRE_BASE', before: r.before?.salaireBase, after: r.after?.salaireBase },
    ];
    const vars = this.variables().filter(v => v.code !== 'SALAIRE_BASE').map(v => ({
      key: v.code, before: r.before?.variables[v.code], after: r.after?.variables[v.code],
    }));
    return [...main, ...vars];
  }

  private setDraft(code: string, text: string): void {
    const f = this.formulas().find(x => x.code === code);
    this.drafts.update(d => {
      const next = { ...d };
      if (f && text.trim() === f.expression.trim()) delete next[code]; else next[code] = text;
      return next;
    });
    this.previewStale.set(true);
  }

  private inputs(): PayrollFormulaInput[] {
    return Object.entries(this.drafts()).map(([code, text]) => {
      const f = this.formulas().find(x => x.code === code);
      return { code, expression: f && text.trim() === f.defaultExpression ? null : text.trim() };
    });
  }

  private load(id: number): void {
    this.loading.set(true); this.error.set(null);
    this.api.getFormulas(id).subscribe({
      next: r => { this.formulas.set(r.formulas); this.variables.set(r.variables); this.cancelAll(); this.loading.set(false); },
      error: err => { this.error.set(this.message(err)); this.loading.set(false); },
    });
  }

  private message(err: unknown): string {
    const e = err as { error?: { message?: string; detail?: string } ; message?: string };
    return e?.error?.message ?? e?.error?.detail ?? e?.message ?? this.i18n.instant('PAYROLL.FORMULAS.ERROR');
  }
}
```

- [ ] **Step 2 : gabarit** — `payroll-formulas-panel.component.html` :

```html
@if (loading()) {
  <p class="pf-muted">{{ 'PAYROLL.FORMULAS.LOADING' | translate }}</p>
} @else {
  @if (error()) { <div class="pf-error" role="alert">{{ error() }}</div> }
  @if (isActive()) { <div class="pf-warning">{{ 'PAYROLL.FORMULAS.ACTIVE_WARNING' | translate }}</div> }
  <p class="pf-muted">{{ 'PAYROLL.FORMULAS.INTRO' | translate }}</p>

  <section class="pf-list">
    @for (f of formulas(); track f.code) {
      <article class="pf-card">
        <header class="pf-card__head">
          <h3>{{ ('PAYROLL.FORMULAS.CODE.' + f.code) | translate }}</h3>
          <span class="pf-badge" [class.pf-badge--custom]="f.custom || drafts()[f.code] !== undefined">
            {{ (drafts()[f.code] !== undefined ? 'PAYROLL.FORMULAS.MODIFIED'
                : f.custom ? 'PAYROLL.FORMULAS.CUSTOM' : 'PAYROLL.FORMULAS.DEFAULT') | translate }}
          </span>
          <button type="button" class="pf-link" (click)="startEdit(f)">{{ 'PAYROLL.FORMULAS.EDIT' | translate }}</button>
        </header>
        <p class="pf-formula">
          <span class="pf-name">{{ f.code }}</span> =
          @for (t of tokens(f); track $index) {
            @if (t.kind === 'name' && varByCode().has(t.text)) {
              <button type="button" class="pf-chip" (click)="showVar(t.text)">{{ t.text }}</button>
            } @else if (t.kind === 'name') {
              <span class="pf-name">{{ t.text }}</span>
            } @else { <span class="pf-op">{{ t.text }}</span> }
          }
        </p>
        @if (editing()?.code === f.code) {
          <div class="pf-editor">
            <textarea #area rows="3" [ngModel]="editing()!.text" (ngModelChange)="onEditText($event)"
              [attr.aria-label]="('PAYROLL.FORMULAS.CODE.' + f.code) | translate"></textarea>
            <div class="pf-chips">
              @for (n of f.allowedNames; track n) {
                <button type="button" class="pf-chip pf-chip--small" (click)="insert(n, area)">{{ n }}</button>
              }
            </div>
            @for (i of issues()[f.code] ?? []; track $index) {
              <p class="pf-issue">{{ ('PAYROLL.FORMULAS.ISSUE.' + i.key) | translate: { name: i.name } }}</p>
            }
            <div class="pf-actions">
              <button type="button" class="pf-link" (click)="resetToDefault(f)">{{ 'PAYROLL.FORMULAS.RESET' | translate }}</button>
              <button type="button" class="pf-link" (click)="closeEdit()">{{ 'PAYROLL.FORMULAS.CLOSE' | translate }}</button>
            </div>
          </div>
        }
      </article>
    }
    <article class="pf-card pf-card--readonly">
      <header class="pf-card__head"><h3>{{ 'PAYROLL.FORMULAS.CODE.SALAIRE_BASE' | translate }}</h3></header>
      @if (brutCustom()) {
        <p class="pf-muted">{{ 'PAYROLL.FORMULAS.BASE_SOLVED' | translate }}</p>
      } @else {
        <p class="pf-formula"><span class="pf-name">SALAIRE_BASE</span> = <span class="pf-name">BRUT_MENSUEL</span>
          <span class="pf-op">-</span> <button type="button" class="pf-chip" (click)="showVar('GAINS_SOUMIS_COTIS')">GAINS_SOUMIS_COTIS</button>
          <span class="pf-op">-</span> <button type="button" class="pf-chip" (click)="showVar('TR_BRUT')">TR_BRUT</button></p>
        <p class="pf-muted">{{ 'PAYROLL.FORMULAS.BASE_HINT' | translate }}</p>
      }
    </article>
  </section>

  @if (selectedVar(); as v) {
    <aside class="pf-var" role="dialog" [attr.aria-label]="label(v)">
      <h4>{{ v.code }} — {{ label(v) }}</h4>
      <p>{{ v.definitionFr }}</p>
      @if (v.configLink !== 'input') {
        <button type="button" class="pf-link" (click)="goToConfig(v)">{{ 'PAYROLL.FORMULAS.SEE_CONFIG' | translate }}</button>
      }
      <button type="button" class="pf-link" (click)="selectedVar.set(null)">{{ 'PAYROLL.FORMULAS.CLOSE' | translate }}</button>
    </aside>
  }

  <section class="pf-preview">
    <h3>{{ 'PAYROLL.FORMULAS.PREVIEW_TITLE' | translate }}</h3>
    <div class="pf-free">
      <label>{{ 'PAYROLL.FORMULAS.DIRECTION' | translate }}
        <select [ngModel]="freeCase().direction" (ngModelChange)="updateFreeCase({ direction: $event })">
          <option value="BRUT_TO_NET">BRUT → NET</option><option value="NET_TO_BRUT">NET → BRUT</option>
        </select></label>
      <label>{{ 'PAYROLL.FORMULAS.AMOUNT' | translate }}
        <input type="number" [ngModel]="freeCase().amount" (ngModelChange)="updateFreeCase({ amount: +$event })" /></label>
      <label>{{ 'PAYROLL.FORMULAS.CONTRACT' | translate }}
        <input type="text" [ngModel]="freeCase().contractType" (ngModelChange)="updateFreeCase({ contractType: $event })" /></label>
      <label><input type="checkbox" [ngModel]="freeCase().married" (ngModelChange)="updateFreeCase({ married: $event })" />
        {{ 'PAYROLL.FORMULAS.MARRIED' | translate }}</label>
      <label>{{ 'PAYROLL.FORMULAS.CHILDREN' | translate }}
        <input type="number" min="0" [ngModel]="freeCase().children" (ngModelChange)="updateFreeCase({ children: +$event })" /></label>
      <button type="button" class="pf-btn" [disabled]="previewing() || hasIssues()" (click)="runPreview()">
        {{ 'PAYROLL.FORMULAS.RUN_PREVIEW' | translate }}</button>
    </div>
    @if (preview(); as results) {
      @if (previewStale()) { <p class="pf-warning">{{ 'PAYROLL.FORMULAS.PREVIEW_STALE' | translate }}</p> }
      @for (r of results; track r.label) {
        <h4>{{ ('PAYROLL.FORMULAS.CASE.' + r.label) | translate }}</h4>
        @if (r.error) { <p class="pf-error">{{ r.error }}</p> }
        @if (r.before) {
          <div class="pf-table-wrap"><table class="pf-table">
            <thead><tr><th></th><th>{{ 'PAYROLL.FORMULAS.BEFORE' | translate }}</th>
              <th>{{ 'PAYROLL.FORMULAS.AFTER' | translate }}</th><th>{{ 'PAYROLL.FORMULAS.DELTA' | translate }}</th></tr></thead>
            <tbody>
              @for (row of resultRows(r); track row.key) {
                <tr [class.pf-row--diff]="delta(row.before, row.after) !== 0">
                  <th scope="row">{{ row.key }}</th>
                  <td>{{ row.before | number: '1.3-3' }}</td>
                  <td>{{ row.after | number: '1.3-3' }}</td>
                  <td>{{ delta(row.before, row.after) | number: '1.3-3' }}</td>
                </tr>
              }
            </tbody>
          </table></div>
        }
      }
    }
  </section>

  <footer class="pf-footer">
    <button type="button" class="pf-link" [disabled]="!changed()" (click)="cancelAll()">{{ 'PAYROLL.FORMULAS.CANCEL' | translate }}</button>
    <button type="button" class="pf-btn" [disabled]="!canSave()" (click)="save()">{{ 'PAYROLL.FORMULAS.SAVE' | translate }}</button>
    @if (changed() && previewStale()) { <span class="pf-muted">{{ 'PAYROLL.FORMULAS.SAVE_NEEDS_PREVIEW' | translate }}</span> }
  </footer>
}
```

- [ ] **Step 3 : styles** — `payroll-formulas-panel.component.scss` (variables CSS du thème existant si disponibles, sinon valeurs neutres) :

```scss
:host { display: block; }
.pf-muted { color: #55606b; font-size: 13px; }
.pf-error { background: #fdecea; color: #a12a1f; padding: 8px 12px; border-radius: 6px; margin: 8px 0; }
.pf-warning { background: #fff4d6; color: #6b4e00; padding: 8px 12px; border-radius: 6px; margin: 8px 0; }
.pf-list { display: grid; gap: 12px; margin: 12px 0; }
.pf-card { border: 1px solid #dde2e6; border-radius: 8px; padding: 12px 16px; background: #fff; }
.pf-card--readonly { background: #f7f9fa; }
.pf-card__head { display: flex; align-items: center; gap: 12px; h3 { margin: 0; font-size: 15px; flex: 1; } }
.pf-badge { font-size: 12px; padding: 2px 8px; border-radius: 999px; background: #eef1f3; }
.pf-badge--custom { background: #ffe9a8; }
.pf-formula { font-family: ui-monospace, Consolas, monospace; font-size: 13px; line-height: 2; margin: 8px 0 0; }
.pf-name { font-weight: 600; }
.pf-op { margin: 0 4px; }
.pf-chip { border: 1px solid #9fb8c9; background: #eef5fa; border-radius: 6px; padding: 1px 6px; cursor: pointer; font: inherit; }
.pf-chip--small { font-size: 12px; }
.pf-chip:focus-visible, .pf-link:focus-visible, .pf-btn:focus-visible { outline: 2px solid #3d5566; outline-offset: 2px; }
.pf-editor { margin-top: 8px; textarea { width: 100%; font-family: ui-monospace, Consolas, monospace; font-size: 14px; } }
.pf-chips { display: flex; flex-wrap: wrap; gap: 6px; margin: 6px 0; }
.pf-issue { color: #a12a1f; font-size: 13px; margin: 2px 0; }
.pf-actions, .pf-footer { display: flex; gap: 12px; align-items: center; margin-top: 8px; }
.pf-link { background: none; border: 0; color: #3d5566; cursor: pointer; padding: 6px 0; font: inherit; text-decoration: underline; }
.pf-btn { background: #1f6f73; color: #fff; border: 0; border-radius: 6px; padding: 8px 16px; cursor: pointer; min-height: 36px; }
.pf-btn:disabled, .pf-link:disabled { opacity: .5; cursor: default; }
.pf-var { border: 1px solid #9fb8c9; border-radius: 8px; padding: 12px 16px; background: #f4f8fb; margin: 8px 0; }
.pf-preview { margin-top: 20px; }
.pf-free { display: flex; flex-wrap: wrap; gap: 12px; align-items: end; label { display: flex; flex-direction: column; font-size: 13px; } }
.pf-table-wrap { overflow-x: auto; }
.pf-table { border-collapse: collapse; width: 100%; font-size: 13px; margin: 6px 0 14px;
  th, td { padding: 4px 8px; border-bottom: 1px solid #eef1f3; text-align: right; }
  th[scope=row] { text-align: left; font-weight: 500; } }
.pf-row--diff td { background: #fff7e0; font-weight: 600; }
```

- [ ] **Step 4 : vérifier la compilation sans casser le serveur de dev** — `cd C:/Temp/payf-formulas && npx ng build --configuration development --output-path C:/Temp/payf-formulas-build` (le worktree n'est pas servi ; sortie hors `dist/`). Expected : build OK.

- [ ] **Step 5 : commit**
```bash
git add src/app/modules/parameter-sets/formulas/payroll-formulas-panel.component.ts src/app/modules/parameter-sets/formulas/payroll-formulas-panel.component.html src/app/modules/parameter-sets/formulas/payroll-formulas-panel.component.scss
git commit -m "feat(formulas): formulas panel (view, edit, preview, save)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 10 : Front — onglet, copie à la création, traductions

**Files :** Modify `src/app/modules/parameter-sets/parameter-sets.component.ts`, `.html`, `public/i18n/fr.json`, `public/i18n/en.json`.

- [ ] **Step 1 : onglet** — dans `detailTabs` (vers la ligne 595), ajouter après `irpp` :
```ts
      { id: 'formulas', label: this.t('PAYROLL.PARAMETER_SETS.TAB_FORMULAS'), icon: 'function' },
```
Importer `PayrollFormulasPanelComponent` et l'ajouter au tableau `imports` du composant. Dans le `.html`, dans le `@switch (detailTab())` du détail (à côté de `@case ('history')`), ajouter :
```html
            @case ('formulas') {
                <app-payroll-formulas-panel [set]="ps" (openConfig)="detailTab.set($event)" />
            }
```
Masquer « Tout modifier » et « Ajouter » pour cet onglet : remplacer `@if (detailTab() !== 'benefits' && detailTab() !== 'history')` par `@if (detailTab() !== 'benefits' && detailTab() !== 'history' && detailTab() !== 'formulas')` et `@if (detailTab() !== 'history')` par `@if (detailTab() !== 'history' && detailTab() !== 'formulas')`.

- [ ] **Step 2 : copie des formules à la création d'un jeu** — repérer la méthode qui appelle `api.createParameterSet(...)` (recherche `createParameterSet(` dans le composant) et le jeu source utilisé pour pré-remplir le formulaire (champ qui contient les taux copiés, ex. l'actif du pays). Remplacer le `subscribe` de création par une chaîne qui recopie les formules personnalisées du jeu source :
```ts
    const sourceId = /* id du jeu dont le formulaire a été pré-rempli, null si création vierge */;
    this.api.createParameterSet(req).pipe(
      switchMap(created => !sourceId ? of(created) : this.api.getFormulas(sourceId).pipe(
        map(r => r.formulas.filter(f => f.custom).map(f => ({ code: f.code, expression: f.expression }))),
        switchMap(custom => custom.length ? this.api.saveFormulas(created.id, custom).pipe(map(() => created)) : of(created)),
      )),
    ).subscribe(/* même next/error qu'avant */);
```
(imports `switchMap`, `map`, `of` de `rxjs` / `rxjs/operators` selon le style du fichier). Si le formulaire ne garde aucune trace du jeu source, ajouter un signal `createSourceSetId` mis à jour là où le pré-remplissage est fait.

- [ ] **Step 3 : traductions** — ajouter dans `fr.json` sous `PAYROLL.PARAMETER_SETS` : `"TAB_FORMULAS": "Formules"` ; et un bloc `PAYROLL.FORMULAS` :
```json
"FORMULAS": {
  "LOADING": "Chargement des formules…",
  "ERROR": "Les formules n'ont pas pu être chargées.",
  "INTRO": "Formules qui assemblent le brut, la base imposable, le net et le coût chargé du simulateur. Cliquez sur une variable pour voir d'où elle vient.",
  "ACTIVE_WARNING": "Ce jeu est actif : une formule enregistrée s'applique aux prochaines simulations.",
  "CODE": { "BRUT_MENSUEL": "Brut mensuel", "BASE_IMPOSABLE": "Base imposable", "NET": "Net à payer", "COUT_CHARGE": "Coût chargé", "SALAIRE_BASE": "Salaire de base" },
  "DEFAULT": "Par défaut", "CUSTOM": "Personnalisée", "MODIFIED": "Modifiée (non enregistrée)",
  "EDIT": "Modifier", "RESET": "Revenir au défaut", "CLOSE": "Fermer", "SEE_CONFIG": "Voir la configuration",
  "BASE_HINT": "Le salaire de base est saisi (brut → net) ou trouvé par le moteur (net → brut) ; il se modifie via le brut mensuel.",
  "BASE_SOLVED": "Le brut mensuel est personnalisé : le salaire de base est l'inconnue résolue par le moteur.",
  "ISSUE": { "EMPTY": "La formule est vide.", "PARENS": "Parenthèses non équilibrées.", "UNKNOWN": "{{name}} n'est pas utilisable dans cette formule." },
  "PREVIEW_TITLE": "Aperçu avant / après",
  "DIRECTION": "Sens", "AMOUNT": "Montant", "CONTRACT": "Contrat", "MARRIED": "Marié(e)", "CHILDREN": "Enfants",
  "RUN_PREVIEW": "Lancer l'aperçu",
  "PREVIEW_STALE": "Les formules ont changé depuis l'aperçu : relancez-le.",
  "CASE": { "REF_A": "Référence A — brut 462, célibataire, CDI", "REF_B": "Référence B — brut 15 278,572, marié, 2 enfants, CDI", "LIBRE": "Cas libre" },
  "BEFORE": "Avant", "AFTER": "Après", "DELTA": "Écart",
  "CANCEL": "Annuler les modifications", "SAVE": "Enregistrer",
  "SAVE_NEEDS_PREVIEW": "Lancez l'aperçu après la dernière modification pour pouvoir enregistrer."
}
```
et l'équivalent anglais dans `en.json` (`"TAB_FORMULAS": "Formulas"`, mêmes clés traduites : "Loading formulas…", "Formulas could not be loaded.", "Formulas that assemble the simulator's gross, taxable base, net and loaded cost. Click a variable to see where it comes from.", "This set is active: a saved formula applies to the next simulations.", CODE → "Monthly gross", "Taxable base", "Net pay", "Loaded cost", "Base salary"; "Default", "Custom", "Modified (not saved)", "Edit", "Reset to default", "Close", "See configuration", "The base salary is entered (gross → net) or found by the engine (net → gross); change it through the monthly gross.", "The monthly gross is custom: the base salary is the unknown solved by the engine.", ISSUE → "The formula is empty.", "Unbalanced parentheses.", "{{name}} cannot be used in this formula.", "Before / after preview", "Direction", "Amount", "Contract", "Married", "Children", "Run preview", "Formulas changed since the preview: run it again.", CASE → "Reference A — gross 462, single, CDI", "Reference B — gross 15,278.572, married, 2 children, CDI", "Free case", "Before", "After", "Difference", "Discard changes", "Save", "Run the preview after the last change to save.").

Vérifier que les JSON restent valides : `node -e "JSON.parse(require('fs').readFileSync('public/i18n/fr.json','utf8'));JSON.parse(require('fs').readFileSync('public/i18n/en.json','utf8'))"`.

- [ ] **Step 4 : tests et build** — `npx vitest run --globals src/app/modules/parameter-sets` puis `npx ng build --configuration development --output-path C:/Temp/payf-formulas-build` → OK.

- [ ] **Step 5 : commit**
```bash
git add src/app/modules/parameter-sets/parameter-sets.component.ts src/app/modules/parameter-sets/parameter-sets.component.html public/i18n/fr.json public/i18n/en.json
git commit -m "feat(formulas): formulas tab in parameter sets, copy on new version, i18n

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 11 : Vérification de bout en bout (local)

- [ ] **Step 1 : backend local sur la branche** — construire l'image payroll-backend de dev depuis `C:/Temp/pay-formulas` (même méthode que pour la clôture de paie : sauvegarder d'abord l'image courante sous un tag `:before-formulas`, puis rebuild + `docker compose up -d` du service payroll). Vérifier `GET http://localhost:8893/api/payroll/parameter-sets/{idActifTN}/formulas` avec un jeton local → 4 formules par défaut.
- [ ] **Step 2 : front local** — même méthode pour payroll-frontend depuis `C:/Temp/payf-formulas` (tag `:before-formulas`). Shell sur 4200 → Paie › Administration › Paramètres de paie › jeu Tunisie actif › onglet « Formules ».
- [ ] **Step 3 : scénario** —
  1. les 4 formules affichent les défauts, badge « Par défaut » ; clic `IRPP` → définition + « Voir la configuration » ouvre l'onglet IRPP ;
  2. « Lancer l'aperçu » → référence A : Avant = Après, net de la référence actuelle du jeu ; écart 0 partout ;
  3. modifier NET en `… - 10` → « Enregistrer » désactivé jusqu'à un nouvel aperçu ; aperçu → écart NET = −10 sur les 3 cas ;
  4. enregistrer → badge « Personnalisée » ; Simulateur manuel BRUT → NET 462 TN CDI → net diminué de 10 ; NET → BRUT avec le net d'avant → brut plus élevé ;
  5. Historique du jeu → entrée « UPDATE_FORMULAS » avant/après ;
  6. « Revenir au défaut » → aperçu → enregistrer → Simulateur revenu à la valeur initiale ;
  7. formule `BASE_IMPOSABLE - FOO` → erreur locale ; forcer l'appel PUT (curl) → 422 avec « FOO ».
- [ ] **Step 4 : remise en état** — la table locale doit finir vide pour le jeu actif (`SELECT COUNT(*) FROM dbo.payroll_formulas` → 0) ; noter les tags d'images de retour arrière dans le compte rendu.

---

## Auto-revue (faite)

- Couverture spec : §4 variables → Task 2/4 ; §5 formules + ordre → Task 2/4 ; §6 validation → Task 2 (+ erreur explicite en base, Task 4) ; §7 données → Task 3/7 (+ copie Task 10, écart documenté) ; §8 API/droits/historique → Task 5/6 ; §9 écran → Task 9/10 ; §10 tests → Tasks 1, 2, 4, 5, 8, 11 ; §11 livraison → Task 0, règles en tête.
- Noms cohérents : `AssemblyFormulas.CODES / defaultOf / allowedNames / validate / custom / controlValues`, `ParameterSet.customFormulas()`, `PayrollResult.formulaVariables()`, `PayrollFormulaService.get/save/preview`, DTO `PayrollFormulaDtos.*`, front `getFormulas/saveFormulas/previewFormulas`.
- Vérifié dans le code le 28/12 : ordre des arguments de `computeFromGross/computeFromNet` (… contractType, joursTravailes, isMarried, children, TaxOptions), `TrCnssExcess.settledEmployee()`, `UserContextService.currentUserId()` / `getCurrentUserPaysScope()` (paquet `modules.ref.service`), mapping 404 de `NoSuchElementException`. Reste à repérer à l'exécution : la méthode de création d'un jeu côté front (Task 10 Step 2).

# Ticket restaurant (TR) formulas + saved TR settings — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the meal-voucher (TR) computation of the payroll simulator visible and editable as 4 formulas, and save the TR rule settings per parameter set, on the existing « Formules » tab.

**Architecture:** Same pattern as the assembly formulas (spec `2026-12-28-payroll-formulas-design.md`): a catalogue class (`TrFormulas`) with defaults/validation, custom expressions stored in `payroll_formulas` (4 new codes), the engine keeps its legacy value when a formula is not custom. TR settings live in a new table `payroll_tr_settings` (one row per set), loaded EAGER with the parameter set and merged into `TaxOptions` at the simulator entry points (request field > saved setting > engine default), so every caller (individual simulation, employee config, cohorts, formulas preview) sees them.

**Tech Stack:** Spring Boot 4 / Java 21 / JPA (SQL Server), JUnit 5 + AssertJ + Mockito; Angular 21 standalone + signals, ngx-translate, vitest via `@angular/build:unit-test`; T-SQL migration in daf360-sql.

**Spec:** `docs/superpowers/specs/2026-12-28-payroll-tr-formulas-design.md` (commit 0be7539).

## Ground rules (all tasks)

- Worktrees: service `C:/Temp/pay-trf` (branch `feature/payroll-tr-formulas` from `origin/main`), front `C:/Temp/payf-trf` and sql `C:/Temp/sql-trf` (same branch name, from `origin/feature/payroll-formulas`). Never touch the main checkouts (parked work).
- Local only: never push. `git add` explicit paths only. Commit trailer: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Local DB only. Never print secrets (`.env.dev`, DB password, tokens).
- Backend test command: `cd C:/Temp/pay-trf && ./mvnw -q test -Dtest=<Class>` (single) / `./mvnw -q test` (all). Known pre-existing failure: `EngineConfigServiceTest.missingKeys_listsKeysUsedByActiveRubriques` — ignore it, nothing else may fail.
- Payroll results must not change when no TR setting row and no TR custom formula exist.

## File map

daf360-sql
- Create `db-payroll/migration/V50__payroll_tr_settings.sql` — table `payroll_tr_settings`, `payroll_formulas` CHECK extended.

payroll-service (`src/main/java/com/daf360/payroll/...`)
- Create `engine/formula/TrFormulas.java` — TR formula catalogue (codes, variables, defaults by method, allowed names, validation, custom filter).
- Create `modules/parameterset/entity/PayrollTrSettings.java`, `modules/parameterset/repository/PayrollTrSettingsRepository.java`.
- Modify `modules/parameterset/entity/ParameterSet.java` — EAGER `Set<PayrollTrSettings> trSettingsRows`, `trSettings()`, `customTrFormulas()`.
- Modify `engine/PayrollSimulatorService.java` — `TrRule.fullMonthDays`, 22 → setting, `withSavedTr` merge, TR formulas in the net-garanti loop, `NetGarantiLine.variables`.
- Create `modules/parameterset/dto/PayrollTrSettingsDtos.java`, `modules/parameterset/service/PayrollTrSettingsService.java`, `modules/parameterset/controller/PayrollTrSettingsController.java`.
- Modify `modules/parameterset/dto/PayrollFormulaDtos.java`, `modules/parameterset/service/PayrollFormulaService.java` — TR group, TR formulas save/validate, preview with proposed TR settings + TR detail.
- Tests under `src/test/java/com/daf360/payroll/...` (named per task).

payroll-frontend (`src/app/...`)
- Modify `core/payroll-api.service.ts` — types + `getTrSettings`, `saveTrSettings`, `previewFormulas(..., trSettings)`.
- Create `modules/parameter-sets/formulas/tr-settings.ts` + `tr-settings.spec.ts` — pure helpers.
- Create `modules/parameter-sets/formulas/tr-settings-card.component.ts/.html` — settings card.
- Modify `modules/parameter-sets/formulas/payroll-formulas-panel.component.ts/.html/.scss` — TR block, settings draft, TR preview rows, save both.
- Modify `modules/parameter-sets/parameter-sets.component.ts` — copy TR settings on new version.
- Modify `public/i18n/fr.json`, `public/i18n/en.json`.

---

### Task 0: Baseline

- [ ] **Step 1: Confirm worktrees and branches**

```bash
git -C C:/Temp/pay-trf log --oneline -2        # 0be7539 docs(spec)… on top of d39edf6
git -C C:/Temp/payf-trf log --oneline -1       # fc5faba
git -C C:/Temp/sql-trf log --oneline -1        # d860237
```

- [ ] **Step 2: Backend baseline**

Run: `cd C:/Temp/pay-trf && ./mvnw -q test 2>&1 | tail -30`
Expected: only `EngineConfigServiceTest.missingKeys_listsKeysUsedByActiveRubriques` fails (516 tests). Write the number down for Task 9.

---

### Task 1: SQL migration V50

**Files:** Create `C:/Temp/sql-trf/db-payroll/migration/V50__payroll_tr_settings.sql`

- [ ] **Step 1: Write the migration**

```sql
-- V50 -- Ticket restaurant : réglages par jeu de paramètres (ligne absente = défauts du moteur) et
-- 4 codes de formules TR dans payroll_formulas. Idempotent. Nécessite V49.
IF OBJECT_ID(N'dbo.payroll_tr_settings', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.payroll_tr_settings (
        id                      BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payroll_tr_settings PRIMARY KEY,
        parameter_set_id        BIGINT        NOT NULL CONSTRAINT FK_payroll_tr_settings_set REFERENCES dbo.parameter_sets(id),
        gross_up_method         VARCHAR(20)   NULL CONSTRAINT CK_payroll_tr_settings_method
                                    CHECK (gross_up_method IN ('NET_CONTRACTUEL','EXACT','ONE_PASS')),
        full_month_days         INT           NULL CONSTRAINT CK_payroll_tr_settings_days CHECK (full_month_days BETWEEN 1 AND 31),
        face_value_per_day      DECIMAL(18,4) NULL CONSTRAINT CK_payroll_tr_settings_face CHECK (face_value_per_day >= 0),
        cnss_exempt_per_day     DECIMAL(18,4) NULL CONSTRAINT CK_payroll_tr_settings_exempt CHECK (cnss_exempt_per_day >= 0),
        cnss_excess_mode        VARCHAR(20)   NULL CONSTRAINT CK_payroll_tr_settings_mode
                                    CHECK (cnss_excess_mode IN ('NONE','MONTHLY','ACCRUED_YEAR_END')),
        settle_cnss_in_december BIT           NULL,
        updated_by              BIGINT        NULL,
        updated_at              DATETIMEOFFSET NOT NULL CONSTRAINT DF_payroll_tr_settings_updated_at DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT UX_payroll_tr_settings_set UNIQUE (parameter_set_id)
    );
END
GO

IF OBJECT_ID(N'dbo.CK_payroll_formulas_code', N'C') IS NOT NULL
    ALTER TABLE dbo.payroll_formulas DROP CONSTRAINT CK_payroll_formulas_code;
GO
ALTER TABLE dbo.payroll_formulas ADD CONSTRAINT CK_payroll_formulas_code
    CHECK (code IN ('BRUT_MENSUEL','BASE_IMPOSABLE','NET','COUT_CHARGE',
                    'TR_NET','TR_RETENUE','TR_BASE_EXCEDENT','TR_BRUT_LIGNE'));
GO
```

(`updated_by` is BIGINT like V49's, because `PayrollFormulaService` stores the user id. All settings columns are nullable: null = engine default.)

- [ ] **Step 2: Apply on LOCAL only, twice (idempotence)**

```powershell
cd C:\Temp\sql-trf
.\apply.ps1 -Apply -Yes -Db payroll -Target local -EnvFile C:\Users\ITEC2\OneDrive\Documents\projects\.env.dev -Only V50__payroll_tr_settings.sql
.\apply.ps1 -Apply -Yes -Db payroll -Target local -EnvFile C:\Users\ITEC2\OneDrive\Documents\projects\.env.dev -Only V50__payroll_tr_settings.sql
```
Expected: first run applies, second run reports already applied (or re-runs without error). Then check with a query file (`USE DAF360_PAYROLL; SELECT COUNT(*) FROM dbo.payroll_tr_settings; SELECT definition FROM sys.check_constraints WHERE name='CK_payroll_formulas_code';`) via the scratchpad `q.sh <file>` helper: 0 rows, constraint lists 8 codes.

- [ ] **Step 3: Commit**

```bash
cd C:/Temp/sql-trf && git add db-payroll/migration/V50__payroll_tr_settings.sql
git commit -m "feat(payroll): V50 payroll_tr_settings + TR formula codes

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2: `TrFormulas` catalogue

**Files:**
- Create `src/main/java/com/daf360/payroll/engine/formula/TrFormulas.java`
- Test `src/test/java/com/daf360/payroll/engine/formula/TrFormulasTest.java`

- [ ] **Step 1: Write the failing test**

```java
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
}
```

- [ ] **Step 2: Run — expect compilation failure**

Run: `./mvnw -q test -Dtest=TrFormulasTest` → FAIL (`TrFormulas` does not exist).

- [ ] **Step 3: Implement**

```java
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
            if (CODES.contains(name)) errors.add(name + " est calculée après " + code + " : elle ne peut pas être utilisée ici");
            else if (ENGINE.contains(name)) errors.add(name + " est calculée par le moteur à partir de cette formule : interdite dans " + code);
            else if (!KNOWN.contains(name)) errors.add("Variable inconnue : " + name);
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
```

Note: `AssemblyExpression.evaluate` already enforces strict names and bounded `round()` digits (first feature); this class adds the TR name rules only.

- [ ] **Step 4: Run** `./mvnw -q test -Dtest=TrFormulasTest` → PASS.
- [ ] **Step 5: Commit** `git add src/main/java/com/daf360/payroll/engine/formula/TrFormulas.java src/test/java/com/daf360/payroll/engine/formula/TrFormulasTest.java` — message `feat(tr-formulas): meal voucher formula catalogue, defaults by method and validation` + trailer.

---

### Task 3: `PayrollTrSettings` entity, repository, parameter-set association

**Files:**
- Create `src/main/java/com/daf360/payroll/modules/parameterset/entity/PayrollTrSettings.java`
- Create `src/main/java/com/daf360/payroll/modules/parameterset/repository/PayrollTrSettingsRepository.java`
- Modify `src/main/java/com/daf360/payroll/modules/parameterset/entity/ParameterSet.java` (after `customFormulas()`, line ~114)
- Test `src/test/java/com/daf360/payroll/modules/parameterset/entity/ParameterSetTrTest.java`

- [ ] **Step 1: Failing test**

```java
package com.daf360.payroll.modules.parameterset.entity;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;

class ParameterSetTrTest {
    @Test void trSettingsAndCustomTrFormulas() {
        ParameterSet ps = new ParameterSet();
        assertThat(ps.trSettings()).isNull();
        PayrollTrSettings s = new PayrollTrSettings();
        s.setGrossUpMethod("EXACT");
        ps.setTrSettingsRows(Set.of(s));
        assertThat(ps.trSettings().getGrossUpMethod()).isEqualTo("EXACT");

        PayrollFormula net = new PayrollFormula(); net.setCode("NET"); net.setExpression("1");
        PayrollFormula tr = new PayrollFormula(); tr.setCode("TR_NET"); tr.setExpression("TR_JOURS * 10");
        ps.setFormulas(List.of(net, tr));
        assertThat(ps.customFormulas()).containsOnlyKeys("NET");
        assertThat(ps.customTrFormulas()).containsOnlyKeys("TR_NET");
    }
}
```

- [ ] **Step 2: Run** `./mvnw -q test -Dtest=ParameterSetTrTest` → compilation FAIL.

- [ ] **Step 3: Implement**

`PayrollTrSettings.java`:
```java
package com.daf360.payroll.modules.parameterset.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Réglages du ticket restaurant d'un jeu de paramètres (absence ou champ null = défaut du moteur). */
@Entity
@Table(name = "payroll_tr_settings")
@Getter @Setter
public class PayrollTrSettings {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "parameter_set_id", nullable = false)
    private Long parameterSetId;
    @Column(name = "gross_up_method", length = 20)
    private String grossUpMethod;
    @Column(name = "full_month_days")
    private Integer fullMonthDays;
    @Column(name = "face_value_per_day", precision = 18, scale = 4)
    private BigDecimal faceValuePerDay;
    @Column(name = "cnss_exempt_per_day", precision = 18, scale = 4)
    private BigDecimal cnssExemptPerDay;
    @Column(name = "cnss_excess_mode", length = 20)
    private String cnssExcessMode;
    @Column(name = "settle_cnss_in_december")
    private Boolean settleCnssInDecember;
    @Column(name = "updated_by")
    private Long updatedBy;
    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();
}
```

`PayrollTrSettingsRepository.java`:
```java
package com.daf360.payroll.modules.parameterset.repository;

import com.daf360.payroll.modules.parameterset.entity.PayrollTrSettings;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface PayrollTrSettingsRepository extends JpaRepository<PayrollTrSettings, Long> {
    Optional<PayrollTrSettings> findByParameterSetId(Long parameterSetId);
}
```

`ParameterSet.java` — add next to `formulas` (a `Set`, not a `List`: two EAGER bags on one entity throw `MultipleBagFetchException`):
```java
    /**
     * Réglages du ticket restaurant (table payroll_tr_settings, 0 ou 1 ligne), chargés avec le jeu pour que le
     * simulateur les voie quel que soit l'appelant. Écriture : PayrollTrSettingsService.
     */
    @OneToMany(fetch = FetchType.EAGER)
    @JoinColumn(name = "parameter_set_id", referencedColumnName = "id", insertable = false, updatable = false)
    private java.util.Set<PayrollTrSettings> trSettingsRows = new java.util.HashSet<>();

    /** Réglages TR enregistrés, ou null (= défauts du moteur). */
    public PayrollTrSettings trSettings() {
        return trSettingsRows == null || trSettingsRows.isEmpty() ? null : trSettingsRows.iterator().next();
    }

    /** code → expression des formules TR personnalisées. */
    public java.util.Map<String, String> customTrFormulas() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        if (formulas != null) for (PayrollFormula f : formulas) m.put(f.getCode(), f.getExpression());
        return com.daf360.payroll.engine.formula.TrFormulas.custom(m);
    }
```

- [ ] **Step 4: Run** `./mvnw -q test -Dtest=ParameterSetTrTest` → PASS. Also run `./mvnw -q test -Dtest='*ParameterSet*'` → no new failure (EAGER mapping compiles; Spring context tests, if any match, still start).
- [ ] **Step 5: Commit** the 3 main files + test — `feat(tr-settings): payroll_tr_settings entity, repository, parameter-set association` + trailer.

---

### Task 4: Engine — saved settings merge and configurable full-month days

**Files:**
- Modify `src/main/java/com/daf360/payroll/engine/PayrollSimulatorService.java`: `TrRule` (~line 157), `TaxOptions.days/faceValue/voucherNet/fullVoucher` (~lines 234–265), the two full `computeFromGross(..., TaxOptions)` / `computeFromNet(..., TaxOptions)` entry points (~lines 377 and 443).
- Test `src/test/java/com/daf360/payroll/engine/PayrollSimulatorServiceTrSettingsTest.java`

- [ ] **Step 1: Failing test** (reuse the Tunisia fixture style of `PayrollSimulatorServiceTrRuleTest`: copy its `tunisia()`, `rates()`, `rate()` helpers and its TR rubrique builder into this class)

```java
package com.daf360.payroll.engine;

import com.daf360.payroll.engine.PayrollSimulatorService.*;
import com.daf360.payroll.modules.parameterset.entity.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;

class PayrollSimulatorServiceTrSettingsTest {

    private final PayrollSimulatorService simulator = new PayrollSimulatorService(
            new IrppCalculatorService(new ObjectMapper()), new ConvergenceEngine(),
            new TopologicalEvaluator(new FormulaEvaluatorService()));

    // tunisia(), rates(), rate(...) : copied from PayrollSimulatorServiceTrRuleTest
    private static PayrollRubrique tr198() {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("TICKETS_RESTO"); r.setLabelFr("Tickets restaurant"); r.setNature("AVANTAGE");
        r.setCalcMode("NET_GARANTI"); r.setAmount(new BigDecimal("198")); r.setDirection("CREDIT");
        r.setIsSubjectToIrpp(true); r.setIsSubjectToSocialCharges(false); r.setIsActive(true);
        return r;
    }

    private PayrollResult gross(ParameterSet ps, TaxOptions o) {
        return simulator.computeFromGross(new BigDecimal("1768.173"), ps, rates(), List.of(), List.of(tr198()),
                "CDI", 22, false, 0, o);
    }

    private static PayrollTrSettings settings(String method, Integer days, String face, String mode) {
        PayrollTrSettings s = new PayrollTrSettings();
        s.setGrossUpMethod(method); s.setFullMonthDays(days);
        s.setFaceValuePerDay(face == null ? null : new BigDecimal(face)); s.setCnssExcessMode(mode);
        return s;
    }

    @Test void noRowMeansTodaysResult() {
        ParameterSet withEmpty = tunisia(); withEmpty.setTrSettingsRows(Set.of());
        assertThat(gross(withEmpty, TaxOptions.DEFAULT)).isEqualTo(gross(tunisia(), TaxOptions.DEFAULT));
    }

    @Test void savedMethodIsUsedWhenRequestHasNone() {
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", null, null, null)));
        PayrollResult saved = gross(ps, TaxOptions.DEFAULT);
        PayrollResult explicit = gross(tunisia(), new TaxOptions(null, null, null, GrossUpMethod.EXACT));
        assertThat(saved.netGarantiLines().get(0).gross()).isEqualByComparingTo(explicit.netGarantiLines().get(0).gross());
    }

    @Test void requestFieldWinsOverSavedSetting() {
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", null, null, null)));
        PayrollResult r = gross(ps, new TaxOptions(null, null, null, GrossUpMethod.ONE_PASS));
        PayrollResult onePass = gross(tunisia(), new TaxOptions(null, null, null, GrossUpMethod.ONE_PASS));
        assertThat(r.netGarantiLines().get(0).gross()).isEqualByComparingTo(onePass.netGarantiLines().get(0).gross());
    }

    @Test void fullMonthDaysDrivesDefaultFaceValue() {
        // 198 over 18 days a month = 11 / day; 22 voucher days → net 242 (EXACT: net = days × face value, withheld = 198)
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", 18, null, null)));
        PayrollResult r = gross(ps, new TaxOptions(null, null, null, null, 22));
        assertThat(r.netGarantiLines().get(0).net()).isEqualByComparingTo("242");
        // full month of 18 days: net = configured amount
        PayrollResult full = gross(ps, TaxOptions.DEFAULT);
        assertThat(full.netGarantiLines().get(0).net()).isEqualByComparingTo("198");
    }

    @Test void savedCnssModeMonthlyAddsTheExcessCnssToTheGross() {
        ParameterSet ps = tunisia(); ps.setTrSettingsRows(Set.of(settings("EXACT", null, null, "MONTHLY")));
        NetGarantiLine l = gross(ps, TaxOptions.DEFAULT).netGarantiLines().get(0);
        assertThat(l.cnssApplied()).isTrue();
        assertThat(l.cnssExcessBase()).isEqualByComparingTo("22");
    }
}
```

- [ ] **Step 2: Run** `./mvnw -q test -Dtest=PayrollSimulatorServiceTrSettingsTest` → compilation FAIL (`setTrSettingsRows` exists from Task 3, but settings are not applied → assertions FAIL once compiled).

- [ ] **Step 3: Implement**

`TrRule` — add a 7th component and keep the 6-arg constructor:
```java
    public record TrRule(BigDecimal faceValuePerDay, BigDecimal cnssExemptPerDay,
                         TrCnssExcessMode cnssOnTrExcessMode, Boolean settleTrCnssInDecember,
                         BigDecimal priorAccruedEmployee, BigDecimal priorAccruedEmployer,
                         Integer fullMonthDays) {
        public static final TrRule DEFAULT = new TrRule(null, null, null, null, null, null, null);

        public TrRule(BigDecimal faceValuePerDay, BigDecimal cnssExemptPerDay, TrCnssExcessMode cnssOnTrExcessMode,
                      Boolean settleTrCnssInDecember, BigDecimal priorAccruedEmployee, BigDecimal priorAccruedEmployer) {
            this(faceValuePerDay, cnssExemptPerDay, cnssOnTrExcessMode, settleTrCnssInDecember,
                    priorAccruedEmployee, priorAccruedEmployer, null);
        }

        public static TrRule ofMode(TrCnssExcessMode mode) {
            return new TrRule(null, null, mode, null, null, null, null);
        }

        /** Days of a full voucher month: setting (1–31), else {@value #FULL_VOUCHER_DAYS}. */
        int fullDays() {
            return fullMonthDays != null && fullMonthDays >= 1 && fullMonthDays <= 31 ? fullMonthDays : FULL_VOUCHER_DAYS;
        }
        // mode(), exemptPerDay(), settleInDecember(), priorEmployee(), priorEmployer(): unchanged
    }
```
Document the new `@param fullMonthDays` in the record Javadoc ("days of a full voucher month; null = 22").

`TaxOptions` — replace `FULL_VOUCHER_DAYS` by `trRule().fullDays()` in these 4 methods:
```java
        int days() {
            return voucherDays == null || voucherDays < 0 ? trRule().fullDays() : voucherDays;
        }

        BigDecimal faceValue(BigDecimal amount) {
            BigDecimal fv = trRule().faceValuePerDay();
            return fv != null ? fv : amount.divide(BigDecimal.valueOf(trRule().fullDays()), SCALE, RoundingMode.HALF_UP);
        }

        BigDecimal voucherNet(BigDecimal amount) {
            BigDecimal fv = trRule().faceValuePerDay();
            if (fv != null) return fv.multiply(BigDecimal.valueOf(days())).setScale(SCALE, RoundingMode.HALF_UP);
            if (voucherDays == null || voucherDays < 0) return amount;
            return amount.multiply(BigDecimal.valueOf(voucherDays))
                    .divide(BigDecimal.valueOf(trRule().fullDays()), SCALE, RoundingMode.HALF_UP);
        }

        boolean fullVoucher() {
            return (voucherDays == null || voucherDays == trRule().fullDays()) && trRule().faceValuePerDay() == null;
        }
```
Then `grep -n FULL_VOUCHER_DAYS` in the file: the only remaining uses must be the constant, `TrRule.fullDays()` and Javadoc.

Merge helper (new static method, near `TaxOptions`):
```java
    /**
     * Fills what the request left empty with the parameter set's saved TR settings
     * (request field > saved setting > engine default). {@code s == null}: options unchanged.
     */
    static TaxOptions withSavedTr(TaxOptions o, com.daf360.payroll.modules.parameterset.entity.PayrollTrSettings s) {
        if (s == null) return o;
        TrRule r = o.trRule();
        GrossUpMethod g = o.grossUp() != null ? o.grossUp() : GrossUpMethod.parse(s.getGrossUpMethod());
        TrRule merged = new TrRule(
                r.faceValuePerDay() != null ? r.faceValuePerDay() : s.getFaceValuePerDay(),
                r.cnssExemptPerDay() != null ? r.cnssExemptPerDay() : s.getCnssExemptPerDay(),
                r.cnssOnTrExcessMode() != null ? r.cnssOnTrExcessMode() : TrCnssExcessMode.parse(s.getCnssExcessMode()),
                r.settleTrCnssInDecember() != null ? r.settleTrCnssInDecember() : s.getSettleCnssInDecember(),
                r.priorAccruedEmployee(), r.priorAccruedEmployer(),
                r.fullMonthDays() != null ? r.fullMonthDays() : s.getFullMonthDays());
        return new TaxOptions(o.taxMonths(), o.payMonth(), o.priorTaxableYtd(), g, o.voucherDays(), merged,
                o.priorIrppYtd(), o.priorCssYtd());
    }
```
In both full entry points replace the first line:
```java
        TaxOptions o = withSavedTr(options != null ? options : TaxOptions.DEFAULT, ps.trSettings());
```
(all other overloads delegate to these two; `topDown` is private.)

- [ ] **Step 4: Run** `./mvnw -q test -Dtest='PayrollSimulatorService*Test,SimulationTrRuleWiringTest'` → all PASS (new test + every existing simulator test unchanged).
- [ ] **Step 5: Commit** — `feat(tr-settings): engine applies saved TR settings (request > saved > default), configurable full-month days` + trailer.

---

### Task 5: Engine — TR formulas in the net-garanti loop

**Files:**
- Modify `src/main/java/com/daf360/payroll/engine/PayrollSimulatorService.java`: the `for (PayrollRubrique r : netGaranti)` loop in `topDown` (~lines 755–810) and `NetGarantiLine` (~line 1249)
- Test `src/test/java/com/daf360/payroll/engine/PayrollSimulatorServiceTrFormulasTest.java`

- [ ] **Step 1: Failing test** (same fixtures as Task 4)

```java
class PayrollSimulatorServiceTrFormulasTest {
    // simulator, tunisia(), rates(), rate(), tr198(), gross(ps, o) : as in PayrollSimulatorServiceTrSettingsTest

    private static ParameterSet withFormula(String code, String expr) {
        ParameterSet ps = tunisia();
        PayrollFormula f = new PayrollFormula(); f.setCode(code); f.setExpression(expr);
        ps.setFormulas(new java.util.ArrayList<>(List.of(f)));
        return ps;
    }

    private static final TaxOptions EXACT = new TaxOptions(null, null, null, GrossUpMethod.EXACT);

    @Test void lineCarriesTheFormulaVariables() {
        NetGarantiLine l = gross(tunisia(), EXACT).netGarantiLines().get(0);
        assertThat(l.variables()).containsKeys("TR_MONTANT", "TR_JOURS", "TR_JOURS_MOIS", "TR_VALEUR_FACIALE",
                "TR_EXONERE_JOUR", "TR_NET", "TR_RETENUE", "TR_BASE_EXCEDENT", "TR_PART_IMPOSABLE",
                "TR_CNSS_EXC_SAL", "TR_CNSS_EXC_PAT", "TR_BRUT_LIGNE");
        assertThat(l.variables().get("TR_NET")).isEqualByComparingTo("198");
        assertThat(l.variables().get("TR_RETENUE")).isEqualByComparingTo("198");
        assertThat(l.variables().get("TR_BRUT_LIGNE")).isEqualByComparingTo(l.gross());
    }

    @Test void defaultFormulaTextGivesTheSameResultAsNoFormula() {
        PayrollResult none = gross(tunisia(), EXACT);
        for (String code : TrFormulas.CODES) {
            PayrollResult same = gross(withFormula(code, TrFormulas.defaultOf(code, "EXACT")), EXACT);
            assertThat(same.netInHand()).as(code).isEqualByComparingTo(none.netInHand());
            assertThat(same.gross()).as(code).isEqualByComparingTo(none.gross());
        }
    }

    @Test void customNetChangesTheGuaranteedNet() {
        NetGarantiLine l = gross(withFormula("TR_NET", "TR_JOURS * 10"), EXACT).netGarantiLines().get(0);
        assertThat(l.net()).isEqualByComparingTo("220");
        assertThat(l.gross()).isGreaterThan(gross(tunisia(), EXACT).netGarantiLines().get(0).gross());
    }

    @Test void customRetenueChangesTheCashNet() {
        PayrollResult base = gross(tunisia(), EXACT);
        PayrollResult r = gross(withFormula("TR_RETENUE", "TR_MONTANT - 10"), EXACT);
        assertThat(r.netInHand().subtract(base.netInHand())).isEqualByComparingTo("10");
    }

    @Test void customBrutLigneAddsUntaxedGross() {
        PayrollResult base = gross(tunisia(), EXACT);
        PayrollResult r = gross(withFormula("TR_BRUT_LIGNE", "TR_PART_IMPOSABLE + 5"), EXACT);
        assertThat(r.gross().subtract(base.gross())).isEqualByComparingTo("5");
        assertThat(r.irppAmount()).isEqualByComparingTo(base.irppAmount());   // taxable base grows by H only
        assertThat(r.netInHand().subtract(base.netInHand())).isEqualByComparingTo("5");
    }

    @Test void customExcessBaseUsedWhenModeIsNotNone() {
        ParameterSet ps = withFormula("TR_BASE_EXCEDENT", "TR_JOURS * 2");
        NetGarantiLine l = gross(ps, EXACT).netGarantiLines().get(0);   // default mode ACCRUED_YEAR_END
        assertThat(l.cnssExcessBase()).isEqualByComparingTo("44");
    }
}
```

- [ ] **Step 2: Run** `./mvnw -q test -Dtest=PayrollSimulatorServiceTrFormulasTest` → compilation FAIL (`variables()` missing).

- [ ] **Step 3: Implement**

`NetGarantiLine` — 10th component + keep both existing constructors:
```java
    public record NetGarantiLine(PayrollRubrique rubrique, BigDecimal net,
                                 BigDecimal irppPart, BigDecimal cssPart, BigDecimal gross,
                                 BigDecimal cnssExcessBase, BigDecimal cnssExcessEmployee,
                                 BigDecimal cnssExcessEmployer, boolean cnssApplied,
                                 /** Variables and results of the TR formulas for this line (empty when built by hand). */
                                 Map<String, BigDecimal> variables) {
        public NetGarantiLine {
            variables = variables == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(variables));
        }
        public NetGarantiLine(PayrollRubrique rubrique, BigDecimal net, BigDecimal irppPart, BigDecimal cssPart,
                              BigDecimal gross, BigDecimal cnssExcessBase, BigDecimal cnssExcessEmployee,
                              BigDecimal cnssExcessEmployer, boolean cnssApplied) {
            this(rubrique, net, irppPart, cssPart, gross, cnssExcessBase, cnssExcessEmployee, cnssExcessEmployer,
                    cnssApplied, Map.of());
        }
        public NetGarantiLine(PayrollRubrique rubrique, BigDecimal net,
                              BigDecimal irppPart, BigDecimal cssPart, BigDecimal gross) {
            this(rubrique, net, irppPart, cssPart, gross, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, Map.of());
        }
    }
```

In `topDown`, before the loop add `final Map<String, String> customTr = ps.customTrFormulas();` and change the loop body as follows (lines marked `// TR formula` are new or changed; everything else stays):
```java
            for (PayrollRubrique r : netGaranti) {
                BigDecimal amount = r.getAmount() != null ? r.getAmount() : BigDecimal.ZERO;
                if (amount.signum() <= 0) continue;
                Map<String, BigDecimal> tv = new LinkedHashMap<>();                                  // TR formula
                tv.put("TR_MONTANT", amount);
                tv.put("TR_JOURS", BigDecimal.valueOf(options.days()));
                tv.put("TR_JOURS_MOIS", BigDecimal.valueOf(options.trRule().fullDays()));
                tv.put("TR_VALEUR_FACIALE", options.faceValue(amount));
                tv.put("TR_EXONERE_JOUR", options.trRule().exemptPerDay());
                BigDecimal net = formula(customTr, TrFormulas.TR_NET, tv, options.voucherNet(amount));   // TR formula
                tv.put(TrFormulas.TR_NET, net);
                if (balance && net.signum() <= 0) continue;
                BigDecimal withheld = formula(customTr, TrFormulas.TR_RETENUE, tv, balance ? net : amount); // TR formula
                tv.put(TrFormulas.TR_RETENUE, withheld);
                totalWithheld = totalWithheld.add(withheld);

                BigDecimal excessBase = BigDecimal.ZERO, excessEe = BigDecimal.ZERO, excessEr = BigDecimal.ZERO;
                if (cnssMode != TrCnssExcessMode.NONE) {
                    excessBase = formula(customTr, TrFormulas.TR_BASE_EXCEDENT, tv,                   // TR formula
                            options.cnssExcessBase(withheld)).max(BigDecimal.ZERO);
                    if (excessBase.signum() > 0) { /* before / after chargesOn: unchanged */ }
                }
                tv.put(TrFormulas.TR_BASE_EXCEDENT, excessBase);                                     // TR formula
                boolean monthly = cnssMode == TrCnssExcessMode.MONTHLY;

                BigDecimal taxablePart = /* unchanged: balanceToNet / grossUp / grossUpOnePass */;
                tv.put("TR_PART_IMPOSABLE", taxablePart);                                             // TR formula
                tv.put("TR_CNSS_EXC_SAL", monthly ? excessEe : BigDecimal.ZERO);
                tv.put("TR_CNSS_EXC_PAT", excessEr);
                BigDecimal lineGross = formula(customTr, TrFormulas.TR_BRUT_LIGNE, tv,                // TR formula
                        monthly ? taxablePart.add(excessEe) : taxablePart);
                tv.put(TrFormulas.TR_BRUT_LIGNE, lineGross);
                // nextTaxable, nextIrpp, nextBase2, irppPart, cssPart: unchanged
                netGarantiLines.add(new NetGarantiLine(r, net, irppPart, cssPart, lineGross,
                        excessBase, excessEe, excessEr, monthly, tv));                                // TR formula
                // running totals: unchanged
            }
```
Add `import com.daf360.payroll.engine.formula.TrFormulas;`. Keep the existing comments of the loop. The private helper `formula(custom, code, vars, engineValue)` already returns `engineValue` when the code is not custom, so default results stay bit-identical.

Note for the reviewer: the legacy excess base uses `faceValue(withheld)` (with NET_CONTRACTUEL and fewer than a full month of days, that face value is net/22, not amount/22). It is kept as is when the formula is not custom (no behaviour change without approval); report it to the user.

- [ ] **Step 4: Run** `./mvnw -q test -Dtest='PayrollSimulatorService*Test,SimulationTrRuleWiringTest,SimulationRubriqueLines*'` → PASS.
- [ ] **Step 5: Commit** — `feat(tr-formulas): simulator applies custom meal voucher formulas and exposes their variables per line` + trailer.

---

### Task 6: TR settings service + REST endpoint

**Files:**
- Create `src/main/java/com/daf360/payroll/modules/parameterset/dto/PayrollTrSettingsDtos.java`
- Create `src/main/java/com/daf360/payroll/modules/parameterset/service/PayrollTrSettingsService.java`
- Create `src/main/java/com/daf360/payroll/modules/parameterset/controller/PayrollTrSettingsController.java`
- Test `src/test/java/com/daf360/payroll/modules/parameterset/service/PayrollTrSettingsServiceTest.java`

- [ ] **Step 1: DTOs**

```java
package com.daf360.payroll.modules.parameterset.dto;

import java.math.BigDecimal;
import java.util.List;

public final class PayrollTrSettingsDtos {
    private PayrollTrSettingsDtos() {}

    /** Champ null = défaut du moteur (pour faceValuePerDay : montant ÷ jours d'un mois complet). */
    public record TrSettingsValues(String grossUpMethod, Integer fullMonthDays, BigDecimal faceValuePerDay,
                                   BigDecimal cnssExemptPerDay, String cnssExcessMode, Boolean settleCnssInDecember) {
        public boolean allNull() {
            return grossUpMethod == null && fullMonthDays == null && faceValuePerDay == null
                    && cnssExemptPerDay == null && cnssExcessMode == null && settleCnssInDecember == null;
        }
    }

    public record TrSettingsResponse(Long parameterSetId, TrSettingsValues saved, TrSettingsValues effective,
                                     TrSettingsValues defaults, List<String> methods, List<String> cnssModes,
                                     boolean hasVoucherRubrique) {}
}
```

- [ ] **Step 2: Failing test** (Mockito, same style as `PayrollFormulaServiceTest`)

```java
package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.*;
import com.daf360.payroll.modules.parameterset.entity.*;
import com.daf360.payroll.modules.parameterset.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PayrollTrSettingsServiceTest {
    ParameterSetRepository sets = mock(ParameterSetRepository.class);
    PayrollTrSettingsRepository repo = mock(PayrollTrSettingsRepository.class);
    ConfigHistoryRecorder history = mock(ConfigHistoryRecorder.class);
    ParameterSetService parameterSetService = mock(ParameterSetService.class);
    PayrollTrSettingsService service;
    ParameterSet ps;

    @BeforeEach void setUp() {
        service = new PayrollTrSettingsService(sets, repo, history, parameterSetService);
        ps = new ParameterSet(); ps.setId(7L); ps.setPaysId(1L); ps.setVersion(5); ps.setFiscalYear(2026);
        when(sets.findById(7L)).thenReturn(Optional.of(ps));
        when(repo.findByParameterSetId(7L)).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        PayrollRubrique tr = new PayrollRubrique(); tr.setCalcMode("NET_GARANTI"); tr.setIsActive(true);
        when(parameterSetService.loadRubriques(7L)).thenReturn(List.of(tr));
    }

    @Test void getWithoutRowReturnsDefaults() {
        TrSettingsResponse r = service.get(7L);
        assertThat(r.saved().allNull()).isTrue();
        assertThat(r.effective()).isEqualTo(PayrollTrSettingsService.DEFAULTS);
        assertThat(r.effective().grossUpMethod()).isEqualTo("NET_CONTRACTUEL");
        assertThat(r.effective().fullMonthDays()).isEqualTo(22);
        assertThat(r.hasVoucherRubrique()).isTrue();
    }

    @Test void saveCreatesRowRecordsHistoryAndSyncsTheLoadedSet() {
        service.save(7L, 3L, new TrSettingsValues("EXACT", null, null, new BigDecimal("8"), null, null));
        verify(repo).save(argThat(s -> "EXACT".equals(s.getGrossUpMethod()) && s.getParameterSetId() == 7L));
        verify(history).record(eq(ConfigHistoryRecorder.PARAMETER_SET), eq(7L), eq(1L), anyString(),
                eq("UPDATE_TR_SETTINGS"), anyList(), isNull(), eq(false));
        assertThat(ps.trSettings().getGrossUpMethod()).isEqualTo("EXACT");
    }

    @Test void allNullDeletesTheRow() {
        PayrollTrSettings row = new PayrollTrSettings(); row.setParameterSetId(7L); row.setGrossUpMethod("EXACT");
        ps.setTrSettingsRows(new HashSet<>(Set.of(row)));
        when(repo.findByParameterSetId(7L)).thenReturn(Optional.of(row));
        service.save(7L, 3L, new TrSettingsValues(null, null, null, null, null, null));
        verify(repo).delete(row);
        assertThat(ps.trSettings()).isNull();
    }

    @Test void invalidValuesAre422() {
        assertThatThrownBy(() -> service.save(7L, 3L, new TrSettingsValues("FOO", 40, new BigDecimal("-1"), null, "BAR", null)))
                .isInstanceOf(AssemblyFormulaException.class)
                .hasMessageContaining("méthode").hasMessageContaining("jours").hasMessageContaining("valeur faciale")
                .hasMessageContaining("mode");
        verify(repo, never()).save(any());
    }
}
```

- [ ] **Step 3: Run** `./mvnw -q test -Dtest=PayrollTrSettingsServiceTest` → compilation FAIL.

- [ ] **Step 4: Service**

```java
package com.daf360.payroll.modules.parameterset.service;

import com.daf360.payroll.engine.PayrollSimulatorService;
import com.daf360.payroll.engine.formula.AssemblyFormulaException;
import com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder;
import com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.*;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollTrSettings;
import com.daf360.payroll.modules.parameterset.repository.ParameterSetRepository;
import com.daf360.payroll.modules.parameterset.repository.PayrollTrSettingsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/** Réglages du ticket restaurant d'un jeu de paramètres : lecture, enregistrement (tout statut, historisé). */
@Service
public class PayrollTrSettingsService {

    public static final List<String> METHODS = List.of("NET_CONTRACTUEL", "EXACT", "ONE_PASS");
    public static final List<String> CNSS_MODES = List.of("NONE", "MONTHLY", "ACCRUED_YEAR_END");
    /** Défauts du moteur (PayrollSimulatorService) ; faceValuePerDay null = montant ÷ jours d'un mois complet. */
    public static final TrSettingsValues DEFAULTS = new TrSettingsValues("NET_CONTRACTUEL",
            PayrollSimulatorService.FULL_VOUCHER_DAYS, null, PayrollSimulatorService.DEFAULT_CNSS_EXEMPT_PER_DAY,
            "ACCRUED_YEAR_END", false);

    private final ParameterSetRepository sets;
    private final PayrollTrSettingsRepository repo;
    private final ConfigHistoryRecorder history;
    private final ParameterSetService parameterSetService;

    public PayrollTrSettingsService(ParameterSetRepository sets, PayrollTrSettingsRepository repo,
                                    ConfigHistoryRecorder history, ParameterSetService parameterSetService) {
        this.sets = sets; this.repo = repo; this.history = history; this.parameterSetService = parameterSetService;
    }

    @Transactional(readOnly = true)
    public TrSettingsResponse get(Long parameterSetId) {
        find(parameterSetId);
        TrSettingsValues saved = repo.findByParameterSetId(parameterSetId).map(PayrollTrSettingsService::values)
                .orElse(new TrSettingsValues(null, null, null, null, null, null));
        boolean hasVoucher = parameterSetService.loadRubriques(parameterSetId).stream()
                .anyMatch(r -> "NET_GARANTI".equals(r.getCalcMode()) && !Boolean.FALSE.equals(r.getIsActive()));
        return new TrSettingsResponse(parameterSetId, saved, effective(saved), DEFAULTS, METHODS, CNSS_MODES, hasVoucher);
    }

    @Transactional
    public TrSettingsResponse save(Long parameterSetId, Long userId, TrSettingsValues in) {
        ParameterSet ps = find(parameterSetId);
        TrSettingsValues v = in == null ? new TrSettingsValues(null, null, null, null, null, null) : in;
        List<String> errors = validate(v);
        if (!errors.isEmpty()) throw new AssemblyFormulaException(String.join(" ; ", errors));

        Optional<PayrollTrSettings> current = repo.findByParameterSetId(parameterSetId);
        Map<String, String> before = asMap(effective(current.map(PayrollTrSettingsService::values)
                .orElse(new TrSettingsValues(null, null, null, null, null, null))));
        if (v.allNull()) {
            current.ifPresent(row -> {
                if (ps.getTrSettingsRows() != null) ps.getTrSettingsRows().clear();   // keep the EAGER collection in sync
                repo.delete(row);
            });
        } else {
            PayrollTrSettings row = current.orElseGet(() -> { PayrollTrSettings n = new PayrollTrSettings(); n.setParameterSetId(parameterSetId); return n; });
            row.setGrossUpMethod(v.grossUpMethod()); row.setFullMonthDays(v.fullMonthDays());
            row.setFaceValuePerDay(v.faceValuePerDay()); row.setCnssExemptPerDay(v.cnssExemptPerDay());
            row.setCnssExcessMode(v.cnssExcessMode()); row.setSettleCnssInDecember(v.settleCnssInDecember());
            row.setUpdatedBy(userId); row.setUpdatedAt(OffsetDateTime.now());
            PayrollTrSettings saved = repo.save(row);
            if (ps.getTrSettingsRows() == null) ps.setTrSettingsRows(new HashSet<>());
            ps.getTrSettingsRows().clear();
            ps.getTrSettingsRows().add(saved);
        }
        history.record(ConfigHistoryRecorder.PARAMETER_SET, ps.getId(), ps.getPaysId(),
                "v" + ps.getVersion() + " · " + ps.getFiscalYear(), "UPDATE_TR_SETTINGS",
                ConfigHistoryRecorder.diff(before, asMap(effective(v))), null, false);
        return get(parameterSetId);
    }

    public static List<String> validate(TrSettingsValues v) {
        List<String> e = new ArrayList<>();
        if (v.grossUpMethod() != null && !METHODS.contains(v.grossUpMethod()))
            e.add("Méthode de calcul du brut TR inconnue : " + v.grossUpMethod());
        if (v.fullMonthDays() != null && (v.fullMonthDays() < 1 || v.fullMonthDays() > 31))
            e.add("Les jours d'un mois complet doivent être entre 1 et 31");
        if (v.faceValuePerDay() != null && v.faceValuePerDay().signum() < 0) e.add("La valeur faciale ne peut pas être négative");
        if (v.cnssExemptPerDay() != null && v.cnssExemptPerDay().signum() < 0) e.add("La part exonérée ne peut pas être négative");
        if (v.cnssExcessMode() != null && !CNSS_MODES.contains(v.cnssExcessMode()))
            e.add("Mode CNSS sur l'excédent inconnu : " + v.cnssExcessMode());
        return e;
    }

    /** Valeurs appliquées : enregistrées, sinon défauts. */
    public static TrSettingsValues effective(TrSettingsValues s) {
        return new TrSettingsValues(
                s.grossUpMethod() != null ? s.grossUpMethod() : DEFAULTS.grossUpMethod(),
                s.fullMonthDays() != null ? s.fullMonthDays() : DEFAULTS.fullMonthDays(),
                s.faceValuePerDay(),
                s.cnssExemptPerDay() != null ? s.cnssExemptPerDay() : DEFAULTS.cnssExemptPerDay(),
                s.cnssExcessMode() != null ? s.cnssExcessMode() : DEFAULTS.cnssExcessMode(),
                s.settleCnssInDecember() != null ? s.settleCnssInDecember() : DEFAULTS.settleCnssInDecember());
    }

    public static TrSettingsValues values(PayrollTrSettings s) {
        return new TrSettingsValues(s.getGrossUpMethod(), s.getFullMonthDays(), s.getFaceValuePerDay(),
                s.getCnssExemptPerDay(), s.getCnssExcessMode(), s.getSettleCnssInDecember());
    }

    private static Map<String, String> asMap(TrSettingsValues v) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Méthode brut TR", v.grossUpMethod());
        m.put("Jours mois complet", String.valueOf(v.fullMonthDays()));
        m.put("Valeur faciale / jour", v.faceValuePerDay() == null ? "auto" : v.faceValuePerDay().toPlainString());
        m.put("Part exonérée CNSS / jour", v.cnssExemptPerDay() == null ? null : v.cnssExemptPerDay().toPlainString());
        m.put("CNSS excédent", v.cnssExcessMode());
        m.put("Régularisation décembre", String.valueOf(v.settleCnssInDecember()));
        return m;
    }

    private ParameterSet find(Long id) {
        return sets.findById(id).orElseThrow(() -> new NoSuchElementException("Jeu de paramètres introuvable : " + id));
    }
}
```
If `ConfigHistoryRecorder.diff` returns a `List<Change>` (it does), the `anyList()` matcher in the test holds. If `PayrollSimulatorService.DEFAULT_CNSS_EXEMPT_PER_DAY` or `FULL_VOUCHER_DAYS` is not public, make it public (both are `public static final` today).

- [ ] **Step 5: Controller**

```java
package com.daf360.payroll.modules.parameterset.controller;

import com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.*;
import com.daf360.payroll.modules.parameterset.service.ParameterSetService;
import com.daf360.payroll.modules.parameterset.service.PayrollTrSettingsService;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeContext;
import com.daf360.payroll.security.PermissionCatalog;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payroll/parameter-sets/{id}/tr-settings")
public class PayrollTrSettingsController {
    private final PayrollTrSettingsService service;
    private final ParameterSetService parameterSets;
    private final UserContextService userContext;

    public PayrollTrSettingsController(PayrollTrSettingsService service, ParameterSetService parameterSets,
                                       UserContextService userContext) {
        this.service = service; this.parameterSets = parameterSets; this.userContext = userContext;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.VIEW_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET + "')")
    public TrSettingsResponse get(@PathVariable Long id) { assertInScope(id); return service.get(id); }

    @PutMapping
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.APPROVE_PARAMSET + "','" + PermissionCatalog.APPROVE_PARAMSET_FAST_TRACK + "')")
    public TrSettingsResponse save(@PathVariable Long id, @RequestBody TrSettingsValues values) {
        assertInScope(id);
        return service.save(id, userContext.currentUserId(), values);
    }

    /** Même règle que PayrollFormulaController. */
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

- [ ] **Step 6: Run** `./mvnw -q test -Dtest=PayrollTrSettingsServiceTest` → PASS.
- [ ] **Step 7: Commit** DTOs, service, controller, test — `feat(tr-settings): TR settings service and REST endpoint (any status, history, 422)` + trailer.

---

### Task 7: Formulas service — TR group, save/validate TR formulas, preview with TR settings and detail

**Files:**
- Modify `src/main/java/com/daf360/payroll/modules/parameterset/dto/PayrollFormulaDtos.java`
- Modify `src/main/java/com/daf360/payroll/modules/parameterset/service/PayrollFormulaService.java`
- Modify `src/test/java/com/daf360/payroll/modules/parameterset/service/PayrollFormulaServiceTest.java` (add tests; keep existing ones compiling)

- [ ] **Step 1: DTO changes** (compatibility constructors keep existing callers/tests compiling)

```java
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
    /** trSettings null = réglages TR enregistrés ; valeurs toutes nulles = défauts. */
    public record PreviewRequest(List<FormulaInput> formulas, List<PreviewCase> cases,
                                 com.daf360.payroll.modules.parameterset.dto.PayrollTrSettingsDtos.TrSettingsValues trSettings) {
        public PreviewRequest(List<FormulaInput> formulas, List<PreviewCase> cases) { this(formulas, cases, null); }
    }
    public record TrLineSide(String rubriqueCode, Map<String, BigDecimal> variables, BigDecimal irppPart, BigDecimal cssPart) {}
    public record PreviewSide(Map<String, BigDecimal> variables, BigDecimal brutMensuel, BigDecimal baseImposable,
                              BigDecimal net, BigDecimal coutCharge, BigDecimal salaireBase, List<TrLineSide> tr) {
        public PreviewSide(Map<String, BigDecimal> variables, BigDecimal brutMensuel, BigDecimal baseImposable,
                           BigDecimal net, BigDecimal coutCharge, BigDecimal salaireBase) {
            this(variables, brutMensuel, baseImposable, net, coutCharge, salaireBase, List.of());
        }
    }
```

- [ ] **Step 2: Failing tests** — add to `PayrollFormulaServiceTest` (reuse its mocks/fixtures; the set fixture there must have an active NET_GARANTI rubrique for the preview test — add `tr198()` to the rubriques returned by `parameterSetService.loadRubriques`, as in Task 4):

```java
    @Test void getReturnsTrFormulasInTheirGroupWithMethodDefault() {
        FormulasResponse r = service.get(SET_ID);
        assertThat(r.formulas()).extracting(FormulaView::code)
                .containsExactly("BRUT_MENSUEL", "BASE_IMPOSABLE", "NET", "COUT_CHARGE",
                        "TR_NET", "TR_RETENUE", "TR_BASE_EXCEDENT", "TR_BRUT_LIGNE");
        FormulaView retenue = r.formulas().stream().filter(f -> f.code().equals("TR_RETENUE")).findFirst().orElseThrow();
        assertThat(retenue.group()).isEqualTo("TR");
        assertThat(retenue.defaultExpression()).isEqualTo("TR_NET");           // no settings row = NET_CONTRACTUEL
        assertThat(r.variables()).extracting(VariableView::code).contains("TR_MONTANT", "TR_PART_IMPOSABLE");
    }

    @Test void saveValidatesTrFormulas() {
        assertThatThrownBy(() -> service.save(SET_ID, 1L, List.of(new FormulaInput("TR_NET", "TR_PART_IMPOSABLE"))))
                .isInstanceOf(AssemblyFormulaException.class).hasMessageContaining("TR_NET");
        service.save(SET_ID, 1L, List.of(new FormulaInput("TR_NET", "TR_JOURS * 10")));
        verify(formulaRepo).saveAll(argThat(l -> ((List<PayrollFormula>) l).get(0).getCode().equals("TR_NET")));
    }

    @Test void saveTreatsMethodDefaultAsDefault() {
        service.save(SET_ID, 1L, List.of(new FormulaInput("TR_RETENUE", "TR_NET")));
        verify(formulaRepo, never()).saveAll(anyList());
    }

    @Test void previewWithProposedTrSettingsReturnsTrDetail() {
        var res = service.preview(SET_ID, new PreviewRequest(List.of(),
                List.of(new PreviewCase("REF_A", "BRUT_TO_NET", new BigDecimal("1768.173"), "CDI", false, 0)),
                new TrSettingsValues("EXACT", null, null, null, null, null)));
        PreviewResult r = res.get(0);
        assertThat(r.error()).isNull();
        assertThat(r.before().tr()).hasSize(1);
        assertThat(r.after().tr().get(0).variables()).containsKey("TR_BRUT_LIGNE");
        assertThat(r.after().tr().get(0).variables().get("TR_BRUT_LIGNE"))
                .isNotEqualByComparingTo(r.before().tr().get(0).variables().get("TR_BRUT_LIGNE"));
        verify(trRepo, never()).save(any());
    }

    @Test void previewRejectsInvalidTrSettings() {
        assertThatThrownBy(() -> service.preview(SET_ID, new PreviewRequest(List.of(), List.of(),
                new TrSettingsValues("FOO", null, null, null, null, null))))
                .isInstanceOf(AssemblyFormulaException.class);
    }
```
(`trRepo` = a new `PayrollTrSettingsRepository` mock: the service constructor gains no repository — see Step 3 — so declare `trRepo` only to prove nothing is written; if unused by the service, replace that verify by `verifyNoMoreInteractions(formulaRepo)` after the preview.) The test needs a real `PayrollSimulatorService` (as the existing preview tests use) and a `ParameterSet` fixture with IRPP brackets (copy `tunisia()`).

- [ ] **Step 3: Run** `./mvnw -q test -Dtest=PayrollFormulaServiceTest` → FAIL.

- [ ] **Step 4: Implement in `PayrollFormulaService`**

Helpers:
```java
    private static boolean isTr(String code) { return TrFormulas.CODES.contains(code); }
    private static boolean known(String code) { return AssemblyFormulas.CODES.contains(code) || isTr(code); }
    private static String method(ParameterSet ps) { return ps.trSettings() == null ? null : ps.trSettings().getGrossUpMethod(); }
    private static String defaultOf(String code, ParameterSet ps) {
        return isTr(code) ? TrFormulas.defaultOf(code, method(ps)) : AssemblyFormulas.defaultOf(code);
    }
    private static List<String> validate(String code, String e) {
        return isTr(code) ? TrFormulas.validate(code, e) : AssemblyFormulas.validate(code, e);
    }
    private static List<String> allCodes() {
        List<String> l = new ArrayList<>(AssemblyFormulas.CODES); l.addAll(TrFormulas.CODES); return l;
    }
```

`get`: build the views over `allCodes()`:
```java
        List<FormulaView> formulas = allCodes().stream().map(code -> {
            String custom = stored.get(code);
            String def = defaultOf(code, ps);
            List<String> allowed = List.copyOf(isTr(code) ? TrFormulas.allowedNames(code) : AssemblyFormulas.allowedNames(code));
            return new FormulaView(code, custom != null ? custom : def, def, custom != null, allowed, isTr(code) ? "TR" : "ASSEMBLY");
        }).toList();
        List<VariableView> variables = new ArrayList<>();
        AssemblyFormulas.VARIABLES.forEach(v -> variables.add(new VariableView(v.code(), v.labelFr(), v.labelEn(), v.definitionFr(), v.configLink(), "ASSEMBLY")));
        TrFormulas.VARIABLES.forEach(v -> variables.add(new VariableView(v.code(), v.labelFr(), v.labelEn(), v.definitionFr(), v.configLink(), "TR")));
```
`storedMap` → merge `AssemblyFormulas.custom(m)` and `TrFormulas.custom(m)`.

`save` and `preview`: replace `AssemblyFormulas.CODES.contains(in.code())` by `known(in.code())`, `AssemblyFormulas.defaultOf(in.code())` by `defaultOf(in.code(), ps)` (`stored` in preview), `AssemblyFormulas.validate` by `validate`. `snapshot(current)` iterates `allCodes()` with `defaultOf(code, ps)` (add the `ps` parameter); the `after` map uses `defaultOf(code, ps)` too.

`preview`:
```java
        ParameterSet stored = find(parameterSetId);
        Map<String, String> proposed = new LinkedHashMap<>(stored.customFormulas());
        proposed.putAll(stored.customTrFormulas());
        // … formula loop as today, with known()/defaultOf()/validate() …
        TrSettingsValues trIn = req.trSettings();
        if (trIn != null) {
            List<String> trErrors = PayrollTrSettingsService.validate(trIn);
            if (!trErrors.isEmpty()) errors.addAll(trErrors);
        }
        if (!errors.isEmpty()) throw new AssemblyFormulaException(String.join(" ; ", errors));
        ParameterSet candidate = detachedWith(stored, proposed, trIn);
```
`detachedWith(stored, formulas, trIn)`:
```java
        BeanUtils.copyProperties(stored, copy, "formulas", "trSettingsRows");
        // formulas list as today
        Set<PayrollTrSettings> tr = new HashSet<>();
        if (trIn == null) { if (stored.trSettings() != null) tr.add(stored.trSettings()); }
        else if (!trIn.allNull()) {
            PayrollTrSettings s = new PayrollTrSettings();
            s.setParameterSetId(stored.getId()); s.setGrossUpMethod(trIn.grossUpMethod()); s.setFullMonthDays(trIn.fullMonthDays());
            s.setFaceValuePerDay(trIn.faceValuePerDay()); s.setCnssExemptPerDay(trIn.cnssExemptPerDay());
            s.setCnssExcessMode(trIn.cnssExcessMode()); s.setSettleCnssInDecember(trIn.settleCnssInDecember());
            tr.add(s);
        }
        copy.setTrSettingsRows(tr);
```
A proposed `TR_RETENUE` equal to the default of the PROPOSED method must count as default: compute `String proposedMethod = trIn != null ? trIn.grossUpMethod() : method(stored);` and compare against `TrFormulas.defaultOf(code, proposedMethod)` for TR codes in the preview loop.

`side(r)`:
```java
        List<TrLineSide> tr = r.netGarantiLines() == null ? List.of() : r.netGarantiLines().stream()
                .map(l -> new TrLineSide(l.rubrique() == null ? null : l.rubrique().getCode(), l.variables(), l.irppPart(), l.cssPart()))
                .toList();
        return new PreviewSide(r.formulaVariables(), r.gross(), r.taxableBase(), r.netInHand(), r.loadedCost(), r.baseGross(), tr);
```

- [ ] **Step 5: Run** `./mvnw -q test -Dtest='PayrollFormulaServiceTest,PayrollFormulaController*'` → PASS.
- [ ] **Step 6: Commit** — `feat(tr-formulas): formulas API serves, validates and previews the meal voucher formulas and settings` + trailer.

---

### Task 8: Backend regression on the whole suite

- [ ] **Step 1:** `cd C:/Temp/pay-trf && ./mvnw -q test 2>&1 | tail -40`
Expected: test count = baseline + new tests; the only failure is `EngineConfigServiceTest.missingKeys_listsKeysUsedByActiveRubriques`. Any other failure = regression: fix before going on (defaults must be bit-identical).

- [ ] **Step 2 (extra regression check):** add to `PayrollSimulatorServiceTrFormulasTest` a parameterised test over the 3 methods × voucher days {22, 20, 0} × CNSS modes {NONE, MONTHLY, ACCRUED_YEAR_END}: for each combination, a set whose `payroll_formulas` holds all 4 TR defaults written out (`TrFormulas.defaultOf(code, method)`) gives the same `netInHand`, `gross`, `loadedCost` as a set with no formula, within 0.0001 — EXCEPT `TR_BASE_EXCEDENT` with NET_CONTRACTUEL and days ≠ full month (legacy uses `faceValue(withheld)`, see Task 5 note): exclude that combination explicitly with a comment. Run, commit `test(tr-formulas): written-out defaults equal the engine on every method, day count and CNSS mode`.

---

### Task 9: Frontend — API types and pure helpers

**Files:**
- Modify `C:/Temp/payf-trf/src/app/core/payroll-api.service.ts` (formula types ~line 44, methods ~line 1050)
- Create `src/app/modules/parameter-sets/formulas/tr-settings.ts`, `tr-settings.spec.ts`

- [ ] **Step 0: node_modules junction (removed at the end of Task 12)**

```bash
cd C:/Temp/payf-trf && cmd //c mklink /J node_modules C:\\Users\\ITEC2\\OneDrive\\Documents\\projects\\daf360-payroll-frontend\\node_modules
```

- [ ] **Step 1: Types and calls**

```ts
export type PayrollFormulaGroup = 'ASSEMBLY' | 'TR';
export interface PayrollFormulaView { code: string; expression: string; defaultExpression: string; custom: boolean; allowedNames: string[]; group: PayrollFormulaGroup; }
export interface PayrollFormulaVariable { code: string; labelFr: string; labelEn: string; definitionFr: string; configLink: string; group: PayrollFormulaGroup; }
export interface PayrollTrSettingsValues {
  grossUpMethod: string | null; fullMonthDays: number | null; faceValuePerDay: number | null;
  cnssExemptPerDay: number | null; cnssExcessMode: string | null; settleCnssInDecember: boolean | null;
}
export interface PayrollTrSettingsResponse {
  parameterSetId: number; saved: PayrollTrSettingsValues; effective: PayrollTrSettingsValues; defaults: PayrollTrSettingsValues;
  methods: string[]; cnssModes: string[]; hasVoucherRubrique: boolean;
}
export interface PayrollTrLineSide { rubriqueCode: string | null; variables: Record<string, number>; irppPart: number; cssPart: number; }
export interface PayrollFormulaPreviewSide { variables: Record<string, number>; brutMensuel: number; baseImposable: number; net: number; coutCharge: number; salaireBase: number; tr: PayrollTrLineSide[]; }
```
Methods:
```ts
  getTrSettings(parameterSetId: number): Observable<PayrollTrSettingsResponse> {
    return this.http.get<PayrollTrSettingsResponse>(`${this.base}/parameter-sets/${parameterSetId}/tr-settings`);
  }

  saveTrSettings(parameterSetId: number, values: PayrollTrSettingsValues): Observable<PayrollTrSettingsResponse> {
    return this.http.put<PayrollTrSettingsResponse>(`${this.base}/parameter-sets/${parameterSetId}/tr-settings`, values);
  }

  previewFormulas(parameterSetId: number, formulas: PayrollFormulaInput[], cases: PayrollFormulaPreviewCase[],
                  trSettings: PayrollTrSettingsValues | null = null): Observable<PayrollFormulaPreviewResult[]> {
    return this.http.post<PayrollFormulaPreviewResult[]>(`${this.base}/parameter-sets/${parameterSetId}/formulas/preview`,
      { formulas, cases, trSettings });
  }
```

- [ ] **Step 2: Failing spec** `tr-settings.spec.ts`

```ts
import { describe, expect, it } from 'vitest';
import { EMPTY_TR, normalizeTr, sameTr } from './tr-settings';

describe('tr-settings', () => {
  it('normalizes blanks and strings', () => {
    expect(normalizeTr({ ...EMPTY_TR, fullMonthDays: '' as unknown as number, faceValuePerDay: '9' as unknown as number, grossUpMethod: '' }))
      .toEqual({ ...EMPTY_TR, faceValuePerDay: 9 });
  });
  it('compares normalized values', () => {
    expect(sameTr({ ...EMPTY_TR, cnssExemptPerDay: 8 }, { ...EMPTY_TR, cnssExemptPerDay: '8' as unknown as number })).toBe(true);
    expect(sameTr(EMPTY_TR, { ...EMPTY_TR, grossUpMethod: 'EXACT' })).toBe(false);
    expect(sameTr({ ...EMPTY_TR, settleCnssInDecember: false }, EMPTY_TR)).toBe(false);
  });
});
```
Run: `npx ng test --watch=false --include src/app/modules/parameter-sets/formulas/tr-settings.spec.ts` → FAIL (module missing).

- [ ] **Step 3: Implement** `tr-settings.ts`

```ts
import { PayrollTrSettingsValues } from '../../../core/payroll-api.service';

export const EMPTY_TR: PayrollTrSettingsValues = {
  grossUpMethod: null, fullMonthDays: null, faceValuePerDay: null,
  cnssExemptPerDay: null, cnssExcessMode: null, settleCnssInDecember: null,
};

const num = (v: unknown): number | null => (v === null || v === undefined || v === '' ? null : Number(v));
const str = (v: unknown): string | null => (v === null || v === undefined || v === '' ? null : String(v));

/** Champs vides → null, nombres saisis en texte → nombres (null = défaut du moteur). */
export function normalizeTr(v: PayrollTrSettingsValues): PayrollTrSettingsValues {
  return {
    grossUpMethod: str(v.grossUpMethod), fullMonthDays: num(v.fullMonthDays), faceValuePerDay: num(v.faceValuePerDay),
    cnssExemptPerDay: num(v.cnssExemptPerDay), cnssExcessMode: str(v.cnssExcessMode),
    settleCnssInDecember: v.settleCnssInDecember === null || v.settleCnssInDecember === undefined ? null : !!v.settleCnssInDecember,
  };
}

export function sameTr(a: PayrollTrSettingsValues, b: PayrollTrSettingsValues): boolean {
  return JSON.stringify(normalizeTr(a)) === JSON.stringify(normalizeTr(b));
}
```

- [ ] **Step 4: Run** the spec → PASS; also run `npx ng test --watch=false --include src/app/modules/parameter-sets/formulas/formula-text.spec.ts` → PASS.
- [ ] **Step 5: Commit** `src/app/core/payroll-api.service.ts src/app/modules/parameter-sets/formulas/tr-settings.ts src/app/modules/parameter-sets/formulas/tr-settings.spec.ts` — `feat(tr-formulas): API calls for TR settings, TR preview detail, settings helpers` + trailer.

---

### Task 10: Frontend — TR settings card component

**Files:** Create `src/app/modules/parameter-sets/formulas/tr-settings-card.component.ts` and `.html` (styles: reuse the panel's classes — the card is rendered inside the panel, so put any new rule in the panel's scss in Task 11).

- [ ] **Step 1: Component**

```ts
import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { PayrollTrSettingsResponse, PayrollTrSettingsValues } from '../../../core/payroll-api.service';

@Component({
  selector: 'app-tr-settings-card',
  standalone: true,
  imports: [FormsModule, TranslatePipe],
  templateUrl: './tr-settings-card.component.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TrSettingsCardComponent {
  readonly settings = input.required<PayrollTrSettingsResponse>();
  /** Valeurs en cours (null = champ au défaut). */
  readonly value = input.required<PayrollTrSettingsValues>();
  readonly valueChange = output<PayrollTrSettingsValues>();

  patch(p: Partial<PayrollTrSettingsValues>): void { this.valueChange.emit({ ...this.value(), ...p }); }

  /** Valeur faciale automatique affichée en aide : montant ÷ jours (affichée par le panneau, pas recalculée ici). */
  accruedMode(): boolean {
    return (this.value().cnssExcessMode ?? this.settings().defaults.cnssExcessMode) === 'ACCRUED_YEAR_END';
  }
}
```

- [ ] **Step 2: Template**

```html
<article class="pf-card pf-tr-settings">
  <header class="pf-card__head"><h3>{{ 'PAYROLL.FORMULAS.TR_SETTINGS_TITLE' | translate }}</h3></header>
  <div class="pf-tr-grid">
    <label>{{ 'PAYROLL.FORMULAS.TR_METHOD' | translate }}
      <select id="tr-method" [ngModel]="value().grossUpMethod ?? ''" (ngModelChange)="patch({ grossUpMethod: $event || null })">
        <option value="">{{ 'PAYROLL.FORMULAS.TR_DEFAULT_IS' | translate: { value: ('PAYROLL.FORMULAS.TR_METHOD_' + settings().defaults.grossUpMethod) | translate } }}</option>
        @for (m of settings().methods; track m) { <option [value]="m">{{ ('PAYROLL.FORMULAS.TR_METHOD_' + m) | translate }}</option> }
      </select></label>
    <label>{{ 'PAYROLL.FORMULAS.TR_FULL_DAYS' | translate }}
      <input id="tr-days" type="number" min="1" max="31" [placeholder]="settings().defaults.fullMonthDays"
        [ngModel]="value().fullMonthDays" (ngModelChange)="patch({ fullMonthDays: $event === '' ? null : $event })" /></label>
    <label>{{ 'PAYROLL.FORMULAS.TR_FACE_VALUE' | translate }}
      <input id="tr-face" type="number" min="0" step="0.001" [placeholder]="'PAYROLL.FORMULAS.TR_FACE_AUTO' | translate"
        [ngModel]="value().faceValuePerDay" (ngModelChange)="patch({ faceValuePerDay: $event === '' ? null : $event })" /></label>
    <label>{{ 'PAYROLL.FORMULAS.TR_EXEMPT' | translate }}
      <input id="tr-exempt" type="number" min="0" step="0.001" [placeholder]="settings().defaults.cnssExemptPerDay"
        [ngModel]="value().cnssExemptPerDay" (ngModelChange)="patch({ cnssExemptPerDay: $event === '' ? null : $event })" /></label>
    <label>{{ 'PAYROLL.FORMULAS.TR_CNSS_MODE' | translate }}
      <select id="tr-cnss" [ngModel]="value().cnssExcessMode ?? ''" (ngModelChange)="patch({ cnssExcessMode: $event || null })">
        <option value="">{{ 'PAYROLL.FORMULAS.TR_DEFAULT_IS' | translate: { value: ('PAYROLL.FORMULAS.TR_CNSS_' + settings().defaults.cnssExcessMode) | translate } }}</option>
        @for (m of settings().cnssModes; track m) { <option [value]="m">{{ ('PAYROLL.FORMULAS.TR_CNSS_' + m) | translate }}</option> }
      </select></label>
    @if (accruedMode()) {
      <label class="pf-toggle"><input id="tr-settle" type="checkbox" [ngModel]="!!value().settleCnssInDecember"
        (ngModelChange)="patch({ settleCnssInDecember: $event ? true : null })" />
        {{ 'PAYROLL.FORMULAS.TR_SETTLE_DEC' | translate }}</label>
    }
  </div>
</article>
```
(Remove the unused comment on `accruedMode` neighbour if any; keep the component logic-free beyond `patch`.)

- [ ] **Step 3: Type-check** `npx tsc -p tsconfig.app.json --noEmit` → no error in the new files.
- [ ] **Step 4: Commit** both files — `feat(tr-formulas): TR settings card` + trailer.

---

### Task 11: Frontend — panel: TR block, settings draft, TR preview, save both, i18n

**Files:**
- Modify `src/app/modules/parameter-sets/formulas/payroll-formulas-panel.component.ts/.html/.scss`
- Modify `public/i18n/fr.json`, `public/i18n/en.json` (under `PAYROLL.FORMULAS`)

- [ ] **Step 1: Component state and logic** (in `payroll-formulas-panel.component.ts`)

Imports: add `forkJoin, of, switchMap` from `rxjs`, `PayrollTrSettingsResponse, PayrollTrSettingsValues` from the API, `EMPTY_TR, normalizeTr, sameTr` from `./tr-settings`, `TrSettingsCardComponent` to `imports`.

```ts
  readonly trSettings = signal<PayrollTrSettingsResponse | null>(null);
  /** Réglages TR en cours ; null = inchangés. */
  readonly trDraft = signal<PayrollTrSettingsValues | null>(null);

  readonly assemblyFormulas = computed(() => this.formulas().filter(f => f.group !== 'TR'));
  readonly trFormulas = computed(() => this.formulas().filter(f => f.group === 'TR'));
  readonly trValue = computed(() => this.trDraft() ?? this.trSettings()?.saved ?? EMPTY_TR);
  readonly trChanged = computed(() => {
    const d = this.trDraft(), s = this.trSettings();
    return !!d && !!s && !sameTr(d, s.saved);
  });
```
Change `changed`:
```ts
  readonly changed = computed(() => Object.keys(this.drafts()).length > 0 || this.trChanged());
```
Extend `FORMULA_CODES` with `'TR_NET', 'TR_RETENUE', 'TR_BASE_EXCEDENT', 'TR_BRUT_LIGNE'`.

```ts
  onTrChange(v: PayrollTrSettingsValues): void { this.trDraft.set(normalizeTr(v)); this.previewStale.set(true); }
```
`cancelAll()`: add `this.trDraft.set(null);`.
`goToConfig(v)`: `if (v.configLink !== 'input' && v.configLink !== 'tr') this.openConfig.emit(v.configLink as ConfigLink);` and in the template show the « Voir la configuration » link only when `v.configLink !== 'input' && v.configLink !== 'tr'`.

`runPreview()`: the snapshot and the call include the TR draft:
```ts
    const tr = this.trChanged() ? this.trDraft() : null;
    const snapshot = JSON.stringify([inputs, tr]);
    this.api.previewFormulas(id, inputs, cases, tr).subscribe({
      next: r => {
        if (id !== this.setId()) { this.previewing.set(false); return; }
        this.preview.set(r);
        if (JSON.stringify([this.inputs(), this.trChanged() ? this.trDraft() : null]) === snapshot) this.previewStale.set(false);
        this.previewing.set(false);
      },
      error: err => { this.error.set(this.message(err)); this.previewing.set(false); },
    });
```
`save()`: settings first (the TR_RETENUE default depends on the saved method), then formulas, then reload:
```ts
  save(): void {
    if (!this.canSave()) return;
    this.error.set(null);
    this.saving.set(true);
    const id = this.set().id;
    const inputs = this.inputs();
    const tr$ = this.trChanged() ? this.api.saveTrSettings(id, this.trDraft()!) : of(null);
    tr$.pipe(switchMap(() => inputs.length ? this.api.saveFormulas(id, inputs) : of(null))).subscribe({
      next: () => { this.saving.set(false); this.load(id); },
      error: err => { this.error.set(this.message(err)); this.saving.set(false); },
    });
  }
```
`load(id)`: fetch both:
```ts
    forkJoin({ f: this.api.getFormulas(id), tr: this.api.getTrSettings(id) }).subscribe({
      next: ({ f, tr }) => {
        if (seq !== this.loadSeq) return;
        this.formulas.set(f.formulas); this.variables.set(f.variables); this.trSettings.set(tr);
        this.cancelAll(); this.loading.set(false);
      },
      error: err => { if (seq !== this.loadSeq) return; this.error.set(this.message(err)); this.loading.set(false); },
    });
```
`resultRows(r)`: keep only ASSEMBLY variables in the main table: `this.variables().filter(v => v.code !== 'SALAIRE_BASE' && v.group !== 'TR')`.
TR preview rows:
```ts
  private static readonly TR_ROWS = ['TR_NET', 'TR_RETENUE', 'TR_BASE_EXCEDENT', 'TR_PART_IMPOSABLE',
    'TR_CNSS_EXC_SAL', 'TR_CNSS_EXC_PAT', 'TR_BRUT_LIGNE'];

  trRows(r: PayrollFormulaPreviewResult): { key: string; before?: number; after?: number }[] {
    const b = r.before?.tr?.[0], a = r.after?.tr?.[0];
    if (!b && !a) return [];
    return [
      ...PayrollFormulasPanelComponent.TR_ROWS.map(k => ({ key: k, before: b?.variables[k], after: a?.variables[k] })),
      { key: 'TR_IRPP_PART', before: b?.irppPart, after: a?.irppPart },
      { key: 'TR_CSS_PART', before: b?.cssPart, after: a?.cssPart },
    ];
  }
```
`nameOf`/`hintOf`: for `TR_IRPP_PART` / `TR_CSS_PART` return `this.i18n.instant('PAYROLL.FORMULAS.' + code)` (add a branch before the final `return code`).

- [ ] **Step 2: Template** (`payroll-formulas-panel.component.html`)

1. Move the `<article class="pf-card">…</article>` body of the formulas loop into `<ng-template #formulaCard let-f>` (add `NgTemplateOutlet` to `imports`), then render:
```html
  <section class="pf-list">
    @for (f of assemblyFormulas(); track f.code) { <ng-container *ngTemplateOutlet="formulaCard; context: { $implicit: f }" /> }
    <!-- Salaire de base read-only card: unchanged -->
  </section>

  <section class="pf-list pf-tr">
    <h3>{{ 'PAYROLL.FORMULAS.TR_TITLE' | translate }}</h3>
    <p class="pf-muted">{{ 'PAYROLL.FORMULAS.TR_INTRO' | translate }}</p>
    @if (trSettings(); as s) {
      @if (!s.hasVoucherRubrique) { <p class="pf-warning">{{ 'PAYROLL.FORMULAS.TR_NO_RUBRIQUE' | translate }}</p> }
      <app-tr-settings-card [settings]="s" [value]="trValue()" (valueChange)="onTrChange($event)" />
    }
    @for (f of trFormulas(); track f.code) { <ng-container *ngTemplateOutlet="formulaCard; context: { $implicit: f }" /> }
  </section>
```
2. In the preview, after the main table of each case:
```html
        @if (trRows(r).length) {
          <h5>{{ 'PAYROLL.FORMULAS.TR_DETAIL' | translate }}</h5>
          <div class="pf-table-wrap"><table class="pf-table">
            <thead><tr><th></th><th>{{ 'PAYROLL.FORMULAS.BEFORE' | translate }}</th>
              <th>{{ 'PAYROLL.FORMULAS.AFTER' | translate }}</th><th>{{ 'PAYROLL.FORMULAS.DELTA' | translate }}</th></tr></thead>
            <tbody>
              @for (row of trRows(r); track row.key) {
                <tr [class.pf-row--diff]="delta(row.before, row.after) !== 0">
                  <th scope="row"><span class="pf-hint" tabindex="0" [attr.data-hint]="hintOf(row.key)">{{ nameOf(row.key) }}</span></th>
                  <td>{{ row.before | number: '1.3-3' }}</td><td>{{ row.after | number: '1.3-3' }}</td>
                  <td>{{ delta(row.before, row.after) | number: '1.3-3' }}</td>
                </tr>
              }
            </tbody>
          </table></div>
        }
```

- [ ] **Step 3: Styles** (`.scss`)

```scss
.pf-tr { margin-top: 1.5rem; }
.pf-tr-grid {
  display: grid; gap: .75rem; grid-template-columns: repeat(auto-fit, minmax(min(100%, 14rem), 1fr));
  label { display: flex; flex-direction: column; gap: .25rem; font-size: .875rem; }
  .pf-toggle { flex-direction: row; align-items: center; }
}
```

- [ ] **Step 4: i18n** — add under `PAYROLL.FORMULAS` in `public/i18n/fr.json` (and the English equivalents in `en.json`):

```json
"TR_TITLE": "Ticket restaurant",
"TR_INTRO": "Calcul de la rubrique en net garanti : réglages du jeu de paramètres et formules de chaque ligne.",
"TR_NO_RUBRIQUE": "Aucune rubrique en net garanti active dans ce jeu : les réglages et formules s'appliqueront dès qu'une rubrique sera ajoutée.",
"TR_SETTINGS_TITLE": "Réglages du ticket restaurant",
"TR_METHOD": "Méthode de calcul du brut TR",
"TR_METHOD_NET_CONTRACTUEL": "Net contractuel (Sage)",
"TR_METHOD_EXACT": "Exacte (net garanti)",
"TR_METHOD_ONE_PASS": "Un seul passage",
"TR_FULL_DAYS": "Jours d'un mois complet",
"TR_FACE_VALUE": "Valeur faciale par jour",
"TR_FACE_AUTO": "Automatique : montant ÷ jours",
"TR_EXEMPT": "Part exonérée de CNSS par jour",
"TR_CNSS_MODE": "CNSS sur l'excédent",
"TR_CNSS_NONE": "Aucune",
"TR_CNSS_MONTHLY": "Mensuelle (sur le bulletin)",
"TR_CNSS_ACCRUED_YEAR_END": "À régulariser en fin d'année",
"TR_SETTLE_DEC": "Régulariser la part salariale en décembre",
"TR_DEFAULT_IS": "Par défaut ({{value}})",
"TR_DETAIL": "Détail ticket restaurant",
"TR_IRPP_PART": "IRPP ajouté par le TR",
"TR_CSS_PART": "CSS ajoutée par le TR",
"CODE": { "TR_NET": "Net TR", "TR_RETENUE": "Retenue TR (avance TR)", "TR_BASE_EXCEDENT": "Base CNSS de l'excédent", "TR_BRUT_LIGNE": "Brut TR" }
```
`CODE` already exists: merge the 4 keys into it, do not create a second `CODE` object. English: "Meal voucher", "Meal voucher settings", "Voucher gross method", "Contractual net (Sage)", "Exact (guaranteed net)", "Single pass", "Days of a full month", "Face value per day", "Automatic: amount ÷ days", "CNSS-exempt part per day", "CNSS on the excess", "None", "Monthly (on the payslip)", "Settled at year end", "Settle the employee share in December", "Default ({{value}})", "Meal voucher detail", "Income tax added by the voucher", "CSS added by the voucher", codes "Voucher net", "Voucher deduction (advance)", "CNSS base of the excess", "Voucher gross"; TR_INTRO / TR_NO_RUBRIQUE translated likewise.

- [ ] **Step 5: Check** `npx tsc -p tsconfig.app.json --noEmit` and `npx ng test --watch=false --include 'src/app/modules/parameter-sets/formulas/**/*.spec.ts'` → OK. Validate both JSON files parse (`node -e "JSON.parse(require('fs').readFileSync('public/i18n/fr.json','utf8'))"`, same for en).
- [ ] **Step 6: Commit** the panel files, the card is already committed, the 2 i18n files — `feat(tr-formulas): meal voucher block in the formulas tab (settings, formulas, preview detail)` + trailer.

---

### Task 12: Frontend — copy TR settings with a new version, build

**Files:** Modify `src/app/modules/parameter-sets/parameter-sets.component.ts` (~line 1304, the `switchMap(created => …getFormulas(sourceId)…)` block).

- [ ] **Step 1: Copy settings before formulas** (the TR_RETENUE default depends on the method):

```ts
      switchMap(created => !sourceId ? of(created) : this.api.getTrSettings(sourceId).pipe(
        switchMap(tr => Object.values(tr.saved).some(v => v !== null)
          ? this.api.saveTrSettings(created.id, tr.saved) : of(null)),
        switchMap(() => this.api.getFormulas(sourceId)),
        map(r => r.formulas.filter(f => f.custom).map(f => ({ code: f.code, expression: f.expression }))),
        switchMap(custom => custom.length
          ? this.api.saveFormulas(created.id, custom).pipe(map(() => created))
          : of(created)),
        map(() => created),
        catchError(() => {
          this.notification.warning(this.t('PAYROLL.FORMULAS.COPY_FAILED'));
          return of(created);
        }),
      )),
```
(Keep the existing comment, extended: « Les formules et réglages TR du jeu source suivent le nouveau jeu. »)

- [ ] **Step 2: Build check outside dist**

```bash
cd C:/Temp/payf-trf && npx ng build --configuration development --output-path C:/Temp/payf-trf-build
git checkout -- tsconfig.federation.json 2>/dev/null; git status --short
```
Expected: build OK; `git status` shows no generated file. Then remove the junction: `cmd //c rmdir node_modules` and `rm -rf C:/Temp/payf-trf-build`.

- [ ] **Step 3: Commit** `parameter-sets.component.ts` — `feat(tr-formulas): a new parameter-set version copies the TR settings` + trailer.

---

### Task 13: Local deploy and E2E

- [ ] **Step 1: Rebuild the local payroll containers from the worktrees**

Copy the scratchpad `compose.formulas.yml` to `compose.trf.yml` with build contexts `C:/Temp/pay-trf` and `C:/Temp/payf-trf` (frontend needs the `.npmrc` copied into the worktree — git-ignored, never committed). Tag current images first:
```bash
docker tag projects-daf360-payroll-backend:latest projects-daf360-payroll-backend:before-trf
docker tag projects-daf360-payroll-frontend:latest projects-daf360-payroll-frontend:before-trf
```
Build and restart only `daf360-payroll-backend-dev` and `daf360-payroll-frontend-dev`. Backend health: `curl -s localhost:8893/actuator/health` → UP.

- [ ] **Step 2: API E2E on the local Tunisia set** (extend scratchpad `e2e_formulas.py` → `e2e_tr.py`; token minted with `mint.js`, never printed). Checks:
  1. `GET /tr-settings` → `saved` all null, `effective.grossUpMethod = NET_CONTRACTUEL`, `hasVoucherRubrique = true`.
  2. `GET /formulas` → 8 formulas, TR group, `TR_RETENUE` default `TR_NET`.
  3. Preview with `trSettings.grossUpMethod = EXACT` → `before.tr[0]` ≠ `after.tr[0]` on `TR_BRUT_LIGNE`; DB unchanged (row count 0).
  4. Preview with `TR_NET = TR_JOURS * 10` → after `TR_NET` = 220.
  5. `PUT /tr-settings` invalid (`fullMonthDays: 40`) → 422.
  6. `PUT /tr-settings {grossUpMethod: EXACT}` → individual simulation (BRUT_TO_NET, same gross) TR gross changes; history entry `UPDATE_TR_SETTINGS` present.
  7. `PUT /formulas [TR_RETENUE = TR_MONTANT - 10]` → simulation cash net +10.
  8. Reset: `PUT /formulas [TR_RETENUE = null]`, `PUT /tr-settings {all null}` → simulation back to step-0 values; `payroll_tr_settings` empty and no TR row in `payroll_formulas`.

- [ ] **Step 3: Browser** — Playwright script (scratchpad `formulas_shots.js` pattern, `NODE_PATH=C:/Users/ITEC2/OneDrive/Documents/projects/pdf-service-master/node_modules`): open Paie > Jeux de paramètres > TN set > Formules, scroll to « Ticket restaurant », screenshot settings card + 4 formulas; change method to Exacte, run preview, screenshot the TR detail; check Save enabled only after preview; cancel. Look at every screenshot.

- [ ] **Step 4: Final reviews** — whole-branch code review (subagent) on the 3 worktrees; fix findings; re-run the backend suite and the front specs.

- [ ] **Step 5: Report to the user** (French): commits per repo, tests, E2E, screenshots, the legacy excess-base observation (Task 5 note), deploy order V49 → V50 → payroll-service → payroll-frontend, nothing pushed.

# Ticket restaurant (TR): editable formulas and saved settings — design

Date: 2026-12-28. Status: approved by the user (options B + C, storage approach 1).
Extends: `2026-12-28-payroll-formulas-design.md` (assembly formulas Brut / Base imposable / Net / Coût chargé).

## 1. Goal

The meal voucher (TR) is a payroll rubrique in calc mode `NET_GARANTI` (Tunisia: « Tickets restaurant », 198).
Today its computation is hard-coded in `PayrollSimulatorService` and its rule settings (gross-up method,
face value, CNSS-exempt part, CNSS excess mode, December settlement) only come with each simulation request,
so in practice they always take their defaults.

This feature:

- **B** — exposes the TR computation as 4 editable formulas over named variables, like the assembly formulas;
- **C** — saves the TR rule settings per parameter set and lets the admin edit them on the same screen.

Without a saved setting and without a custom formula, every result stays identical to today.

Scope: the simulator (individual simulation, employee configuration, cohorts). The payroll run
(`PayrollOrchestrator`, « Calcul de paie ») is not concerned.

## 2. Current computation (reference)

Per `NET_GARANTI` rubrique of amount A, with options (`TaxOptions`, `TrRule`):

- face value / day F = `trFaceValuePerDay`, else A / 22;
- net TR = days × F (days = `voucherDays`, default 22; default F: A × days / 22, one rounding);
- withheld (« AVANCE TR »): method NET_CONTRACTUEL (default, Sage) = net TR; EXACT / ONE_PASS = A;
- CNSS excess base E = days × max(0, F − exempt/day), exempt default 8 (computed only if mode ≠ NONE);
- C_ee / C_er = increase of the ordinary social charges when E is added to the social base;
- taxable part H = gross-up: NET_CONTRACTUEL `balanceToNet` (bisection to the contractual net),
  EXACT `grossUp` (smallest G with G − ΔIRPP − ΔCSS = net), ONE_PASS `grossUpOnePass`;
- line gross = H + C_ee in mode MONTHLY, else H;
- CNSS modes: NONE, MONTHLY, ACCRUED_YEAR_END (default: reported only; optional December settlement).

The constant 22 (`FULL_VOUCHER_DAYS`) is also used by `fullVoucher()` and by the net→gross solver choices.

## 3. TR formulas (B)

Evaluated per `NET_GARANTI` rubrique with the existing exact BigDecimal `AssemblyExpression`
(+ − × ÷, parentheses, `min`, `max`, `round`; strict).

### 3.1 Variables

Configuration inputs:

| Code | Readable name (FR) | Value |
|---|---|---|
| `TR_MONTANT` | Montant de la rubrique TR | rubrique amount (198) |
| `TR_JOURS` | Jours de ticket du mois | voucher days of the simulation (default = `TR_JOURS_MOIS`) |
| `TR_JOURS_MOIS` | Jours d'un mois complet | setting, default 22 |
| `TR_VALEUR_FACIALE` | Valeur faciale par jour | setting, else `TR_MONTANT / TR_JOURS_MOIS` (scale 4) |
| `TR_EXONERE_JOUR` | Part exonérée de CNSS par jour | setting, default 8 |

Engine-computed (read-only):

| Code | Readable name (FR) | Value |
|---|---|---|
| `TR_PART_IMPOSABLE` | Partie imposable du TR (remontée) | H from the gross-up method |
| `TR_CNSS_EXC_SAL` | CNSS salariale sur l'excédent | C_ee (0 when mode NONE) |
| `TR_CNSS_EXC_PAT` | CNSS patronale sur l'excédent | C_er (0 when mode NONE) |

Formula results are also variables for the formulas after them: `TR_NET`, `TR_RETENUE`, `TR_BASE_EXCEDENT`.

### 3.2 Formulas, in evaluation order

| Code | Name (FR) | Default |
|---|---|---|
| `TR_NET` | Net TR (net garanti) | `TR_JOURS * TR_VALEUR_FACIALE` |
| `TR_RETENUE` | Retenue TR (« AVANCE TR ») | NET_CONTRACTUEL: `TR_NET`; EXACT / ONE_PASS: `TR_MONTANT` |
| `TR_BASE_EXCEDENT` | Base CNSS de l'excédent | `TR_JOURS * max(0, TR_VALEUR_FACIALE - TR_EXONERE_JOUR)` |
| `TR_BRUT_LIGNE` | Brut TR | `TR_PART_IMPOSABLE + TR_CNSS_EXC_SAL` |

`TR_RETENUE` has a method-dependent default: the catalogue returns the default for the method in force.
In `TR_BRUT_LIGNE`, `TR_CNSS_EXC_SAL` is passed as 0 unless the mode is MONTHLY (as today: the CNSS is
added to the gross only in that mode).

### 3.3 Flow

1. `TR_NET` = the net the gross-up guarantees (EXACT / ONE_PASS) — replaces `voucherNet`.
2. `TR_RETENUE` = amount withheld from the cash net — replaces `withheld`
   (NET_CONTRACTUEL: also the amount the balancing works with).
3. `TR_BASE_EXCEDENT` = E, used to compute C_ee / C_er (mode ≠ NONE) — replaces `cnssExcessBase`.
4. The engine computes H with the method in force, then C_ee / C_er.
5. `TR_BRUT_LIGNE` = line gross — replaces `monthly ? H + C_ee : H`. The sum of the lines feeds `TR_BRUT`
   of the assembly formulas. The taxable base still grows by H (as today).

Engine rule kept from the first feature: when a formula is not custom (no row), the engine keeps its
legacy value (no re-evaluation), so default results are bit-identical, including the one-rounding default
net TR.

A rubrique whose amount ≤ 0 is skipped as today. NET_CONTRACTUEL with `TR_NET` ≤ 0: no line, as today.

### 3.4 Validation (422)

- names: the variables of 3.1 + results of previous TR formulas only (no forward reference);
- `TR_PART_IMPOSABLE`, `TR_CNSS_EXC_SAL`, `TR_CNSS_EXC_PAT` forbidden in `TR_NET`, `TR_RETENUE`,
  `TR_BASE_EXCEDENT` (they depend on them);
- the assembly variables (SALAIRE_BASE, IRPP…) are not available in TR formulas;
- max 500 characters, `round()` digits integer in [−10, 10], control-case evaluation with non-zero values
  (same rules as `AssemblyFormulas.validate`).

### 3.5 Known limit

With NET_CONTRACTUEL the balancing solves H to reach the contractual net; a custom `TR_BRUT_LIGNE` is applied
after it and is not seen by the balancing (same class of limit as a custom NET, spec §2 of the first feature).

## 4. Saved TR settings (C)

### 4.1 Settings

| Field | Values | Default (no row / null) |
|---|---|---|
| `gross_up_method` | NET_CONTRACTUEL, EXACT, ONE_PASS | NET_CONTRACTUEL |
| `full_month_days` | 1–31 | 22 |
| `face_value_per_day` | ≥ 0 or null | null = amount / full_month_days |
| `cnss_exempt_per_day` | ≥ 0 | 8 |
| `cnss_excess_mode` | NONE, MONTHLY, ACCRUED_YEAR_END | ACCRUED_YEAR_END |
| `settle_cnss_in_december` | bit | 0 |

Precedence: simulation request field (kept for compatibility) > saved setting > engine default.
`full_month_days` replaces the constant 22 everywhere the engine uses it (default face value, default days,
`fullVoucher()`, solver choices).

### 4.2 Storage (daf360-sql, db-payroll V50, re-runnable)

- table `dbo.payroll_tr_settings`: `id` PK, `parameter_set_id` FK → `parameter_sets` UNIQUE, the 6 fields
  (CHECK on the enums and ranges), `updated_by NVARCHAR(150)`, `updated_at DATETIME2`;
- `payroll_formulas` CHECK constraint extended with `TR_NET`, `TR_RETENUE`, `TR_BASE_EXCEDENT`, `TR_BRUT_LIGNE`.

V50 depends on V49 (`payroll_formulas`): the sql branch starts from `feature/payroll-formulas`.

### 4.3 API (payroll-service)

- `GET /api/payroll/parameter-sets/{id}/tr-settings`: saved values, effective values (defaults applied),
  defaults, allowed values;
- `PUT /api/payroll/parameter-sets/{id}/tr-settings`: save (all fields null = delete the row = defaults);
  history action `UPDATE_TR_SETTINGS` (ConfigHistoryRecorder);
- TR formulas: through the existing `/formulas` GET / PUT (new codes; GET returns them in a `tr` group with
  their variables and the method-dependent default);
- `POST /formulas/preview`: also accepts proposed TR settings; the 2 reference cases return the TR detail
  (net, retenue, excess base, H, C_ee, line gross, IRPP and CSS added) current vs proposed;
- permissions, pays-scope check, any parameter-set status, 422 on invalid input: as the formulas API.

### 4.4 New version copy

When a new parameter set is created from the active rules, its TR settings row is copied with the custom
formulas (frontend `submitNewSet`, as for the formulas).

## 5. Screen (payroll-frontend, « Formules » tab)

New block « Ticket restaurant » under the assembly formulas:

- settings card: method (select), full month days, face value (empty = automatic, shows the computed
  value), exempt per day, CNSS excess mode (select), December settlement (checkbox, only with
  ACCRUED_YEAR_END); each field shows its default;
- the 4 TR formulas in the same editor (readable names, hover descriptions, chips, live syntax check,
  « Revenir au défaut »);
- preview on the 2 cases: TR detail current vs proposed, gap; Save enabled only after a preview of the
  current proposal;
- no active `NET_GARANTI` rubrique in the set: an information line; settings and formulas stay editable.

FR/EN.

## 6. Tests

- regression: defaults (no row) = current engine on the whole existing suite, including April (EXACT) and
  August (ONE_PASS) payslip cases and the NET_CONTRACTUEL bench cases;
- unit: TR catalogue / validation, settings precedence (request > saved > default), `full_month_days`
  ≠ 22, each custom formula changes what it should;
- service / controller: GET / PUT / preview, 422, scope, history;
- E2E API on the local TN set: preview writes nothing, save changes the simulation, reset restores it;
- browser screenshots of the block.

## 7. Delivery

Branch `feature/payroll-tr-formulas`:

- payroll-service from `origin/main` (contains the formulas feature);
- payroll-frontend and daf360-sql from `feature/payroll-formulas` (not merged yet; V50 needs V49 and the
  TR block extends the formulas panel).

Local only, no push until asked. Deploy order: V49, V50, payroll-service, payroll-frontend.

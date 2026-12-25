# Clôture de paie — étapes 2 et 3 : conception

Date : 2026-12-25 · Suite de `2026-12-24-payroll-period-closure-design.md` (étape 1, implémentée)
Décisions prises par Claude sur délégation explicite de l'utilisateur (« je te donne toutes les permissions jusqu'à une version prête à tester »). Local uniquement, rien n'est poussé.

## 0. Périmètre

| # | Fonction | Repos |
|---|---|---|
| A | **Date limite de saisie** : après une date par pays, les éléments variables d'un mois de paie sont verrouillés (RH : absences, autorisations ; Paie : primes, échéances d'avance). Un mois clôturé est toujours verrouillé. Dérogation par permission (sauf mois clôturé). | sql, payroll, rh, payroll-front |
| B | **Liste de contrôle avant clôture** : contrôles non bloquants affichés avant de clôturer. | payroll, rh, payroll-front |
| C | **Rappels** in-app + e-mail aux détenteurs de `PAYROLL_CLOSE_PERIOD` du pays : J-5, J-2, J ; et avis de clôture automatique. | sql, payroll, rh |
| D | **Lien P&L** : la clôture P&L d'un mois exige que la paie du pays soit clôturée (désactivable par propriété). | payroll, facturation |
| E | **Correctif** : contrôle du pays sur les autres routes « Absences et période de paie » (`view`, `savePeriod`, `saveRule`). | payroll |

Hors périmètre : heures sup. du Timesheet (autre application), modification des écrans RH (les refus 409 s'affichent par les messages d'erreur existants), bascule automatique d'une saisie tardive au mois suivant.

## 1. A — Date limite de saisie

### 1.1 Règle
- Nouvelle colonne `payroll_period_settings.input_deadline_day` TINYINT NULL (1–31) : jour du **mois de paie M** (ramené au dernier jour du mois) après lequel les saisies de M sont verrouillées. Vide = pas de date limite.
- **Mois de paie d'une date** `d` (pays de période `startDay`) : `startDay ≤ 1` → `YearMonth.from(d)` ; sinon `d.day ≥ startDay` → mois suivant, sinon mois de `d`. (Cohérent avec `PayrollLeaveSettingsService.period`.)
- **Verrou du mois M** (`ClosureCalendar.inputLock`) :
  - `CLOSED` si le mois est clôturé ;
  - `DEADLINE_PASSED` si `input_deadline_day` renseigné et `aujourd'hui > date limite de M` ;
  - sinon `OPEN`.
- **Dérogation** : permission `PAYROLL_BYPASS_INPUT_DEADLINE` → autorisée malgré `DEADLINE_PASSED`, jamais malgré `CLOSED` (il faut rouvrir).
- Message 409 : « Saisie verrouillée pour la paie de MM/AAAA : date limite du JJ/MM/AAAA dépassée. » / « Saisie verrouillée : la paie de MM/AAAA est clôturée — demandez sa réouverture. »

### 1.2 API Paie
- Interne (clé `X-Internal-Key` = `app.internal-api-key`, contrôle dans le contrôleur comme `InternalPayslipGrossController`) :
  `GET /api/payroll/internal/period-lock?paysId=&from=yyyy-MM-dd&to=yyyy-MM-dd` → `{ paysId, months: [{year, month, lock, deadline, closed}], locked: bool, lockedMonth: {year,month,lock,deadline}|null, message: string|null }` — `locked` vrai si au moins un mois de paie touché par [from,to] est verrouillé ; `lockedMonth` = le premier verrouillé (CLOSED prioritaire). Plage max 400 jours, sinon 400.
- Service `PeriodInputLockService` (payroll) : `lockFor(paysId, ym)`, `monthsTouched(paysId, from, to)`, `requireInputsOpen(paysId, ym, bypass)` (lève `IllegalStateException` → 409).
- MonthView (étape 1) reçoit `inputDeadline` (date) et `inputLock` (`OPEN|DEADLINE_PASSED|CLOSED`).
- Réglage : `PUT /api/payroll/admin/leave-settings/{paysId}/closing` accepte `inputDeadlineDay` (null permis) ; `SettingsView.inputDeadlineDay`.

### 1.3 Gardes côté Paie
- **Primes** (`EmployeePayrollBonusController/Service`) : ajout et suppression d'une prime de M refusés si M verrouillé (dérogation possible). Le pays = pays de la config paie de l'employé (sinon `users_ref.pays_id`).
- **Avances** (`SalaryAdvanceService`) :
  - `approve` : si le premier mois choisi est verrouillé → 400 « Choisissez un premier mois de retenue dont la saisie est ouverte. » ;
  - `disburse` : le décalage automatique vise le premier mois **non verrouillé** ≥ mois courant (au lieu du mois courant) ;
  - `skip`, `markDeducted`, `waive` sur une échéance d'un mois verrouillé → 409 (dérogation possible sauf CLOSED) ;
  - le nouveau mois ajouté par `skip` est le premier mois non verrouillé après la dernière échéance.

### 1.4 Gardes côté RH
- Client `PayrollPeriodLockClient` (RH) : `GET {payroll-api-base-url}/api/payroll/internal/period-lock` avec `X-Internal-Key` = `app.internal-api-key`. **Fail-open** : URL vide, erreur réseau ou réponse illisible → autorisé + log WARN (le verrou du calcul de paie reste la garantie forte ; RH ne doit pas être bloqué par une panne de la Paie).
- Pays utilisé : `pays_id` de la demande (copié de l'utilisateur à la création).
- Écritures gardées (refus 409 si un mois de paie touché est verrouillé, sauf dérogation sur DEADLINE_PASSED ; l'acteur porte `PAYROLL_BYPASS_INPUT_DEADLINE` dans son jeton) :
  - Congés : `decide` vers VALIDE ; `bulkApprove` (chaque demande verrouillée est **ignorée** et listée dans le résultat au lieu de faire échouer tout le lot) ; `createForEmployee` (régularisation) ; `update` d'une demande VALIDE ou avec `canSettle` (anciennes **et** nouvelles dates) ; `archive` d'une demande VALIDE ; `applyModification` (anciennes et nouvelles dates) — donc aussi `LeaveModificationService.decideAsHr` en approbation.
  - Autorisations : `settle` ; `decide` vers VALIDE ; `update` d'une autorisation VALIDE ou avec `canSettle` ; `archive` d'une VALIDE.
  - Non gardés : création self-service (reste EN_ATTENTE), refus, retrait d'une demande en attente.
- Lecture de la permission de dérogation : via les autorités Spring de la requête courante (`SecurityContextHolder`).

## 2. B — Liste de contrôle avant clôture

`GET /api/payroll/period-closures/{paysId}/{year}/{month}/checklist` (mêmes droits que la liste) →
`{ items: [{ code, severity: WARNING|INFO, status: OK|ISSUE|UNKNOWN, count, label, details: [string] (≤ 20) }] }`. Aucun contrôle ne bloque la clôture.

| Code | Gravité | Règle | Source |
|---|---|---|---|
| `EMPLOYEES_WITHOUT_RESULT` | WARNING | salariés actifs du pays sans `payroll_results` pour M | RH `payroll-sync/employees` (`HrEmployeeClient.fetchActiveEmployees`) + résultats |
| `EMPLOYEES_WITHOUT_CONFIG` | WARNING | salariés actifs sans `employee_payroll_config` | idem + `findByProfileUserIdIn` |
| `CONVERGENCE_FAILURES` | WARNING | derniers résultats du mois avec `convergence_ok = 0` | résultats |
| `PENDING_RH_REQUESTS` | WARNING | absences/autorisations EN_ATTENTE et demandes de modification en cours touchant la période de paie de M | nouveau RH interne `GET /api/hr/internal/payroll-inputs/pending?paysId=&from=&to=` → `{absences, autorisations, modifications}` |
| `ADVANCES_NOT_SETTLED` | INFO | échéances PLANNED du mois | avances |
| `PAYSLIPS_NOT_IMPORTED` | INFO | aucune fiche de paie SUCCESS du mois | `PayslipGrossService.monthGross` |

Source injoignable → `status = UNKNOWN`, `count = null`. Les `details` donnent des noms de salariés (écran interne, même droits que les résultats de paie).

Front : la fenêtre « Clôturer » charge la liste et l'affiche (icônes OK / attention / inconnu) au-dessus du bouton ; une action « Contrôles » dans le tableau ouvre la même liste en lecture.

## 3. C — Rappels et avis

- Payroll : tâche `PeriodReminderJob` (cron `app.period-closure.reminder-cron`, défaut `0 0 7 * * *`, même zone, désactivable `app.period-closure.reminders-enabled`, défaut true). Jours : `app.period-closure.reminder-days` (défaut `5,2,0`).
- Pour chaque pays ayant un jour de clôture, chaque mois OUVERT des 12 derniers mois jusqu'au mois courant dont `date objectif − aujourd'hui` ∈ jours → un rappel `PAYROLL_CLOSING_REMINDER` (variables : `month` « 11/2026 », `targetDate`, `daysLeft`, `state`, `resultCount`).
- Après une clôture automatique réussie (étape 1) → avis `PAYROLL_PERIOD_AUTO_CLOSED` (variables `month`, `closedAt`).
- Idempotence : table `payroll_period_notifications` (pays_id, period_year, period_month, kind NVARCHAR(40), sent_on DATE) avec index unique ; un rappel n'est envoyé qu'une fois par (mois, type, jour).
- Envoi : `POST {hr}/api/hr/internal/notifications` (client existant du même genre que `HrAdvanceClient`) avec `eventCode`, `paysId`, `entityId` = id de la ligne `payroll_period_closures` (créée si absente), `templateVars`. Échec → log WARN, la ligne d'idempotence n'est **pas** écrite (nouvel essai le lendemain s'il y a lieu).
- RH :
  - `InternalSalaryAdvanceController.notify` accepte aussi les codes `PAYROLL_PERIOD_*` / `PAYROLL_CLOSING_*` avec un nouveau `NotificationEntityType.PAYROLL_PERIOD` ;
  - migration db-rh : types d'événement + règles globales (pays NULL) in-app + e-mail, destinataires `PERMISSION` = `PAYROLL_CLOSE_PERIOD` ; gabarits FR :
    - rappel : titre « Clôture de paie {{month}} : {{daysLabel}} », corps « La paie de {{month}} doit être clôturée le {{targetDate}}. {{resultCount}} salarié(s) calculé(s). » (`daysLabel` = « dans 5 jours », « dans 2 jours », « aujourd'hui », calculé par la Paie) ;
    - avis : « Paie {{month}} clôturée automatiquement » / « La paie de {{month}} a été clôturée automatiquement le {{closedAt}}. »
  - L'e-mail part seulement si `mail.enabled=true` côté RH (sinon journalisé).

## 4. D — Lien P&L

- Payroll interne : `GET /api/payroll/internal/period-closure?paysId=&year=&month=` (clé interne) → `{ paysId, year, month, closed, closedAt, closedAuto }`.
- Facturation : `PayrollClosureClient` (même modèle que `PayslipGrossClient`, ne lève jamais). Dans `PlPeriodService.closeAndSnapshot`, juste après `requirePayslipsImported`, `requirePayrollClosed(period)` si `app.pl.require-payroll-closure` (défaut **true**, variable `PL_REQUIRE_PAYROLL_CLOSURE`) :
  - injoignable → `BusinessRuleException("RG_PERIOD_CLOSE", "Clôture impossible pour %02d/%d : le service Paie est injoignable, l'état de clôture de la paie du mois ne peut pas être lu. Réessayez plus tard.")` ;
  - non clôturée → `"Clôture impossible pour %02d/%d : la paie de ce mois n'est pas clôturée. Clôturez-la dans Paie › Clôture de paie, puis relancez la clôture du P&L."`
- Pas de changement front facturation (le message d'erreur de clôture est déjà affiché tel quel) — à vérifier.

## 5. E — Correctif de périmètre

`PayrollLeaveSettingsController.view`, `savePeriod`, `saveRule` : `scope.requireInScope(paysId)` en première ligne, comme `saveClosing`.

## 6. Données (migrations)

- db-payroll **V47** : `payroll_period_settings.input_deadline_day` (+CHECK 1–31) ; table `payroll_period_notifications` (+ index unique, + déclencheur d'audit).
- db-rh **V168** : permission `PAYROLL_BYPASS_INPUT_DEADLINE` attribuée aux rôles qui ont `PAYROLL_SUPER_ADMIN` ; types d'événement, règles et destinataires des 2 notifications (rejouable, avec contrôles d'existence ; suivre le modèle de V128).
- Catalogues : `PAYROLL_BYPASS_INPUT_DEADLINE` dans `PermissionCatalog` Paie et RH (+ libellé).

## 7. Tests

- Unitaires : mois de paie d'une date (période civile, décalée, bornes), verrou (CLOSED > DEADLINE_PASSED, bornes du jour), dérogation ; endpoint interne (clé absente/fausse → 403, plage > 400 j → 400) ; gardes primes/avances ; checklist (chaque contrôle, source injoignable → UNKNOWN) ; rappels (jours 5/2/0, idempotence, échec d'envoi non marqué) ; client RH fail-open ; gardes RH (VALIDE gardé, EN_ATTENTE non, bulk partiel, dérogation, CLOSED non dérogeable) ; facturation `requirePayrollClosed` (désactivé, injoignable, non clôturé, clôturé).
- Bout en bout local (conteneurs de dev reconstruits) : date limite, refus RH d'une validation de congé dans un mois verrouillé, dérogation, prime refusée, liste de contrôle, rappel créé dans les notifications RH, clôture P&L refusée puis acceptée.

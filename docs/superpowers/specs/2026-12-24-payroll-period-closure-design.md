# Clôture mensuelle de la paie — conception (étape 1)

Date : 2026-12-24 · Statut : validée en discussion, à relire
Branches prévues : `feature/payroll-period-closure` (payroll-service, payroll-frontend, daf360-sql, daf360-rh-service si besoin pour les permissions, daf360-shell si le menu y est défini). Local uniquement jusqu'à demande de push.

## 1. Objectif

Aujourd'hui la Paie n'a aucune notion de mois clôturé : `payroll_results` n'a ni statut ni verrou et un mois passé peut être recalculé à tout moment, ce qui modifie des montants déjà versés, déclarés ou repris dans le P&L. La « période de paie » existante (`payroll_period_settings`, ex. 21 → 20) ne fixe que les bornes des éléments variables, elle ne verrouille rien.

L'étape 1 ajoute :

- par pays, une **date de clôture objectif** de chaque mois (règle « jour J » + date propre au mois) ;
- un **statut mensuel** OUVERT / CLÔTURÉ, clôture **manuelle** par un gestionnaire ;
- une **clôture automatique** facultative N jours après la date objectif ;
- un **verrou** : un mois clôturé ne peut plus être calculé ;
- une **réouverture** avec motif obligatoire et historique.

Décisions prises :

| Sujet | Décision |
|---|---|
| Rôle de la date | Objectif affiché + alerte ; la clôture est manuelle |
| Automatisme | Clôture auto après un délai configurable par pays (vide = désactivée) |
| Mois jamais calculé à l'échéance auto | Pas de clôture auto ; état « En retard — paie non calculée » |
| Ce que bloque un mois clôturé | Uniquement le calcul de paie (`/run`) ; l'aperçu reste permis |
| Permissions | `PAYROLL_CLOSE_PERIOD` (clôturer + régler) et `PAYROLL_REOPEN_PERIOD` (rouvrir, motif obligatoire), sans double validation |
| Stockage | Règle sur `payroll_period_settings` + état dans une nouvelle table mensuelle (approche 1) |

Le calcul (`POST /api/payroll/run`) lit les éléments variables en direct dans RH (`HrPayrollInputsClient`) et Timesheet (`TimesheetHoursClient`) : bloquer le calcul suffit à figer les résultats d'un mois clôturé, même si une absence est modifiée ensuite dans RH.

## 2. Données (migration `daf360-sql`, db-payroll)

### 2.1 `payroll_period_settings` (existante, une ligne par pays)

| Colonne ajoutée | Type | Règle |
|---|---|---|
| `closing_day` | TINYINT NULL | 1–31 (CHECK). Vide = pas de date objectif. Ramené au dernier jour des mois plus courts. |
| `auto_close_delay_days` | SMALLINT NULL | 0–60 (CHECK). Vide = pas de clôture automatique. |

Un pays sans ligne n'a ni date objectif ni clôture automatique (la période reste le mois civil, comme aujourd'hui).

### 2.2 `payroll_period_closures` (nouvelle)

Une ligne par pays et mois, créée à la demande ; mois sans ligne = OUVERT, sans date propre.

| Colonne | Type | Règle |
|---|---|---|
| `id` | BIGINT IDENTITY PK | |
| `pays_id` | BIGINT NOT NULL | |
| `period_year` | INT NOT NULL | |
| `period_month` | TINYINT NOT NULL | 1–12 (CHECK) |
| `closing_date_override` | DATE NULL | Remplace la règle du pays pour ce mois |
| `status` | NVARCHAR(10) NOT NULL DEFAULT 'OPEN' | CHECK IN ('OPEN','CLOSED') |
| `closed_at` | DATETIMEOFFSET NULL | |
| `closed_by` | BIGINT NULL | NULL si clôture automatique |
| `closed_auto` | BIT NOT NULL DEFAULT 0 | |
| `auto_close_suspended` | BIT NOT NULL DEFAULT 0 | Passe à 1 à la réouverture, revient à 0 à la clôture manuelle suivante |
| `updated_at` | DATETIMEOFFSET NOT NULL | |

Index unique (`pays_id`, `period_year`, `period_month`).

### 2.3 `payroll_period_closure_events` (nouvelle, ajout seul)

| Colonne | Type |
|---|---|
| `id` | BIGINT IDENTITY PK |
| `closure_id` | BIGINT NOT NULL FK → `payroll_period_closures.id` |
| `event_type` | NVARCHAR(20) CHECK IN ('CLOSED','AUTO_CLOSED','REOPENED','DATE_CHANGED') |
| `reason` | NVARCHAR(500) NULL (obligatoire pour REOPENED, contrôlé par le service) |
| `old_date`, `new_date` | DATE NULL (pour DATE_CHANGED) |
| `actor_id` | BIGINT NULL (NULL pour AUTO_CLOSED) |
| `created_at` | DATETIMEOFFSET NOT NULL |

Les deux nouvelles tables reçoivent les déclencheurs du journal d'audit générique, comme les autres tables Paie.

### 2.4 Permissions

Ajout de `PAYROLL_CLOSE_PERIOD` et `PAYROLL_REOPEN_PERIOD` au `PermissionCatalog` de la Paie et au catalogue des permissions RH (script `daf360-sql`, db-hr), attribuées par défaut au rôle qui porte `PAYROLL_SUPER_ADMIN`.

## 3. Règles métier

1. **Date objectif** du mois M d'un pays = `closing_date_override` si renseignée, sinon `closing_day` du pays dans le mois M (ramené au dernier jour du mois), sinon aucune.
2. **Date de clôture automatique prévue** = date objectif + `auto_close_delay_days` ; la clôture a lieu au passage de la tâche du lendemain (objectif 25/11, délai 5 → nuit du 30/11 au 01/12). Aucune si date objectif ou délai absent, ou si le mois est suspendu.
3. **Clôture manuelle** (`PAYROLL_CLOSE_PERIOD`) : refusée pour un mois futur (postérieur au mois courant) et pour un mois déjà clôturé. S'il n'existe aucun `payroll_results` pour le pays et le mois, la requête doit porter `confirmNoResults = true`, sinon 400. Effet : `status = CLOSED`, `closed_at`, `closed_by`, `closed_auto = 0`, `auto_close_suspended = 0`, événement CLOSED.
4. **Verrou** : `PayrollOrchestrator.run` refuse (409) tout calcul dont le pays et le mois sont clôturés — message « Le mois MM/AAAA est clôturé — rouvrez-le pour recalculer. ». Placé dans l'orchestrateur pour couvrir tous les appelants. `dryRun` (aperçu, rien d'écrit) reste permis.
5. **Réouverture** (`PAYROLL_REOPEN_PERIOD`) : mois clôturé seulement ; motif obligatoire, 10 à 500 caractères après suppression des espaces de début et de fin. Effet : `status = OPEN`, champs de clôture remis à NULL / 0, `auto_close_suspended = 1`, événement REOPENED avec le motif.
6. **Suspension** : un mois rouvert n'est jamais reclôturé automatiquement ; seule une clôture manuelle le referme (et remet la suspension à 0).
7. **Clôture automatique** d'un mois OUVERT si toutes ces conditions sont vraies : date objectif présente ; délai du pays présent ; date du jour (fuseau de la tâche) > date objectif + délai ; `auto_close_suspended = 0` ; au moins un `payroll_results` pour le pays et le mois. Effet : `status = CLOSED`, `closed_at`, `closed_by = NULL`, `closed_auto = 1`, événement AUTO_CLOSED. Sinon rien n'est écrit.
8. **Changement de date propre au mois** (`PAYROLL_CLOSE_PERIOD`) : mois OUVERT seulement ; `null` revient à la règle du pays ; événement DATE_CHANGED avec ancienne et nouvelle date effectives.
9. **État calculé** renvoyé à l'écran (non stocké), dans cet ordre :
   - `CLOSED` si clôturé ;
   - `OVERDUE_NOT_CALCULATED` si date objectif dépassée et aucun résultat ;
   - `OVERDUE` si date objectif dépassée ;
   - `DUE_SOON` si date objectif dans 3 jours ou moins ;
   - `OPEN` sinon (y compris sans date objectif).

## 4. API (payroll-service, module `modules/periodclosure`)

| Méthode | Route | Permission |
|---|---|---|
| GET | `/api/payroll/period-closures?paysId={id}&year={yyyy}` | `VIEW_RESULTS`, `RUN_ENGINE`, `PAYROLL_CLOSE_PERIOD` ou `PAYROLL_REOPEN_PERIOD` |
| POST | `/api/payroll/period-closures/{paysId}/{year}/{month}/close` corps `{ "confirmNoResults": bool }` | `PAYROLL_CLOSE_PERIOD` |
| POST | `/api/payroll/period-closures/{paysId}/{year}/{month}/reopen` corps `{ "reason": string }` | `PAYROLL_REOPEN_PERIOD` |
| PUT | `/api/payroll/period-closures/{paysId}/{year}/{month}/closing-date` corps `{ "date": "yyyy-MM-dd" \| null }` | `PAYROLL_CLOSE_PERIOD` |
| GET | `/api/payroll/period-closures/{paysId}/{year}/{month}/events` | comme le GET de liste |

Le GET de liste renvoie 12 éléments (janvier à décembre) : `month`, `targetDate`, `targetDateSource` (`OVERRIDE` / `RULE` / `NONE`), `autoCloseDate`, `status`, `state`, `closedAt`, `closedBy`, `closedByName` (résolu comme ailleurs dans la Paie), `closedAuto`, `autoCloseSuspended`, `resultCount`.

Les champs `closingDay` et `autoCloseDelayDays` sont ajoutés au DTO des réglages « Absences et période de paie » (`PayrollLeaveSettingsService`) et enregistrés par `PUT /api/payroll/admin/leave-settings/{paysId}/closing` (permission `PAYROLL_CLOSE_PERIOD`, qui donne aussi la lecture des réglages), avec les mêmes contrôles que les CHECK. Un délai sans jour de clôture est refusé (400) : il n'aurait aucune date de départ.

Le scope pays suit les règles déjà appliquées par les contrôleurs Paie (un utilisateur ne voit et n'agit que sur les pays autorisés).

## 5. Tâche planifiée

- `PeriodAutoCloseJob`, `@Scheduled(cron = "${app.period-closure.cron:0 0 1 * * *}", zone = "${app.period-closure.zone:Africa/Tunis}")`, désactivable via `app.period-closure.auto-enabled` (true par défaut).
- Pour chaque pays dont `auto_close_delay_days` est renseigné : examine les 12 derniers mois jusqu'au mois courant inclus (un mois futur n'est jamais clôturé) et applique la règle 7.
- Écriture par `UPDATE … SET status='CLOSED' … WHERE id = ? AND status = 'OPEN'` (ou création de ligne si absente, sous l'index unique) : relancer la tâche ne clôture jamais deux fois et ne crée pas de doublon d'événement.
- Horloge (`java.time.Clock`) injectée pour les tests.
- Une erreur sur un pays est journalisée et n'arrête pas les autres.

## 6. Écrans (payroll-frontend)

1. **Administration › Absences et période de paie** (`leave-settings-admin.component`) : bloc « Clôture mensuelle » avec *Jour de clôture* (1–31, vide permis) et *Clôture automatique après N jours* (0–60, vide = désactivée), et une phrase d'exemple calculée en direct pour le mois courant.
2. **Nouvelle page Paie › Clôture de paie** : sélecteurs pays et année ; tableau des 12 mois — Mois · Date objectif (modifiable si ouvert, indique « règle » ou « propre au mois ») · Clôture auto prévue · État (badge) · Clôturé par / le (« automatiquement » si auto) · Actions : **Clôturer** (confirmation ; avertissement et case à cocher si aucun résultat), **Rouvrir** (fenêtre avec motif obligatoire), **Historique** (liste des événements). Boutons affichés selon les permissions.
3. **Résultats / Calcul de paie** (`engine-results`) : si le mois choisi est clôturé, bandeau « Mois clôturé le … par … » et bouton **Calculer la paie** désactivé ; un 409 de l'API affiche son message.
4. Route, entrée de menu et traductions FR/EN pour la nouvelle page (manifeste de menu là où il est défini).

## 7. Erreurs

| Code | Cas |
|---|---|
| 409 | Calcul d'un mois clôturé ; clôture d'un mois déjà clôturé ; réouverture d'un mois ouvert |
| 400 | Mois futur ; motif absent ou hors 10–500 caractères ; changement de date sur mois clôturé ; `confirmNoResults` manquant sans résultat ; `closingDay` ou délai hors limites ; mois hors 1–12 |
| 403 | Permission manquante ou pays non autorisé |

Messages en français, affichables tels quels.

## 8. Tests

Backend (JUnit + Mockito, style des tests existants) :
- résolution de la date objectif : règle, 31 → 30/28/29, date propre au mois, aucune ;
- règle 7 : chaque condition fausse seule empêche la clôture ; toutes vraies la déclenchent ;
- clôture / réouverture / suspension / reclôture manuelle remet la suspension à 0 ;
- `confirmNoResults` exigé sans résultat ; mois futur refusé ; motif court refusé ;
- orchestrateur : `run` refusé (409) sur mois clôturé, `dryRun` permis ;
- tâche : idempotente (deux passages = une clôture, un événement) ; une erreur pays n'arrête pas les autres ;
- sécurité des routes (403 sans permission).

Frontend : tests de composant de la page Clôture (états, badges, boutons selon permissions, motif obligatoire).

Bout en bout local : régler 25 / 5 jours ; clôturer octobre, calcul refusé ; rouvrir, calcul permis ; tâche avec horloge fixée : ne reclôture pas le mois suspendu, ignore un mois sans résultat, clôture un mois calculé échu ; vérification visuelle dans le navigateur.

## 9. Hors périmètre (étapes suivantes)

- Étape 2 : date limite de saisie des éléments variables (absences RH, avances, primes), bascule ou dérogation ; liste de contrôle avant clôture.
- Étape 3 : rappels e-mail J-5 / J-2 / J ; exigence « paie clôturée » pour la clôture P&L.
- Verrou de l'import des bulletins, des avances et de la configuration employé (option écartée pour l'étape 1).

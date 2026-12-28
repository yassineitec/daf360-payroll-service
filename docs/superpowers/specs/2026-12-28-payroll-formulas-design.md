# Formules de calcul du simulateur de paie — design

Date : 2026-12-28 · Dépôts : daf360-payroll-service, daf360-payroll-frontend, daf360-sql · Statut : à relire

## 1. Objectif

Une page d'administration montre, pour un jeu de paramètres (pays + version), les formules qui
produisent le **Brut mensuel**, la **Base imposable**, le **Net** et le **Coût chargé** du simulateur,
ainsi que le **Salaire de base**. Chaque terme renvoie à la configuration qui l'alimente. Les quatre
formules d'assemblage sont modifiables, avec validation et aperçu avant/après obligatoire.

Les formules par défaut reproduisent exactement le calcul actuel : sans modification, aucun résultat
ne change.

## 2. Périmètre

- Moteur concerné : `PayrollSimulatorService` (moteur « ancien modèle »). Il sert le Simulateur
  manuel, la Configuration de paie d'un employé (calculer le net / le brut) et les cohortes.
- Hors périmètre : « Calcul de paie / Résultats de paie » (`PayrollOrchestrator`), les bulletins
  importés, le grossissement du ticket restaurant (net garanti) et la règle Sage, qui gardent leur
  logique interne. Le calcul de l'IRPP (barème, abattement, déductions, arrondis) et des
  cotisations reste celui d'aujourd'hui ; seul l'assemblage devient configurable.
  Limite connue : l'équilibrage des tickets restaurant sur le net contractuel (règle Sage,
  balanceToContractNet) et le solveur NET → BRUT en mode EXACT avec tickets travaillent sur le net
  du moteur ; une formule NET personnalisée est appliquée après eux.

## 3. Correction par rapport à la présentation orale

Dans le code, la base imposable part du **salaire de base saisi**, pas du brut du bulletin : les
gains soumis aux cotisations n'y entrent que s'ils sont imposables (via `GAINS_IMPOSABLES`). De même
le coût chargé part du salaire de base. Les défauts ci-dessous suivent le code.

## 4. Variables

Calculées par le moteur à partir de la configuration, en valeurs finales du mois (ticket restaurant
compris), arrondies à 3 décimales.

| Variable | Définition (code actuel) |
|---|---|
| `SALAIRE_BASE` | brut saisi (BRUT → NET) ou trouvé par le solveur (NET → BRUT) |
| `GAINS_SOUMIS_COTIS` | Σ rubriques CREDIT soumises aux cotisations (PR PRES, PR TRANS, primes…) |
| `GAINS_IMPOSABLES` | Σ rubriques CREDIT soumises à l'IRPP |
| `GAINS_NON_IMPOSABLES` | Σ rubriques CREDIT non soumises à l'IRPP |
| `GAINS_PAYES_EMPLOYEUR` | Σ rubriques CREDIT sans part salarié ni employeur configurée |
| `AVANTAGES_IMPOSABLES` / `AVANTAGES_NON_IMPOSABLES` | avantages du catalogue sélectionnés |
| `RETENUES` | Σ rubriques DEBIT + retenue des tickets restaurant |
| `PART_SAL_RUBRIQUES` / `PART_PAT_RUBRIQUES` | parts salarié / employeur configurées sur les rubriques CREDIT |
| `COTIS_SAL` | cotisations salariales ordinaires (CNSS…) sur salaire de base + gains soumis |
| `COTIS_PAT` | cotisations patronales (CNSS, AT, CSS employeur, CNSS sur l'excédent TR) |
| `TR_BRUT` | brut ajouté par le grossissement des tickets restaurant |
| `TR_IMPOSABLE` | part de ce brut ajoutée à la base imposable |
| `IRPP` | IRPP du mois (barème annualisé, abattement, déductions familiales) |
| `CSS` | contributions sur la base 2 (CSS) côté salarié |
| `REGUL_TR` | régularisation annuelle de la CNSS TR retenue ce mois (0 sinon) |

## 5. Formules

| Code | Défaut |
|---|---|
| `BRUT_MENSUEL` | `SALAIRE_BASE + GAINS_SOUMIS_COTIS + TR_BRUT` |
| `BASE_IMPOSABLE` | `SALAIRE_BASE - COTIS_SAL + AVANTAGES_IMPOSABLES + GAINS_IMPOSABLES + TR_IMPOSABLE` |
| `NET` | `BASE_IMPOSABLE - IRPP - CSS + AVANTAGES_NON_IMPOSABLES + GAINS_NON_IMPOSABLES - RETENUES - PART_SAL_RUBRIQUES - REGUL_TR` |
| `COUT_CHARGE` | `SALAIRE_BASE + TR_BRUT + GAINS_PAYES_EMPLOYEUR + COTIS_PAT + PART_PAT_RUBRIQUES` |

**Salaire de base** : grandeur d'entrée ou inconnue du solveur ; sa formule affichée est l'inverse de
`BRUT_MENSUEL` avec les défauts (`BRUT_MENSUEL - GAINS_SOUMIS_COTIS - TR_BRUT`). Elle n'est pas
modifiable séparément ; si `BRUT_MENSUEL` est personnalisé, l'écran affiche « Salaire de base =
inconnue résolue par le moteur » et le résultat garde la valeur réelle de `SALAIRE_BASE`.

**Ordre d'évaluation dans `topDown`** :
1. briques salaire : rubriques, cotisations, avantages ;
2. `BASE_IMPOSABLE` évaluée pour la part salaire (`TR_IMPOSABLE = 0`), puis IRPP et CSS sur cette base ;
3. grossissement des tickets restaurant (logique interne inchangée) : il part de cette base,
   et fixe `TR_BRUT`, `TR_IMPOSABLE`, l'IRPP et la CSS finaux ;
4. `BASE_IMPOSABLE` réévaluée avec `TR_IMPOSABLE`, puis `BRUT_MENSUEL`, `NET`, `COUT_CHARGE` avec les valeurs finales.

Avec les défauts, ces étapes donnent les mêmes montants que le code actuel (la démonstration de
l'égalité pour le net avec ticket restaurant en mode MONTHLY est dans le plan : les termes de
CNSS sur l'excédent s'annulent).

Les champs du résultat existants sont alimentés par les formules : `gross` = `BRUT_MENSUEL`,
`taxableBase` / `netTaxable` = `BASE_IMPOSABLE`, `netInHand` = `NET`, `loadedCost` = `COUT_CHARGE`.
`baseGross()` renvoie `SALAIRE_BASE`. Le solveur NET → BRUT n'est pas modifié : il appelle `topDown`.

## 6. Règles de validation

Refus à l'enregistrement si :
- variable inconnue (seules celles du §4 et les formules précédentes dans l'ordre §5 sont permises :
  `BASE_IMPOSABLE` ne peut pas utiliser `NET`, etc.) ;
- expression invalide (syntaxe exp4j, parenthèses) ;
- résultat non fini (division par zéro) sur le cas de contrôle (brut 1 000, célibataire, CDI) ;
- longueur > 500 caractères.

Une formule invalide trouvée en base au moment du calcul fait échouer la simulation avec un message
nommant la formule ; le moteur ne remplace jamais silencieusement par le défaut.

## 7. Données

Script `daf360-sql/db-payroll/migration/V49__payroll_formulas.sql` (dernier numéro sur master au 28/12 : V48 ; à revérifier avant commit) :

```sql
CREATE TABLE dbo.payroll_formulas (
  id                BIGINT IDENTITY PRIMARY KEY,
  parameter_set_id  BIGINT NOT NULL REFERENCES dbo.parameter_sets(id),
  code              VARCHAR(40) NOT NULL,   -- BRUT_MENSUEL | BASE_IMPOSABLE | NET | COUT_CHARGE
  expression        NVARCHAR(500) NOT NULL,
  updated_by        BIGINT NULL,
  updated_at        DATETIMEOFFSET NOT NULL DEFAULT SYSDATETIMEOFFSET(),
  CONSTRAINT UX_payroll_formulas UNIQUE (parameter_set_id, code)
);
```

Ligne absente = défaut. Un nouveau jeu est créé à partir de ce que l'écran envoie (`CreateParameterSetRequest` porte déjà taux, avantages, rubriques) : la requête gagne un champ optionnel `formulas`, et l'écran y met les formules personnalisées du jeu copié, comme il le fait pour les rubriques.

## 8. API (payroll-service)

Droits identiques aux autres paramètres : lecture `VIEW_PARAMSET` ou `APPROVE_PARAMSET` ; modification et
aperçu `APPROVE_PARAMSET` ou `APPROVE_PARAMSET_FAST_TRACK`. Chaque modification est inscrite dans
l'historique du jeu (`ConfigHistoryService`, action `UPDATE_FORMULAS`, avant/après par formule).

**Décision 2026-12-28 (option A)** : comme les taux, avantages et rubriques (décision métier du
2026-11-10), les formules se modifient quel que soit le statut du jeu ; un jeu ACTIF modifié
s'applique aux prochains calculs. Garde-fous : validation, aperçu obligatoire, historique, retour au défaut.

- `GET /api/payroll/parameter-sets/{id}/formulas` → formules effectives, défauts, indicateur
  « personnalisée », liste des variables (code, libellé FR/EN, définition, élément de configuration lié).
- `PUT /api/payroll/parameter-sets/{id}/formulas` → `[{code, expression|null}]` ; `null` = retour au
  défaut. Refus (422) si la validation échoue, avec le détail par formule.
- `POST /api/payroll/parameter-sets/{id}/formulas/preview` → formules proposées + cas
  (`gross|net`, sens, contrat, marié, enfants) ; renvoie pour chaque cas les variables et les quatre
  résultats avant (formules enregistrées) / après (proposées). N'enregistre rien.

## 9. Écran (payroll-frontend)

Nouvel onglet « Formules de calcul » dans Paramètres de paie (module `parameter-sets`), pour le jeu
sélectionné :
- formules affichées avec leurs variables en puces ; clic sur une puce → définition et lien vers
  l'onglet de configuration correspondant (cotisations, rubriques, barème IRPP, avantages) ;
- tout statut : éditeur par formule (un bandeau rappelle qu'un jeu ACTIF modifié s'applique aux prochains calculs), puces cliquables pour insérer une variable, validation en direct
  (variable inconnue, parenthèses), bouton « Revenir au défaut » ;
- aperçu : cas de référence Tunisie (brut 462 célibataire CDI ; brut 15 278,572 marié 2 enfants
  CDI) + un cas libre ; tableau avant / après / écart par variable et par résultat ;
- « Enregistrer » actif seulement si la validation passe et que l'aperçu a été lancé après la
  dernière modification.
Libellés FR/EN/AR dans les fichiers i18n existants.

## 10. Tests

- Non-régression : toute la suite `PayrollSimulatorService*Test`, `TopologicalEvaluatorTest`,
  `EmployeePayrollConfigServiceTest` passe sans modification avec les défauts (dont gross 462 →
  net 415,4005 / coût 543,1734 sur le jeu de référence).
- Nouveaux tests unitaires : validation (variable inconnue, référence en avant, syntaxe, division par
  zéro) ; formule NET personnalisée (ex. `… - 10`) → net diminué de 10 en BRUT → NET ; solveur
  NET → BRUT avec cette formule → brut plus élevé, net visé atteint ; formule invalide en base →
  erreur explicite ; copie de jeu → formules copiées.
- Service : CRUD, validation refusée (422), entrée d'historique, copie à la création d'un jeu.
- Vérification locale dans le navigateur (shell 4200) : affichage, modification,
  aperçu, retour au défaut.

## 11. Livraison

Worktrees : `C:/Temp/pay-formulas` (service), front et sql à créer depuis origin/main, branche
`feature/payroll-formulas`. Base locale seulement ; rien n'est poussé sans demande. Aucune
modification de configuration de paie existante (taux, rubriques) : seule la nouvelle table est
ajoutée.

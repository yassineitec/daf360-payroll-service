# Clôture mensuelle de la paie — plan d'implémentation (étape 1)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Par pays, une date de clôture objectif par mois, une clôture manuelle (et automatique facultative après un délai) qui interdit le recalcul de la paie du mois, et une réouverture avec motif.

**Architecture:** La règle (jour de clôture, délai auto) s'ajoute à `payroll_period_settings` ; l'état mensuel vit dans `payroll_period_closures` (+ historique `payroll_period_closure_events`). Un module backend `modules/periodclosure` porte la logique pure (`ClosureCalendar`), le service, le contrôleur et la tâche de nuit ; `PayrollOrchestrator.run` appelle le service pour refuser un mois clôturé. Le front ajoute une carte dans « Absences et période de paie », une page « Clôture de paie » et bloque les deux formulaires « Calculer la paie ».

**Tech Stack:** Spring Boot 4 / Java 21 / JPA (SQL Server), JUnit 5 + Mockito + AssertJ ; Angular 20 standalone + signals, lib `@khalilrebhiitec/daf360`, ngx-translate, vitest ; scripts SQL dans `daf360-sql` (apply.ps1).

**Spec:** `docs/superpowers/specs/2026-12-24-payroll-period-closure-design.md` (commit 74d7fb5).

## Règles de travail (obligatoires)

- Tout en **local**. **Jamais de push**. Pas de `git stash` nu (prendre un commit temporaire si besoin).
- `git add` avec des chemins explicites uniquement. Chaque message de commit finit par :
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`
- Base de données **locale** uniquement (conteneur `timesheet-sqlserver`). Aucune écriture sur .233 ou la prod. Ne jamais afficher un mot de passe (variables d'environnement, `.env`, sorties `env`).
- Ne jamais lancer `ng build` dans un checkout servi (`OneDrive/Documents/projects/daf360-payroll-frontend`) ; dans le worktree `C:/Temp/payf-close` c'est permis.

## Worktrees et branches

| Repo | Worktree | Branche | Base |
|---|---|---|---|
| daf360-payroll-service | `C:/Temp/pay-close` (existe) | `feature/payroll-period-closure` | `origin/main` |
| daf360-sql | `C:/Temp/sql-close` | `feature/payroll-period-closure` | `origin/master` |
| daf360-rh-service | `C:/Temp/rh-close` | `feature/payroll-period-closure` | `origin/main` |
| daf360-payroll-frontend | `C:/Temp/payf-close` | `feature/payroll-period-closure` | `origin/main` |

## Structure des fichiers

**daf360-sql**
- Create `db-payroll/migration/V46__payroll_period_closure.sql` — colonnes + 2 tables + déclencheurs d'audit.
- Create `db-rh/migration/V167__payroll_period_closure_permissions.sql` — attribution des 2 permissions.

**daf360-rh-service**
- Modify `src/main/java/com/daf360/rh/common/PermissionCatalog.java` — 2 constantes + groupe « Module Payroll ».
- Modify `src/main/java/com/daf360/rh/common/PermissionDescriptions.java` — 2 libellés.

**daf360-payroll-service** (`src/main/java/com/daf360/payroll/...`)
- Modify `security/PermissionCatalog.java` — 2 constantes.
- Modify `modules/payroll/leavesettings/PayrollPeriodSetting.java` — 2 champs.
- Modify `modules/payroll/leavesettings/PayrollLeaveSettingsService.java` — `saveClosing`, 2 champs dans `SettingsView`.
- Modify `modules/payroll/leavesettings/PayrollLeaveSettingsController.java` — `PUT /{paysId}/closing`.
- Create `modules/periodclosure/PayrollPeriodClosure.java` (entité), `PayrollPeriodClosureEvent.java` (entité), `PayrollPeriodClosureRepository.java`, `PayrollPeriodClosureEventRepository.java`.
- Create `modules/periodclosure/ClosureCalendar.java` — logique pure (dates, état, éligibilité).
- Create `modules/periodclosure/PeriodClosureService.java` — lecture, clôture, réouverture, date, verrou, clôture auto d'un pays.
- Create `modules/periodclosure/PeriodClosureController.java` — API REST.
- Create `modules/periodclosure/PeriodAutoCloseJob.java` — tâche de nuit.
- Create `modules/periodclosure/PeriodClosureConfig.java` — bean `Clock`.
- Modify `modules/payroll/orchestrator/PayrollOrchestrator.java` — verrou dans `run`.
- Modify `src/main/resources/application.yml` — bloc `app.period-closure`.
- Tests dans `src/test/java/com/daf360/payroll/modules/periodclosure/` et `.../leavesettings/`, `.../orchestrator/`.

**daf360-payroll-frontend** (`src/app/...`)
- Modify `core/payroll-api.service.ts` — types + appels.
- Modify `core/payroll-nav.ts` — constantes de permissions + entrée de menu.
- Modify `app.routes.ts` — route `period-closure`.
- Create `modules/period-closure/period-closure.util.ts` (+ `.spec.ts`) — fonctions pures.
- Create `modules/period-closure/period-closure.routes.ts`, `period-closure.component.ts`.
- Create `core/period-closure-lookup.service.ts` — « ce mois est-il clôturé ? » pour les formulaires de calcul.
- Modify `modules/parameter-sets/admin/leave-settings-admin.component.ts` — carte « Clôture mensuelle ».
- Modify `modules/engine-results/engine-results.component.ts` + `.html`, `engine-results-list.component.ts` + `.html` — blocage.
- Modify `public/i18n/fr.json`, `public/i18n/en.json`.

---

### Task 0 : Worktrees

- [ ] **Step 1 : créer les trois worktrees manquants**

```bash
cd /c/Users/ITEC2/OneDrive/Documents/projects/daf360-sql && git fetch -q origin && git worktree add -b feature/payroll-period-closure /c/Temp/sql-close origin/master && git -C /c/Temp/sql-close branch --unset-upstream
cd /c/Users/ITEC2/OneDrive/Documents/projects/daf360-rh-service && git fetch -q origin && git worktree add -b feature/payroll-period-closure /c/Temp/rh-close origin/main && git -C /c/Temp/rh-close branch --unset-upstream
cd /c/Users/ITEC2/OneDrive/Documents/projects/daf360-payroll-frontend && git fetch -q origin && git worktree add -b feature/payroll-period-closure /c/Temp/payf-close origin/main && git -C /c/Temp/payf-close branch --unset-upstream
```

- [ ] **Step 2 : vérifier les numéros de migration libres**

```bash
cd /c/Temp/sql-close && ls db-payroll/migration | sort -V | tail -2 && ls db-rh/migration | sort -V | tail -2
```
Attendu : dernier payroll `V45__…`, dernier rh `V166__…`. Si un numéro plus élevé existe, prendre le suivant et remplacer V46 / V167 partout dans ce plan.

- [ ] **Step 3 : installer les dépendances du front**

```bash
cd /c/Temp/payf-close && npm ci
```
(Le paquet `@khalilrebhiitec/daf360` vient du registre GitHub via `.npmrc` déjà configuré pour l'utilisateur ; ne jamais afficher ce fichier.)

---

### Task 1 : Migration SQL Paie V46

**Files:**
- Create: `C:/Temp/sql-close/db-payroll/migration/V46__payroll_period_closure.sql`

- [ ] **Step 1 : écrire le script**

```sql
/* =============================================================================
   V46 — DAF360_PAYROLL: monthly payroll closing (clôture de paie)
   =============================================================================
   Target: DAF360_PAYROLL   Apply with: apply.ps1 -Db payroll -Only V46
   Re-runnable: yes. Every step checks before it acts.
   Apply BEFORE deploying payroll-service of branch feature/payroll-period-closure.
   Spec: daf360-payroll-service docs/superpowers/specs/2026-12-24-payroll-period-closure-design.md

   1) payroll_period_settings + closing_day (1..31, NULL = no target date)
                              + auto_close_delay_days (0..60, NULL = no auto close)
   2) payroll_period_closures — one row per (country, year, month), created on demand;
      no row = OPEN. A CLOSED month refuses the payroll run (/run).
   3) payroll_period_closure_events — append-only history (CLOSED, AUTO_CLOSED,
      REOPENED with reason, DATE_CHANGED).
   4) Generic audit triggers on both new tables (same template as V32).
   ============================================================================= */

SET NOCOUNT ON;

IF COL_LENGTH('dbo.payroll_period_settings', 'closing_day') IS NULL
BEGIN
    ALTER TABLE dbo.payroll_period_settings ADD closing_day TINYINT NULL;
    PRINT 'V46: added payroll_period_settings.closing_day';
END
GO
IF COL_LENGTH('dbo.payroll_period_settings', 'auto_close_delay_days') IS NULL
BEGIN
    ALTER TABLE dbo.payroll_period_settings ADD auto_close_delay_days SMALLINT NULL;
    PRINT 'V46: added payroll_period_settings.auto_close_delay_days';
END
GO
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_pps_closing_day')
    ALTER TABLE dbo.payroll_period_settings ADD CONSTRAINT CK_pps_closing_day
        CHECK (closing_day IS NULL OR closing_day BETWEEN 1 AND 31);
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_pps_auto_close_delay')
    ALTER TABLE dbo.payroll_period_settings ADD CONSTRAINT CK_pps_auto_close_delay
        CHECK (auto_close_delay_days IS NULL OR auto_close_delay_days BETWEEN 0 AND 60);
GO

IF OBJECT_ID('dbo.payroll_period_closures', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.payroll_period_closures (
        id                    BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payroll_period_closures PRIMARY KEY,
        pays_id               BIGINT            NOT NULL,
        period_year           INT               NOT NULL,
        period_month          TINYINT           NOT NULL,
        closing_date_override DATE              NULL,
        status                NVARCHAR(10)      NOT NULL CONSTRAINT DF_ppc_status DEFAULT (N'OPEN'),
        closed_at             DATETIMEOFFSET(6) NULL,
        closed_by             BIGINT            NULL,
        closed_auto           BIT               NOT NULL CONSTRAINT DF_ppc_closed_auto DEFAULT (0),
        auto_close_suspended  BIT               NOT NULL CONSTRAINT DF_ppc_suspended DEFAULT (0),
        updated_at            DATETIMEOFFSET(6) NOT NULL CONSTRAINT DF_ppc_updated_at DEFAULT (SYSDATETIMEOFFSET()),
        CONSTRAINT UQ_ppc_pays_period UNIQUE (pays_id, period_year, period_month),
        CONSTRAINT CK_ppc_month  CHECK (period_month BETWEEN 1 AND 12),
        CONSTRAINT CK_ppc_status CHECK (status IN (N'OPEN', N'CLOSED'))
    );
    PRINT 'V46: created dbo.payroll_period_closures';
END
ELSE
    PRINT 'V46: dbo.payroll_period_closures already present';
GO

IF OBJECT_ID('dbo.payroll_period_closure_events', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.payroll_period_closure_events (
        id          BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payroll_period_closure_events PRIMARY KEY,
        closure_id  BIGINT            NOT NULL CONSTRAINT FK_ppce_closure
                        REFERENCES dbo.payroll_period_closures (id),
        event_type  NVARCHAR(20)      NOT NULL,
        reason      NVARCHAR(500)     NULL,
        old_date    DATE              NULL,
        new_date    DATE              NULL,
        actor_id    BIGINT            NULL,
        created_at  DATETIMEOFFSET(6) NOT NULL CONSTRAINT DF_ppce_created_at DEFAULT (SYSDATETIMEOFFSET()),
        CONSTRAINT CK_ppce_type CHECK (event_type IN (N'CLOSED', N'AUTO_CLOSED', N'REOPENED', N'DATE_CHANGED'))
    );
    CREATE INDEX IX_ppce_closure ON dbo.payroll_period_closure_events (closure_id, created_at);
    PRINT 'V46: created dbo.payroll_period_closure_events';
END
ELSE
    PRINT 'V46: dbo.payroll_period_closure_events already present';
GO

CREATE OR ALTER TRIGGER [dbo].[trg_audit_payroll_period_closures]
ON [dbo].[payroll_period_closures]
AFTER INSERT, UPDATE, DELETE
AS
BEGIN
    SET NOCOUNT ON;
    DECLARE @actor NVARCHAR(200) = CAST(SESSION_CONTEXT(N'app_user') AS NVARCHAR(200));
    DECLARE @now DATETIME2 = SYSUTCDATETIME();
    ;WITH ins AS (SELECT *, (SELECT i.* FOR JSON PATH, WITHOUT_ARRAY_WRAPPER) AS row_json FROM inserted i),
          del AS (SELECT *, (SELECT d.* FOR JSON PATH, WITHOUT_ARRAY_WRAPPER) AS row_json FROM deleted d)
    INSERT INTO dbo.audit_trail (table_name, pk_json, action, old_value, new_value, changed_by, changed_at)
    SELECT 'payroll_period_closures',
           (SELECT COALESCE(ins.[id], del.[id]) AS [id] FOR JSON PATH, WITHOUT_ARRAY_WRAPPER),
           CASE WHEN del.[id] IS NULL THEN 'I' WHEN ins.[id] IS NULL THEN 'D' ELSE 'U' END,
           del.row_json, ins.row_json, @actor, @now
    FROM ins FULL OUTER JOIN del ON ins.[id] = del.[id];
END;
GO

CREATE OR ALTER TRIGGER [dbo].[trg_audit_payroll_period_closure_events]
ON [dbo].[payroll_period_closure_events]
AFTER INSERT, UPDATE, DELETE
AS
BEGIN
    SET NOCOUNT ON;
    DECLARE @actor NVARCHAR(200) = CAST(SESSION_CONTEXT(N'app_user') AS NVARCHAR(200));
    DECLARE @now DATETIME2 = SYSUTCDATETIME();
    ;WITH ins AS (SELECT *, (SELECT i.* FOR JSON PATH, WITHOUT_ARRAY_WRAPPER) AS row_json FROM inserted i),
          del AS (SELECT *, (SELECT d.* FOR JSON PATH, WITHOUT_ARRAY_WRAPPER) AS row_json FROM deleted d)
    INSERT INTO dbo.audit_trail (table_name, pk_json, action, old_value, new_value, changed_by, changed_at)
    SELECT 'payroll_period_closure_events',
           (SELECT COALESCE(ins.[id], del.[id]) AS [id] FOR JSON PATH, WITHOUT_ARRAY_WRAPPER),
           CASE WHEN del.[id] IS NULL THEN 'I' WHEN ins.[id] IS NULL THEN 'D' ELSE 'U' END,
           del.row_json, ins.row_json, @actor, @now
    FROM ins FULL OUTER JOIN del ON ins.[id] = del.[id];
END;
GO

-- Check
SELECT COL_LENGTH('dbo.payroll_period_settings', 'closing_day') AS closing_day_len,
       COL_LENGTH('dbo.payroll_period_settings', 'auto_close_delay_days') AS delay_len,
       OBJECT_ID('dbo.payroll_period_closures') AS closures_id,
       OBJECT_ID('dbo.payroll_period_closure_events') AS events_id;
GO
```

- [ ] **Step 2 : appliquer en local deux fois (le script doit être relançable)**

Lire `C:/Temp/sql-close/README.md` pour la syntaxe locale exacte d'`apply.ps1` (cible locale par défaut). Puis :
```powershell
cd C:\Temp\sql-close; .\apply.ps1 -Db payroll -Only V46
.\apply.ps1 -Db payroll -Only V46
```
Attendu : 1er passage « added … / created … », 2e passage « already present », dernier SELECT avec 4 valeurs non NULL. Si `apply.ps1` ne cible pas le conteneur local, passer par `docker cp` du fichier dans `timesheet-sqlserver` puis `sqlcmd -d DAF360_PAYROLL -C -I -i <fichier>` (identifiants lus depuis l'environnement du conteneur **sans les afficher**).

- [ ] **Step 3 : commit**

```bash
cd /c/Temp/sql-close && git add db-payroll/migration/V46__payroll_period_closure.sql && git commit -m "feat(payroll): V46 monthly payroll closing — closing rule, closures, events

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2 : Migration SQL RH V167 (permissions)

**Files:**
- Create: `C:/Temp/sql-close/db-rh/migration/V167__payroll_period_closure_permissions.sql`

- [ ] **Step 1 : écrire le script**

```sql
/* =============================================================================
   V167 — PAYROLL_CLOSE_PERIOD / PAYROLL_REOPEN_PERIOD: monthly payroll closing
   =============================================================================
   Target: DAF360_HR        Apply with: apply.ps1 -Db rh -Only V167
   Re-runnable: yes. The grant is inserted only where absent.

   PAYROLL_CLOSE_PERIOD  — close a payroll month, set the closing day / auto-close
                           delay of a country and a month's own closing date.
   PAYROLL_REOPEN_PERIOD — reopen a closed month (reason required, kept in history).
   Two codes on purpose: reopening rewrites a month already paid and declared.

   WHO GETS IT: roles that already hold PAYROLL_SUPER_ADMIN. Other roles are
   granted by hand in Administration › Rôles.
   A RE-LOGIN IS REQUIRED. Permissions are baked into the token at mint time.
   ============================================================================= */

SET NOCOUNT ON;
GO
USE [DAF360_HR];
GO

IF EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_RolePermissions_Permission')
BEGIN
    PRINT 'Dropping legacy CK_RolePermissions_Permission.';
    ALTER TABLE dbo.RolePermissions DROP CONSTRAINT CK_RolePermissions_Permission;
END
GO

INSERT INTO dbo.RolePermissions (role_id, permission)
SELECT DISTINCT rp.role_id, p.code
FROM   dbo.RolePermissions rp
CROSS JOIN (VALUES (N'PAYROLL_CLOSE_PERIOD'), (N'PAYROLL_REOPEN_PERIOD')) p(code)
WHERE  rp.permission = 'PAYROLL_SUPER_ADMIN'
  AND  NOT EXISTS (SELECT 1 FROM dbo.RolePermissions x
                   WHERE x.role_id = rp.role_id AND x.permission = p.code);
PRINT CONCAT('  grants inserted: ', @@ROWCOUNT);
GO

/* ---------------------------------------------------------------- VERIFY */
SELECT rp.role_id, rp.permission
FROM   dbo.RolePermissions rp
WHERE  rp.permission IN ('PAYROLL_CLOSE_PERIOD', 'PAYROLL_REOPEN_PERIOD')
ORDER  BY rp.role_id, rp.permission;
GO
```

- [ ] **Step 2 : appliquer en local deux fois**

```powershell
cd C:\Temp\sql-close; .\apply.ps1 -Db rh -Only V167
.\apply.ps1 -Db rh -Only V167
```
Attendu : 1er passage `grants inserted: N` (N ≥ 2), 2e passage `grants inserted: 0`.

- [ ] **Step 3 : commit**

```bash
cd /c/Temp/sql-close && git add db-rh/migration/V167__payroll_period_closure_permissions.sql && git commit -m "feat(rh): V167 grant PAYROLL_CLOSE_PERIOD / PAYROLL_REOPEN_PERIOD to payroll super-admins

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3 : Catalogue des permissions RH

**Files:**
- Modify: `C:/Temp/rh-close/src/main/java/com/daf360/rh/common/PermissionCatalog.java`
- Modify: `C:/Temp/rh-close/src/main/java/com/daf360/rh/common/PermissionDescriptions.java`

- [ ] **Step 1 : constantes** — juste après la ligne `public static final String PAYROLL_MANAGE_SALARY_ADVANCES = …;` :

```java
    /** Monthly payroll closing (payroll V46): close a month, set the closing calendar. */
    public static final String PAYROLL_CLOSE_PERIOD                = "PAYROLL_CLOSE_PERIOD";
    /** Reopen a closed payroll month — reason required, kept in history. */
    public static final String PAYROLL_REOPEN_PERIOD               = "PAYROLL_REOPEN_PERIOD";
```

- [ ] **Step 2 : groupe « Module Payroll »** — dans `new PermGroup("Module Payroll", List.of(…))`, remplacer la dernière ligne `PAYROLL_MANAGE_SALARY_ADVANCES` par :

```java
            PAYROLL_MANAGE_SALARY_ADVANCES,
            PAYROLL_CLOSE_PERIOD, PAYROLL_REOPEN_PERIOD
```

- [ ] **Step 3 : libellés** — dans `PermissionDescriptions`, après l'entrée `PAYROLL_MANAGE_SALARY_ADVANCES` :

```java
        Map.entry("PAYROLL_CLOSE_PERIOD", new Info("Clôturer la paie du mois", "Clôturer un mois de paie (plus de recalcul ensuite) et régler le calendrier de clôture par pays.")),
        Map.entry("PAYROLL_REOPEN_PERIOD", new Info("Rouvrir un mois de paie clôturé", "Rouvrir un mois clôturé pour le recalculer ; le motif est obligatoire et conservé.")),
```

- [ ] **Step 4 : compiler et lancer les tests du catalogue**

```bash
cd /c/Temp/rh-close && ./mvnw -q -DskipTests compile && ./mvnw -q test -Dtest='*Permission*' -Dsurefire.failIfNoSpecifiedTests=false
```
Attendu : BUILD SUCCESS. (Si `mvnw` échoue sans raison claire, relancer avec `-o` ; voir les « Maven false negatives » connus.)

- [ ] **Step 5 : commit**

```bash
cd /c/Temp/rh-close && git add src/main/java/com/daf360/rh/common/PermissionCatalog.java src/main/java/com/daf360/rh/common/PermissionDescriptions.java && git commit -m "feat(permissions): PAYROLL_CLOSE_PERIOD and PAYROLL_REOPEN_PERIOD

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4 : Entités, dépôts et permissions côté Paie

**Files (racine `C:/Temp/pay-close/src/main/java/com/daf360/payroll/`):**
- Modify: `security/PermissionCatalog.java`
- Modify: `modules/payroll/leavesettings/PayrollPeriodSetting.java`
- Create: `modules/periodclosure/PayrollPeriodClosure.java`
- Create: `modules/periodclosure/PayrollPeriodClosureEvent.java`
- Create: `modules/periodclosure/PayrollPeriodClosureRepository.java`
- Create: `modules/periodclosure/PayrollPeriodClosureEventRepository.java`

- [ ] **Step 1 : permissions** — dans `PermissionCatalog`, après `MANAGE_SALARY_ADVANCES` :

```java
    /** Monthly payroll closing (V46): close a month, set the closing calendar. */
    public static final String CLOSE_PERIOD                = "PAYROLL_CLOSE_PERIOD";
    /** Reopen a closed month — reason required. */
    public static final String REOPEN_PERIOD               = "PAYROLL_REOPEN_PERIOD";
```
et dans `ALL_CODES`, remplacer `MANAGE_SALARY_ADVANCES` (dernier élément) par `MANAGE_SALARY_ADVANCES, CLOSE_PERIOD, REOPEN_PERIOD`.

- [ ] **Step 2 : champs de la règle** — dans `PayrollPeriodSetting`, après `periodEndDay` :

```java
    /** Day of month the payroll should be closed by (V46); null = no target date. */
    @Column(name = "closing_day")
    private Integer closingDay;

    /** Days after the target date before the month closes by itself (V46); null = never. */
    @Column(name = "auto_close_delay_days")
    private Integer autoCloseDelayDays;
```

- [ ] **Step 3 : entité `PayrollPeriodClosure`**

```java
package com.daf360.payroll.modules.periodclosure;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/** [dbo].[payroll_period_closures] (V46) — one payroll month of one country. No row = OPEN. */
@Entity
@Table(name = "payroll_period_closures")
@Getter @Setter
public class PayrollPeriodClosure {

    public static final String OPEN = "OPEN";
    public static final String CLOSED = "CLOSED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    @Column(name = "period_year", nullable = false)
    private Integer periodYear;

    @Column(name = "period_month", nullable = false)
    private Integer periodMonth;

    @Column(name = "closing_date_override")
    private LocalDate closingDateOverride;

    @Column(name = "status", nullable = false, length = 10)
    private String status = OPEN;

    @Column(name = "closed_at")
    private OffsetDateTime closedAt;

    @Column(name = "closed_by")
    private Long closedBy;

    @Column(name = "closed_auto", nullable = false)
    private boolean closedAuto;

    @Column(name = "auto_close_suspended", nullable = false)
    private boolean autoCloseSuspended;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @PrePersist @PreUpdate
    void touch() {
        updatedAt = OffsetDateTime.now();
    }

    public boolean isClosed() {
        return CLOSED.equals(status);
    }
}
```

- [ ] **Step 4 : entité `PayrollPeriodClosureEvent`**

```java
package com.daf360.payroll.modules.periodclosure;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/** [dbo].[payroll_period_closure_events] (V46) — append-only history of one closure row. */
@Entity
@Table(name = "payroll_period_closure_events")
@Getter @Setter
public class PayrollPeriodClosureEvent {

    public static final String CLOSED = "CLOSED";
    public static final String AUTO_CLOSED = "AUTO_CLOSED";
    public static final String REOPENED = "REOPENED";
    public static final String DATE_CHANGED = "DATE_CHANGED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "closure_id", nullable = false)
    private Long closureId;

    @Column(name = "event_type", nullable = false, length = 20)
    private String eventType;

    @Column(name = "reason", length = 500)
    private String reason;

    @Column(name = "old_date")
    private LocalDate oldDate;

    @Column(name = "new_date")
    private LocalDate newDate;

    @Column(name = "actor_id")
    private Long actorId;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @PrePersist
    void stamp() {
        if (createdAt == null) createdAt = OffsetDateTime.now();
    }

    public static PayrollPeriodClosureEvent of(Long closureId, String type, Long actorId) {
        PayrollPeriodClosureEvent e = new PayrollPeriodClosureEvent();
        e.setClosureId(closureId);
        e.setEventType(type);
        e.setActorId(actorId);
        return e;
    }
}
```

- [ ] **Step 5 : dépôts**

```java
package com.daf360.payroll.modules.periodclosure;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface PayrollPeriodClosureRepository extends JpaRepository<PayrollPeriodClosure, Long> {

    Optional<PayrollPeriodClosure> findByPaysIdAndPeriodYearAndPeriodMonth(Long paysId, Integer year, Integer month);

    List<PayrollPeriodClosure> findByPaysIdAndPeriodYear(Long paysId, Integer year);

    /**
     * Automatic close, only if still OPEN: returns 1 when this call closed it, 0 when someone
     * (or a previous run) already did — so a re-run never writes a second AUTO_CLOSED event.
     * A bulk UPDATE skips @PreUpdate: updated_at is set here.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PayrollPeriodClosure c SET c.status = 'CLOSED', c.closedAt = :now, c.closedBy = null, "
         + "c.closedAuto = true, c.updatedAt = :now WHERE c.id = :id AND c.status = 'OPEN'")
    int autoCloseIfOpen(@Param("id") Long id, @Param("now") OffsetDateTime now);
}
```

```java
package com.daf360.payroll.modules.periodclosure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PayrollPeriodClosureEventRepository extends JpaRepository<PayrollPeriodClosureEvent, Long> {

    List<PayrollPeriodClosureEvent> findByClosureIdOrderByCreatedAtDescIdDesc(Long closureId);
}
```

- [ ] **Step 6 : compiler**

```bash
cd /c/Temp/pay-close && ./mvnw -q -DskipTests compile
```
Attendu : BUILD SUCCESS.

- [ ] **Step 7 : commit**

```bash
cd /c/Temp/pay-close && git add src/main/java/com/daf360/payroll/security/PermissionCatalog.java src/main/java/com/daf360/payroll/modules/payroll/leavesettings/PayrollPeriodSetting.java src/main/java/com/daf360/payroll/modules/periodclosure/PayrollPeriodClosure.java src/main/java/com/daf360/payroll/modules/periodclosure/PayrollPeriodClosureEvent.java src/main/java/com/daf360/payroll/modules/periodclosure/PayrollPeriodClosureRepository.java src/main/java/com/daf360/payroll/modules/periodclosure/PayrollPeriodClosureEventRepository.java && git commit -m "feat(period-closure): entities, repositories and permission codes (V46)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5 : Logique pure `ClosureCalendar` (TDD)

**Files:**
- Create: `C:/Temp/pay-close/src/main/java/com/daf360/payroll/modules/periodclosure/ClosureCalendar.java`
- Test: `C:/Temp/pay-close/src/test/java/com/daf360/payroll/modules/periodclosure/ClosureCalendarTest.java`

- [ ] **Step 1 : écrire le test qui échoue**

```java
package com.daf360.payroll.modules.periodclosure;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class ClosureCalendarTest {

    // ── target date ──
    @Test void ruleDayInTheMonth() {
        assertThat(ClosureCalendar.targetDate(25, null, 2026, 11)).isEqualTo(LocalDate.of(2026, 11, 25));
    }
    @Test void ruleDayClampedToShortMonths() {
        assertThat(ClosureCalendar.targetDate(31, null, 2026, 11)).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(ClosureCalendar.targetDate(31, null, 2026, 2)).isEqualTo(LocalDate.of(2026, 2, 28));
        assertThat(ClosureCalendar.targetDate(30, null, 2028, 2)).isEqualTo(LocalDate.of(2028, 2, 29));
    }
    @Test void overrideWinsOverRule() {
        LocalDate own = LocalDate.of(2026, 12, 18);
        assertThat(ClosureCalendar.targetDate(25, own, 2026, 12)).isEqualTo(own);
    }
    @Test void noRuleNoOverrideNoDate() {
        assertThat(ClosureCalendar.targetDate(null, null, 2026, 11)).isNull();
    }
    @Test void sourceOfTheDate() {
        assertThat(ClosureCalendar.targetSource(25, LocalDate.of(2026, 12, 18))).isEqualTo("OVERRIDE");
        assertThat(ClosureCalendar.targetSource(25, null)).isEqualTo("RULE");
        assertThat(ClosureCalendar.targetSource(null, null)).isEqualTo("NONE");
    }

    // ── auto-close date ──
    @Test void autoCloseDateIsTargetPlusDelay() {
        assertThat(ClosureCalendar.autoCloseDate(LocalDate.of(2026, 11, 25), 5, false))
            .isEqualTo(LocalDate.of(2026, 11, 30));
    }
    @Test void noAutoCloseDateWhenMissingOrSuspended() {
        assertThat(ClosureCalendar.autoCloseDate(null, 5, false)).isNull();
        assertThat(ClosureCalendar.autoCloseDate(LocalDate.of(2026, 11, 25), null, false)).isNull();
        assertThat(ClosureCalendar.autoCloseDate(LocalDate.of(2026, 11, 25), 5, true)).isNull();
    }

    // ── state ──
    private static final LocalDate T = LocalDate.of(2026, 11, 25);
    @Test void closedWins() {
        assertThat(ClosureCalendar.state(true, T, 0, T.plusDays(10))).isEqualTo("CLOSED");
    }
    @Test void overdueWithAndWithoutResults() {
        assertThat(ClosureCalendar.state(false, T, 3, T.plusDays(1))).isEqualTo("OVERDUE");
        assertThat(ClosureCalendar.state(false, T, 0, T.plusDays(1))).isEqualTo("OVERDUE_NOT_CALCULATED");
    }
    @Test void dueSoonFromThreeDaysBeforeUpToTheDay() {
        assertThat(ClosureCalendar.state(false, T, 0, T.minusDays(3))).isEqualTo("DUE_SOON");
        assertThat(ClosureCalendar.state(false, T, 0, T)).isEqualTo("DUE_SOON");
        assertThat(ClosureCalendar.state(false, T, 0, T.minusDays(4))).isEqualTo("OPEN");
    }
    @Test void openWithoutTarget() {
        assertThat(ClosureCalendar.state(false, null, 0, T)).isEqualTo("OPEN");
    }

    // ── auto-close eligibility (rule 7) ──
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);

    @Test void eligibleWhenEverythingHolds() {
        assertThat(ClosureCalendar.autoCloseDue(false, T, 5, false, 12, NOV, DEC_1)).isTrue();
    }
    @Test void notEligibleOnTheAutoCloseDayItself() {
        assertThat(ClosureCalendar.autoCloseDue(false, T, 5, false, 12, NOV, LocalDate.of(2026, 11, 30))).isFalse();
    }
    @Test void eachMissingConditionBlocks() {
        assertThat(ClosureCalendar.autoCloseDue(true,  T,    5,    false, 12, NOV, DEC_1)).as("already closed").isFalse();
        assertThat(ClosureCalendar.autoCloseDue(false, null, 5,    false, 12, NOV, DEC_1)).as("no target").isFalse();
        assertThat(ClosureCalendar.autoCloseDue(false, T,    null, false, 12, NOV, DEC_1)).as("no delay").isFalse();
        assertThat(ClosureCalendar.autoCloseDue(false, T,    5,    true,  12, NOV, DEC_1)).as("suspended").isFalse();
        assertThat(ClosureCalendar.autoCloseDue(false, T,    5,    false, 0,  NOV, DEC_1)).as("no results").isFalse();
    }
    @Test void neverAFutureMonth() {
        LocalDate target = LocalDate.of(2027, 1, 2);
        assertThat(ClosureCalendar.autoCloseDue(false, target, 0, false, 5, YearMonth.of(2027, 1), LocalDate.of(2026, 12, 31)))
            .isFalse();
    }
}
```

- [ ] **Step 2 : vérifier l'échec**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest=ClosureCalendarTest
```
Attendu : échec de compilation, `ClosureCalendar` introuvable.

- [ ] **Step 3 : implémenter**

```java
package com.daf360.payroll.modules.periodclosure;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * Pure rules of the monthly payroll closing (spec §3) — no Spring, no repository, so every
 * case is unit-tested on its own.
 */
public final class ClosureCalendar {

    /** A month is « bientôt » this many days before its target date (inclusive). */
    static final int DUE_SOON_DAYS = 3;

    private ClosureCalendar() {}

    /** Rule 1: the month's own date, else the country's day in that month (clamped), else none. */
    public static LocalDate targetDate(Integer closingDay, LocalDate override, int year, int month) {
        if (override != null) return override;
        if (closingDay == null) return null;
        YearMonth ym = YearMonth.of(year, month);
        return ym.atDay(Math.min(closingDay, ym.lengthOfMonth()));
    }

    public static String targetSource(Integer closingDay, LocalDate override) {
        if (override != null) return "OVERRIDE";
        return closingDay != null ? "RULE" : "NONE";
    }

    /** Rule 2: target + delay; none without a target, a delay, or when suspended. */
    public static LocalDate autoCloseDate(LocalDate target, Integer delayDays, boolean suspended) {
        if (target == null || delayDays == null || suspended) return null;
        return target.plusDays(delayDays);
    }

    /** Rule 9: CLOSED, OVERDUE_NOT_CALCULATED, OVERDUE, DUE_SOON, OPEN — first match wins. */
    public static String state(boolean closed, LocalDate target, long resultCount, LocalDate today) {
        if (closed) return "CLOSED";
        if (target != null && today.isAfter(target)) {
            return resultCount == 0 ? "OVERDUE_NOT_CALCULATED" : "OVERDUE";
        }
        if (target != null && !today.isBefore(target.minusDays(DUE_SOON_DAYS))) return "DUE_SOON";
        return "OPEN";
    }

    /** Rule 7: every condition must hold; the close happens the day AFTER target + delay. */
    public static boolean autoCloseDue(boolean closed, LocalDate target, Integer delayDays, boolean suspended,
                                       long resultCount, YearMonth month, LocalDate today) {
        if (closed || target == null || delayDays == null || suspended || resultCount <= 0) return false;
        if (month.isAfter(YearMonth.from(today))) return false;
        return today.isAfter(target.plusDays(delayDays));
    }
}
```

- [ ] **Step 4 : vérifier le succès**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest=ClosureCalendarTest
```
Attendu : tous les tests PASS.

- [ ] **Step 5 : commit**

```bash
cd /c/Temp/pay-close && git add src/main/java/com/daf360/payroll/modules/periodclosure/ClosureCalendar.java src/test/java/com/daf360/payroll/modules/periodclosure/ClosureCalendarTest.java && git commit -m "feat(period-closure): pure closing rules — target date, auto-close date, state, eligibility

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 6 : `PeriodClosureService` + bean `Clock` (TDD)

**Files:**
- Create: `C:/Temp/pay-close/src/main/java/com/daf360/payroll/modules/periodclosure/PeriodClosureConfig.java`
- Create: `C:/Temp/pay-close/src/main/java/com/daf360/payroll/modules/periodclosure/PeriodClosureService.java`
- Test: `C:/Temp/pay-close/src/test/java/com/daf360/payroll/modules/periodclosure/PeriodClosureServiceTest.java`

Le service réutilise `PayrollResultRepository.countEmployeesByMonth(paysId, year)` (lignes `[mois, effectif]`) pour le nombre de résultats, `PayrollPeriodSettingRepository` pour la règle et `UsersRefRepository` pour le nom de l'auteur.

- [ ] **Step 1 : bean `Clock`**

```java
package com.daf360.payroll.modules.periodclosure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/** The clock of the payroll closing: « today » in the payroll's zone, replaceable in tests. */
@Configuration
public class PeriodClosureConfig {

    @Bean
    @ConditionalOnMissingBean(Clock.class)
    public Clock periodClosureClock(@Value("${app.period-closure.zone:Africa/Tunis}") String zone) {
        return Clock.system(ZoneId.of(zone));
    }
}
```

- [ ] **Step 2 : écrire le test qui échoue**

```java
package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import com.daf360.payroll.modules.payroll.repository.PayrollResultRepository;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PeriodClosureServiceTest {

    private static final long PAYS = 179L;
    private final PayrollPeriodClosureRepository closures = mock(PayrollPeriodClosureRepository.class);
    private final PayrollPeriodClosureEventRepository events = mock(PayrollPeriodClosureEventRepository.class);
    private final PayrollPeriodSettingRepository settings = mock(PayrollPeriodSettingRepository.class);
    private final PayrollResultRepository results = mock(PayrollResultRepository.class);
    private final UsersRefRepository users = mock(UsersRefRepository.class);
    /** « Aujourd'hui » = 1er décembre 2026, à Tunis. */
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T09:00:00Z"), ZoneId.of("Africa/Tunis"));
    private PeriodClosureService service;

    @BeforeEach
    void setUp() {
        service = new PeriodClosureService(closures, events, settings, results, users, clock);
        when(closures.save(any())).thenAnswer(inv -> {
            PayrollPeriodClosure c = inv.getArgument(0);
            if (c.getId() == null) c.setId(42L);
            return c;
        });
        when(events.save(any())).thenAnswer(inv -> inv.getArgument(0));
        rule(25, 5);
    }

    private void rule(Integer day, Integer delay) {
        PayrollPeriodSetting s = new PayrollPeriodSetting();
        s.setPaysId(PAYS);
        s.setClosingDay(day);
        s.setAutoCloseDelayDays(delay);
        when(settings.findById(PAYS)).thenReturn(Optional.of(s));
    }

    private void resultsFor(int year, int month, long count) {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{month, count});
        when(results.countEmployeesByMonth(PAYS, year)).thenReturn(rows);
    }

    private PayrollPeriodClosure stored(int month, String status, boolean suspended) {
        PayrollPeriodClosure c = new PayrollPeriodClosure();
        c.setId(7L); c.setPaysId(PAYS); c.setPeriodYear(2026); c.setPeriodMonth(month);
        c.setStatus(status); c.setAutoCloseSuspended(suspended);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, month)).thenReturn(Optional.of(c));
        return c;
    }

    private String lastEventType() {
        ArgumentCaptor<PayrollPeriodClosureEvent> cap = ArgumentCaptor.forClass(PayrollPeriodClosureEvent.class);
        verify(events, atLeastOnce()).save(cap.capture());
        return cap.getValue().getEventType();
    }

    // ── year view ──
    @Test void yearListsTwelveMonthsWithRuleDates() {
        resultsFor(2026, 10, 12);
        var months = service.year(PAYS, 2026);
        assertThat(months).hasSize(12);
        var oct = months.get(9);
        assertThat(oct.targetDate()).isEqualTo(LocalDate.of(2026, 10, 25));
        assertThat(oct.targetDateSource()).isEqualTo("RULE");
        assertThat(oct.autoCloseDate()).isEqualTo(LocalDate.of(2026, 10, 30));
        assertThat(oct.state()).isEqualTo("OVERDUE");
        assertThat(oct.resultCount()).isEqualTo(12);
        assertThat(months.get(8).state()).as("Sept sans résultat").isEqualTo("OVERDUE_NOT_CALCULATED");
    }

    // ── close ──
    @Test void closeCreatesTheRowAndAnEvent() {
        resultsFor(2026, 11, 3);
        var view = service.close(PAYS, 2026, 11, false, 10L);
        assertThat(view.status()).isEqualTo("CLOSED");
        assertThat(view.closedAuto()).isFalse();
        assertThat(lastEventType()).isEqualTo("CLOSED");
    }
    @Test void closeWithoutResultsNeedsConfirmation() {
        when(results.countEmployeesByMonth(PAYS, 2026)).thenReturn(List.of());
        assertThatThrownBy(() -> service.close(PAYS, 2026, 11, false, 10L))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("aucun résultat");
        assertThat(service.close(PAYS, 2026, 11, true, 10L).status()).isEqualTo("CLOSED");
    }
    @Test void closeRefusesAFutureMonth() {
        assertThatThrownBy(() -> service.close(PAYS, 2027, 1, true, 10L))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("futur");
    }
    @Test void closeRefusesAnAlreadyClosedMonth() {
        stored(11, "CLOSED", false);
        assertThatThrownBy(() -> service.close(PAYS, 2026, 11, true, 10L))
            .isInstanceOf(IllegalStateException.class);
    }
    @Test void manualCloseLiftsTheSuspension() {
        resultsFor(2026, 11, 3);
        PayrollPeriodClosure c = stored(11, "OPEN", true);
        service.close(PAYS, 2026, 11, false, 10L);
        assertThat(c.isAutoCloseSuspended()).isFalse();
    }

    // ── reopen ──
    @Test void reopenNeedsAReasonOfTenCharacters() {
        stored(10, "CLOSED", false);
        assertThatThrownBy(() -> service.reopen(PAYS, 2026, 10, "  court  ", 11L))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("motif");
    }
    @Test void reopenOpensSuspendsAndLogsTheReason() {
        PayrollPeriodClosure c = stored(10, "CLOSED", false);
        c.setClosedBy(10L); c.setClosedAt(OffsetDateTime.now());
        service.reopen(PAYS, 2026, 10, "Prime oubliée pour deux salariés", 11L);
        assertThat(c.getStatus()).isEqualTo("OPEN");
        assertThat(c.getClosedBy()).isNull();
        assertThat(c.isAutoCloseSuspended()).isTrue();
        ArgumentCaptor<PayrollPeriodClosureEvent> cap = ArgumentCaptor.forClass(PayrollPeriodClosureEvent.class);
        verify(events).save(cap.capture());
        assertThat(cap.getValue().getEventType()).isEqualTo("REOPENED");
        assertThat(cap.getValue().getReason()).isEqualTo("Prime oubliée pour deux salariés");
    }
    @Test void reopenRefusesAnOpenMonth() {
        stored(10, "OPEN", false);
        assertThatThrownBy(() -> service.reopen(PAYS, 2026, 10, "Une raison assez longue", 11L))
            .isInstanceOf(IllegalStateException.class);
    }

    // ── closing date ──
    @Test void dateChangeOnOpenMonthIsLogged() {
        PayrollPeriodClosure c = stored(12, "OPEN", false);
        service.setClosingDate(PAYS, 2026, 12, LocalDate.of(2026, 12, 18), 10L);
        assertThat(c.getClosingDateOverride()).isEqualTo(LocalDate.of(2026, 12, 18));
        ArgumentCaptor<PayrollPeriodClosureEvent> cap = ArgumentCaptor.forClass(PayrollPeriodClosureEvent.class);
        verify(events).save(cap.capture());
        assertThat(cap.getValue().getOldDate()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(cap.getValue().getNewDate()).isEqualTo(LocalDate.of(2026, 12, 18));
    }
    @Test void dateChangeRefusedOnClosedMonth() {
        stored(10, "CLOSED", false);
        assertThatThrownBy(() -> service.setClosingDate(PAYS, 2026, 10, null, 10L))
            .isInstanceOf(IllegalArgumentException.class);
    }

    // ── run lock ──
    @Test void runIsRefusedOnAClosedMonth() {
        stored(10, "CLOSED", false);
        assertThatThrownBy(() -> service.requireOpenForRun(PAYS, 2026, 10))
            .isInstanceOf(IllegalStateException.class).hasMessage("Le mois 10/2026 est clôturé — rouvrez-le pour recalculer.");
    }
    @Test void runIsAllowedWithoutARow() {
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(PAYS, 2026, 9)).thenReturn(Optional.empty());
        assertThatCode(() -> service.requireOpenForRun(PAYS, 2026, 9)).doesNotThrowAnyException();
    }

    // ── auto close of one country ──
    @Test void autoClosesADueCalculatedMonthOnce() {
        resultsFor(2026, 11, 4);
        stored(11, "OPEN", false);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(eq(PAYS), anyInt(), intThat(m -> m != 11)))
            .thenReturn(Optional.empty());
        when(closures.autoCloseIfOpen(eq(7L), any())).thenReturn(1);
        int closed = service.autoClosePays(PAYS, LocalDate.of(2026, 12, 1));
        assertThat(closed).isEqualTo(1);
        assertThat(lastEventType()).isEqualTo("AUTO_CLOSED");
    }
    @Test void autoCloseWritesNoEventWhenSomeoneWasFaster() {
        resultsFor(2026, 11, 4);
        stored(11, "OPEN", false);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(eq(PAYS), anyInt(), intThat(m -> m != 11)))
            .thenReturn(Optional.empty());
        when(closures.autoCloseIfOpen(eq(7L), any())).thenReturn(0);
        assertThat(service.autoClosePays(PAYS, LocalDate.of(2026, 12, 1))).isZero();
        verify(events, never()).save(any());
    }
    @Test void autoCloseSkipsSuspendedAndUncalculatedMonths() {
        resultsFor(2026, 11, 4);
        stored(11, "OPEN", true);
        when(closures.findByPaysIdAndPeriodYearAndPeriodMonth(eq(PAYS), anyInt(), intThat(m -> m != 11)))
            .thenReturn(Optional.empty());
        assertThat(service.autoClosePays(PAYS, LocalDate.of(2026, 12, 1))).isZero();
        verify(closures, never()).autoCloseIfOpen(any(), any());
    }
}
```

- [ ] **Step 3 : vérifier l'échec**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest=PeriodClosureServiceTest
```
Attendu : échec de compilation, `PeriodClosureService` introuvable.

- [ ] **Step 4 : implémenter le service**

```java
package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import com.daf360.payroll.modules.payroll.repository.PayrollResultRepository;
import com.daf360.payroll.modules.ref.entity.UsersRef;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

/**
 * Monthly payroll closing (V46, spec §3): per country and month, OPEN or CLOSED. A CLOSED
 * month refuses the payroll run; reopening needs a reason and suspends the automatic close.
 * Errors follow GlobalExceptionHandler: IllegalArgumentException → 400, IllegalStateException → 409.
 */
@Service
public class PeriodClosureService {

    static final int REASON_MIN = 10;
    static final int REASON_MAX = 500;
    /** How far back the nightly job looks for months to close. */
    static final int AUTO_CLOSE_LOOKBACK_MONTHS = 12;

    private final PayrollPeriodClosureRepository closures;
    private final PayrollPeriodClosureEventRepository events;
    private final PayrollPeriodSettingRepository settings;
    private final PayrollResultRepository results;
    private final UsersRefRepository users;
    private final Clock clock;

    public PeriodClosureService(PayrollPeriodClosureRepository closures,
                                PayrollPeriodClosureEventRepository events,
                                PayrollPeriodSettingRepository settings,
                                PayrollResultRepository results,
                                UsersRefRepository users,
                                Clock clock) {
        this.closures = closures;
        this.events = events;
        this.settings = settings;
        this.results = results;
        this.users = users;
        this.clock = clock;
    }

    // ── Read ──────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<MonthView> year(Long paysId, int year) {
        requirePays(paysId);
        requireYear(year);
        Rule rule = rule(paysId);
        Map<Integer, Long> counts = resultCounts(paysId, year);
        Map<Integer, PayrollPeriodClosure> rows = new HashMap<>();
        closures.findByPaysIdAndPeriodYear(paysId, year).forEach(c -> rows.put(c.getPeriodMonth(), c));
        LocalDate today = LocalDate.now(clock);
        List<MonthView> out = new ArrayList<>(12);
        for (int m = 1; m <= 12; m++) {
            out.add(view(year, m, rows.get(m), rule, counts.getOrDefault(m, 0L), today));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<EventView> events(Long paysId, int year, int month) {
        requirePeriod(paysId, year, month);
        return closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .map(c -> events.findByClosureIdOrderByCreatedAtDescIdDesc(c.getId()).stream()
                        .map(e -> new EventView(e.getId(), e.getEventType(), e.getReason(), e.getOldDate(),
                                e.getNewDate(), e.getActorId(), userName(e.getActorId()), e.getCreatedAt()))
                        .toList())
                .orElse(List.of());
    }

    @Transactional(readOnly = true)
    public boolean isClosed(Long paysId, int year, int month) {
        if (paysId == null) return false;
        return closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .map(PayrollPeriodClosure::isClosed).orElse(false);
    }

    /** Rule 4 — called by PayrollOrchestrator.run before anything is computed. */
    @Transactional(readOnly = true)
    public void requireOpenForRun(Long paysId, int year, int month) {
        if (isClosed(paysId, year, month)) {
            throw new IllegalStateException(String.format(
                    "Le mois %02d/%d est clôturé — rouvrez-le pour recalculer.", month, year));
        }
    }

    // ── Write ─────────────────────────────────────────────────────────────────────────────

    /** Rule 3 — manual close. */
    @Transactional
    public MonthView close(Long paysId, int year, int month, boolean confirmNoResults, Long caller) {
        requirePeriod(paysId, year, month);
        LocalDate today = LocalDate.now(clock);
        if (YearMonth.of(year, month).isAfter(YearMonth.from(today))) {
            throw new IllegalArgumentException("Impossible de clôturer un mois futur.");
        }
        PayrollPeriodClosure c = findOrNew(paysId, year, month);
        if (c.isClosed()) {
            throw new IllegalStateException(String.format("Le mois %02d/%d est déjà clôturé.", month, year));
        }
        long count = resultCounts(paysId, year).getOrDefault(month, 0L);
        if (count == 0 && !confirmNoResults) {
            throw new IllegalArgumentException("Ce mois n'a aucun résultat de paie : confirmez la clôture.");
        }
        c.setStatus(PayrollPeriodClosure.CLOSED);
        c.setClosedAt(OffsetDateTime.now(clock));
        c.setClosedBy(caller);
        c.setClosedAuto(false);
        c.setAutoCloseSuspended(false);
        c = closures.save(c);
        events.save(PayrollPeriodClosureEvent.of(c.getId(), PayrollPeriodClosureEvent.CLOSED, caller));
        return view(year, month, c, rule(paysId), count, today);
    }

    /** Rules 5 and 6 — reopen with a reason; the automatic close is suspended. */
    @Transactional
    public MonthView reopen(Long paysId, int year, int month, String reason, Long caller) {
        requirePeriod(paysId, year, month);
        String r = reason == null ? "" : reason.trim();
        if (r.length() < REASON_MIN || r.length() > REASON_MAX) {
            throw new IllegalArgumentException("Le motif de réouverture doit faire entre "
                    + REASON_MIN + " et " + REASON_MAX + " caractères.");
        }
        PayrollPeriodClosure c = closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .filter(PayrollPeriodClosure::isClosed)
                .orElseThrow(() -> new IllegalStateException(
                        String.format("Le mois %02d/%d n'est pas clôturé.", month, year)));
        c.setStatus(PayrollPeriodClosure.OPEN);
        c.setClosedAt(null);
        c.setClosedBy(null);
        c.setClosedAuto(false);
        c.setAutoCloseSuspended(true);
        c = closures.save(c);
        PayrollPeriodClosureEvent e = PayrollPeriodClosureEvent.of(c.getId(), PayrollPeriodClosureEvent.REOPENED, caller);
        e.setReason(r);
        events.save(e);
        return view(year, month, c, rule(paysId), resultCounts(paysId, year).getOrDefault(month, 0L),
                LocalDate.now(clock));
    }

    /** Rule 8 — the month's own closing date (null = back to the country rule). */
    @Transactional
    public MonthView setClosingDate(Long paysId, int year, int month, LocalDate date, Long caller) {
        requirePeriod(paysId, year, month);
        PayrollPeriodClosure c = findOrNew(paysId, year, month);
        if (c.isClosed()) {
            throw new IllegalArgumentException("La date d'un mois clôturé ne peut pas être modifiée.");
        }
        Rule rule = rule(paysId);
        LocalDate before = ClosureCalendar.targetDate(rule.closingDay(), c.getClosingDateOverride(), year, month);
        c.setClosingDateOverride(date);
        c = closures.save(c);
        LocalDate after = ClosureCalendar.targetDate(rule.closingDay(), date, year, month);
        PayrollPeriodClosureEvent e = PayrollPeriodClosureEvent.of(c.getId(), PayrollPeriodClosureEvent.DATE_CHANGED, caller);
        e.setOldDate(before);
        e.setNewDate(after);
        events.save(e);
        return view(year, month, c, rule, resultCounts(paysId, year).getOrDefault(month, 0L), LocalDate.now(clock));
    }

    /** Rule 7 for one country — the nightly job calls it once per country. Returns months closed. */
    @Transactional
    public int autoClosePays(Long paysId, LocalDate today) {
        Rule rule = rule(paysId);
        if (rule.autoCloseDelayDays() == null) return 0;
        Map<Integer, Map<Integer, Long>> countsByYear = new HashMap<>();
        int closed = 0;
        YearMonth current = YearMonth.from(today);
        for (int i = 0; i < AUTO_CLOSE_LOOKBACK_MONTHS; i++) {
            YearMonth ym = current.minusMonths(i);
            Optional<PayrollPeriodClosure> row = closures.findByPaysIdAndPeriodYearAndPeriodMonth(
                    paysId, ym.getYear(), ym.getMonthValue());
            boolean isClosed = row.map(PayrollPeriodClosure::isClosed).orElse(false);
            boolean suspended = row.map(PayrollPeriodClosure::isAutoCloseSuspended).orElse(false);
            LocalDate override = row.map(PayrollPeriodClosure::getClosingDateOverride).orElse(null);
            LocalDate target = ClosureCalendar.targetDate(rule.closingDay(), override, ym.getYear(), ym.getMonthValue());
            long count = countsByYear.computeIfAbsent(ym.getYear(), y -> resultCounts(paysId, y))
                    .getOrDefault(ym.getMonthValue(), 0L);
            if (!ClosureCalendar.autoCloseDue(isClosed, target, rule.autoCloseDelayDays(), suspended, count, ym, today)) {
                continue;
            }
            PayrollPeriodClosure c = row.orElseGet(() -> closures.save(newRow(paysId, ym.getYear(), ym.getMonthValue())));
            if (closures.autoCloseIfOpen(c.getId(), OffsetDateTime.now(clock)) == 1) {
                events.save(PayrollPeriodClosureEvent.of(c.getId(), PayrollPeriodClosureEvent.AUTO_CLOSED, null));
                closed++;
            }
        }
        return closed;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────────────

    private record Rule(Integer closingDay, Integer autoCloseDelayDays) {}

    private Rule rule(Long paysId) {
        return settings.findById(paysId)
                .map(s -> new Rule(s.getClosingDay(), s.getAutoCloseDelayDays()))
                .orElse(new Rule(null, null));
    }

    private Map<Integer, Long> resultCounts(Long paysId, int year) {
        Map<Integer, Long> out = new HashMap<>();
        for (Object[] row : results.countEmployeesByMonth(paysId, year)) {
            out.put(((Number) row[0]).intValue(), ((Number) row[1]).longValue());
        }
        return out;
    }

    private MonthView view(int year, int month, PayrollPeriodClosure c, Rule rule, long count, LocalDate today) {
        LocalDate override = c != null ? c.getClosingDateOverride() : null;
        boolean closed = c != null && c.isClosed();
        boolean suspended = c != null && c.isAutoCloseSuspended();
        LocalDate target = ClosureCalendar.targetDate(rule.closingDay(), override, year, month);
        Long closedBy = c != null ? c.getClosedBy() : null;
        return new MonthView(
                month, target, ClosureCalendar.targetSource(rule.closingDay(), override),
                closed ? null : ClosureCalendar.autoCloseDate(target, rule.autoCloseDelayDays(), suspended),
                closed ? PayrollPeriodClosure.CLOSED : PayrollPeriodClosure.OPEN,
                ClosureCalendar.state(closed, target, count, today),
                c != null ? c.getClosedAt() : null, closedBy, userName(closedBy),
                c != null && c.isClosedAuto(), suspended, count);
    }

    private PayrollPeriodClosure findOrNew(Long paysId, int year, int month) {
        return closures.findByPaysIdAndPeriodYearAndPeriodMonth(paysId, year, month)
                .orElseGet(() -> newRow(paysId, year, month));
    }

    private static PayrollPeriodClosure newRow(Long paysId, int year, int month) {
        PayrollPeriodClosure c = new PayrollPeriodClosure();
        c.setPaysId(paysId);
        c.setPeriodYear(year);
        c.setPeriodMonth(month);
        return c;
    }

    private String userName(Long id) {
        return id == null ? null : users.findById(id).map(UsersRef::getFullName).orElse(null);
    }

    private static void requirePays(Long paysId) {
        if (paysId == null || paysId <= 0) throw new IllegalArgumentException("Pays obligatoire.");
    }

    private static void requireYear(int year) {
        if (year < 2000 || year > 2100) throw new IllegalArgumentException("Année invalide.");
    }

    private static void requirePeriod(Long paysId, int year, int month) {
        requirePays(paysId);
        requireYear(year);
        if (month < 1 || month > 12) throw new IllegalArgumentException("Mois invalide (1 à 12).");
    }

    // ── Views ─────────────────────────────────────────────────────────────────────────────

    public record MonthView(
            int month,
            LocalDate targetDate,
            /** OVERRIDE, RULE or NONE. */
            String targetDateSource,
            LocalDate autoCloseDate,
            String status,
            /** CLOSED, OVERDUE_NOT_CALCULATED, OVERDUE, DUE_SOON or OPEN. */
            String state,
            OffsetDateTime closedAt,
            Long closedBy,
            String closedByName,
            boolean closedAuto,
            boolean autoCloseSuspended,
            long resultCount
    ) {}

    public record EventView(Long id, String eventType, String reason, LocalDate oldDate, LocalDate newDate,
                            Long actorId, String actorName, OffsetDateTime createdAt) {}
}
```

- [ ] **Step 5 : vérifier le succès**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest='PeriodClosureServiceTest,ClosureCalendarTest'
```
Attendu : tous les tests PASS. Si `UsersRef::getFullName` n'existe pas sous ce nom, lire `modules/ref/entity/UsersRef.java` (champ `fullName`, Lombok) et ajuster.

- [ ] **Step 6 : commit**

```bash
cd /c/Temp/pay-close && git add src/main/java/com/daf360/payroll/modules/periodclosure/PeriodClosureConfig.java src/main/java/com/daf360/payroll/modules/periodclosure/PeriodClosureService.java src/test/java/com/daf360/payroll/modules/periodclosure/PeriodClosureServiceTest.java && git commit -m "feat(period-closure): service — year view, close, reopen, closing date, run lock, auto close

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 7 : Verrou dans `PayrollOrchestrator.run` (TDD)

**Files:**
- Modify: `C:/Temp/pay-close/src/main/java/com/daf360/payroll/modules/payroll/orchestrator/PayrollOrchestrator.java`
- Test: `C:/Temp/pay-close/src/test/java/com/daf360/payroll/modules/payroll/orchestrator/PayrollOrchestratorPeriodLockTest.java`

Injection par setter facultatif : les deux constructeurs existants (et les tests qui les utilisent) restent inchangés.

- [ ] **Step 1 : écrire le test qui échoue**

```java
package com.daf360.payroll.modules.payroll.orchestrator;

import com.daf360.payroll.modules.payroll.dto.RunPayrollRequest;
import com.daf360.payroll.modules.periodclosure.PeriodClosureService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class PayrollOrchestratorPeriodLockTest {

    @Test
    void runOnAClosedMonthIsRefusedBeforeAnyComputation() throws Exception {
        PayrollOrchestrator orchestrator = mockConstructed();
        PeriodClosureService lock = mock(PeriodClosureService.class);
        doThrow(new IllegalStateException("Le mois 10/2026 est clôturé — rouvrez-le pour recalculer."))
                .when(lock).requireOpenForRun(179L, 2026, 10);
        orchestrator.setPeriodLock(lock);

        RunPayrollRequest req = new RunPayrollRequest();
        req.setEmployeeId(1L);
        req.setPaysId(179L);
        req.setPeriodYear(2026);
        req.setPeriodMonth(10);

        assertThatThrownBy(() -> orchestrator.run(req))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("clôturé");
    }

    /** Every collaborator is a bare mock: the lock must fire before any of them is used.
     *  Built through the shortest public constructor so this test does not depend on its
     *  exact parameter list. */
    private static PayrollOrchestrator mockConstructed() {
        java.lang.reflect.Constructor<?> shortest = java.util.Arrays.stream(PayrollOrchestrator.class.getConstructors())
                .min(java.util.Comparator.comparingInt(java.lang.reflect.Constructor::getParameterCount))
                .orElseThrow();
        Object[] args = java.util.Arrays.stream(shortest.getParameterTypes())
                .map(type -> (Object) mock(type))
                .toArray();
        try {
            return (PayrollOrchestrator) shortest.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
```

- [ ] **Step 2 : vérifier l'échec**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest=PayrollOrchestratorPeriodLockTest
```
Attendu : échec de compilation, `setPeriodLock` introuvable.

- [ ] **Step 3 : implémenter** — dans `PayrollOrchestrator`, sous le champ `variableInputsService`, ajouter :

```java
    /** Monthly closing (V46): a CLOSED month refuses the run. Null in unit tests built without it. */
    private com.daf360.payroll.modules.periodclosure.PeriodClosureService periodLock;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPeriodLock(com.daf360.payroll.modules.periodclosure.PeriodClosureService periodLock) {
        this.periodLock = periodLock;
    }
```
puis, première ligne de `run(RunPayrollRequest request)` (avant `Computation c = compute(...)`) :

```java
        if (periodLock != null) {
            periodLock.requireOpenForRun(request.getPaysId(), request.getPeriodYear(), request.getPeriodMonth());
        }
```
Ne **pas** toucher à `dryRun` ni à `preview` (aperçu permis, règle 4).

- [ ] **Step 4 : vérifier le succès et l'absence de régression sur l'orchestrateur**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest='PayrollOrchestrator*'
```
Attendu : PASS. (Des échecs préexistants sur `main` peuvent exister ailleurs ; ne comparer que les tests de l'orchestrateur, et les relancer sur `origin/main` en cas de doute.)

- [ ] **Step 5 : commit**

```bash
cd /c/Temp/pay-close && git add src/main/java/com/daf360/payroll/modules/payroll/orchestrator/PayrollOrchestrator.java src/test/java/com/daf360/payroll/modules/payroll/orchestrator/PayrollOrchestratorPeriodLockTest.java && git commit -m "feat(period-closure): a closed month refuses the payroll run (preview still allowed)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 8 : Règle de clôture dans « Absences et période de paie » (TDD)

**Files:**
- Modify: `C:/Temp/pay-close/src/main/java/com/daf360/payroll/modules/payroll/leavesettings/PayrollLeaveSettingsService.java`
- Modify: `C:/Temp/pay-close/src/main/java/com/daf360/payroll/modules/payroll/leavesettings/PayrollLeaveSettingsController.java`
- Test: `C:/Temp/pay-close/src/test/java/com/daf360/payroll/modules/payroll/leavesettings/LeaveSettingsClosingTest.java`

- [ ] **Step 1 : écrire le test qui échoue**

```java
package com.daf360.payroll.modules.payroll.leavesettings;

import com.daf360.payroll.modules.payroll.variable.HrPayrollInputsClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LeaveSettingsClosingTest {

    private final PayrollPeriodSettingRepository periodRepo = mock(PayrollPeriodSettingRepository.class);
    private final PayrollLeaveDeductionRuleRepository ruleRepo = mock(PayrollLeaveDeductionRuleRepository.class);
    private final HrPayrollInputsClient hr = mock(HrPayrollInputsClient.class);
    private final PayrollLeaveSettingsService service = new PayrollLeaveSettingsService(periodRepo, ruleRepo, hr);
    /** What the « database » holds for country 179 — read back by findById after save. */
    private final java.util.concurrent.atomic.AtomicReference<PayrollPeriodSetting> stored =
            new java.util.concurrent.atomic.AtomicReference<>();

    {
        when(hr.absenceTypes()).thenReturn(Optional.of(List.of()));
        when(ruleRepo.findByPaysId(any())).thenReturn(List.of());
        when(periodRepo.findById(179L)).thenAnswer(inv -> Optional.ofNullable(stored.get()));
        when(periodRepo.save(any())).thenAnswer(inv -> {
            PayrollPeriodSetting s = inv.getArgument(0);
            stored.set(s);
            return s;
        });
    }

    @Test void savesDayAndDelayAndShowsThem() {
        var view = service.saveClosing(179L, 25, 5, 10L);
        assertThat(view.closingDay()).isEqualTo(25);
        assertThat(view.autoCloseDelayDays()).isEqualTo(5);
        assertThat(view.periodStartDay()).as("a new row keeps the calendar month").isEqualTo(1);
    }

    @Test void blanksAreAllowed() {
        var view = service.saveClosing(179L, null, null, 10L);
        assertThat(view.closingDay()).isNull();
        assertThat(view.autoCloseDelayDays()).isNull();
    }

    @Test void outOfRangeValuesAreRefused() {
        assertThatThrownBy(() -> service.saveClosing(179L, 0, null, 10L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveClosing(179L, 32, null, 10L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveClosing(179L, 25, -1, 10L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.saveClosing(179L, 25, 61, 10L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void aDelayWithoutADayIsRefused() {
        assertThatThrownBy(() -> service.saveClosing(179L, null, 5, 10L))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("jour de clôture");
    }
}
```

(Le dernier test ajoute une règle de cohérence : un délai sans jour de clôture n'aurait aucun effet, donc il est refusé plutôt qu'enregistré en silence.)

- [ ] **Step 2 : vérifier l'échec**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest=LeaveSettingsClosingTest
```
Attendu : échec de compilation (`saveClosing`, `closingDay()` introuvables).

- [ ] **Step 3 : implémenter dans le service**

a) Dans le record `SettingsView`, ajouter après `periodEndDay` :
```java
            /** Day of month the payroll should be closed by (V46); null = no target. */
            Integer closingDay,
            /** Days after the target before the month closes by itself; null = never. */
            Integer autoCloseDelayDays,
```
b) Dans `view(...)`, remplacer le `return new SettingsView(paysId, start, start <= 1 ? null : start - 1, ...` par :
```java
        return new SettingsView(paysId, start, start <= 1 ? null : start - 1,
                s != null ? s.getClosingDay() : null, s != null ? s.getAutoCloseDelayDays() : null,
                example.from(), example.to(), catalogue.isPresent(), rows);
```
c) Après `savePeriod(...)`, ajouter :
```java
    /** Monthly closing rule (V46): target day and auto-close delay; both may be blank. */
    @Transactional
    public SettingsView saveClosing(Long paysId, Integer closingDay, Integer autoCloseDelayDays, Long caller) {
        requirePays(paysId);
        if (closingDay != null && (closingDay < 1 || closingDay > 31)) {
            throw new IllegalArgumentException("Le jour de clôture doit être compris entre 1 et 31.");
        }
        if (autoCloseDelayDays != null && (autoCloseDelayDays < 0 || autoCloseDelayDays > 60)) {
            throw new IllegalArgumentException("Le délai de clôture automatique doit être compris entre 0 et 60 jours.");
        }
        if (autoCloseDelayDays != null && closingDay == null) {
            throw new IllegalArgumentException("Renseignez d'abord le jour de clôture : sans lui, la clôture "
                    + "automatique n'a pas de date de départ.");
        }
        PayrollPeriodSetting s = periodRepo.findById(paysId).orElseGet(() -> {
            PayrollPeriodSetting n = new PayrollPeriodSetting();
            n.setPaysId(paysId);
            return n;
        });
        s.setClosingDay(closingDay);
        s.setAutoCloseDelayDays(autoCloseDelayDays);
        s.setUpdatedBy(caller);
        periodRepo.save(s);
        return view(paysId);
    }
```

- [ ] **Step 4 : route dans le contrôleur** — ajouter la constante, la méthode et le record :

```java
    private static final String CLOSING = "hasAnyAuthority('PAYROLL_CLOSE_PERIOD','PAYROLL_SUPER_ADMIN')";

    @PutMapping("/{paysId}/closing")
    @PreAuthorize(CLOSING)
    public PayrollLeaveSettingsService.SettingsView saveClosing(@PathVariable Long paysId, @RequestBody ClosingRequest body) {
        return service.saveClosing(paysId, body.closingDay(), body.autoCloseDelayDays(), userContext.currentUserId());
    }

    public record ClosingRequest(Integer closingDay, Integer autoCloseDelayDays) {}
```

- [ ] **Step 5 : vérifier**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest='LeaveSettingsClosingTest,PayPeriodTest,OvertimeSettingsServiceTest'
```
Attendu : PASS. Puis `grep -rn "new SettingsView(\|new PayrollLeaveSettingsService.SettingsView(" src` : il ne doit rester que l'appel modifié (sinon ajouter les deux arguments aux autres appels).

- [ ] **Step 6 : commit**

```bash
cd /c/Temp/pay-close && git add src/main/java/com/daf360/payroll/modules/payroll/leavesettings/PayrollLeaveSettingsService.java src/main/java/com/daf360/payroll/modules/payroll/leavesettings/PayrollLeaveSettingsController.java src/test/java/com/daf360/payroll/modules/payroll/leavesettings/LeaveSettingsClosingTest.java && git commit -m "feat(period-closure): closing day and auto-close delay in « Absences et période de paie »

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 9 : Contrôleur REST `PeriodClosureController`

**Files:**
- Create: `C:/Temp/pay-close/src/main/java/com/daf360/payroll/modules/periodclosure/PeriodClosureController.java`
- Test: `C:/Temp/pay-close/src/test/java/com/daf360/payroll/modules/periodclosure/PeriodClosureControllerSecurityTest.java`

Le service n'a pas de `@WebMvcTest` ; la sécurité est vérifiée par lecture des annotations `@PreAuthorize` (mêmes chaînes que celles évaluées par Spring).

- [ ] **Step 1 : écrire le test qui échoue**

```java
package com.daf360.payroll.modules.periodclosure;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class PeriodClosureControllerSecurityTest {

    private static String rule(String method) {
        Method m = Arrays.stream(PeriodClosureController.class.getDeclaredMethods())
                .filter(x -> x.getName().equals(method)).findFirst().orElseThrow();
        return m.getAnnotation(PreAuthorize.class).value();
    }

    @Test void closeAndDateNeedClosePeriod() {
        assertThat(rule("close")).contains("PAYROLL_CLOSE_PERIOD").doesNotContain("PAYROLL_REOPEN_PERIOD");
        assertThat(rule("setClosingDate")).contains("PAYROLL_CLOSE_PERIOD");
    }

    @Test void reopenNeedsReopenPeriod() {
        assertThat(rule("reopen")).contains("PAYROLL_REOPEN_PERIOD").doesNotContain("PAYROLL_CLOSE_PERIOD'");
    }

    @Test void readsAcceptViewersRunnersAndClosers() {
        assertThat(rule("year")).contains("PAYROLL_VIEW_RESULTS", "PAYROLL_RUN_ENGINE", "PAYROLL_CLOSE_PERIOD");
        assertThat(rule("events")).isEqualTo(rule("year"));
    }
}
```

- [ ] **Step 2 : vérifier l'échec**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest=PeriodClosureControllerSecurityTest
```
Attendu : échec de compilation.

- [ ] **Step 3 : implémenter**

```java
package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeGuard;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * Paie › Clôture de paie (V46): per country, the 12 months of a year with their closing
 * state; close, reopen (reason required) and the month's own closing date.
 * The country is a path variable, so the scope is checked here (PaysScopeGuard); the
 * ?paysId= of the list is also covered by PaysIsolationInterceptor.
 */
@RestController
@RequestMapping("/api/payroll/period-closures")
public class PeriodClosureController {

    static final String READ = "hasAnyAuthority('PAYROLL_VIEW_RESULTS','PAYROLL_RUN_ENGINE',"
            + "'PAYROLL_CLOSE_PERIOD','PAYROLL_SUPER_ADMIN')";
    static final String CLOSE = "hasAnyAuthority('PAYROLL_CLOSE_PERIOD','PAYROLL_SUPER_ADMIN')";
    static final String REOPEN = "hasAnyAuthority('PAYROLL_REOPEN_PERIOD','PAYROLL_SUPER_ADMIN')";

    private final PeriodClosureService service;
    private final UserContextService userContext;
    private final PaysScopeGuard scope;

    public PeriodClosureController(PeriodClosureService service, UserContextService userContext, PaysScopeGuard scope) {
        this.service = service;
        this.userContext = userContext;
        this.scope = scope;
    }

    @GetMapping
    @PreAuthorize(READ)
    public List<PeriodClosureService.MonthView> year(@RequestParam Long paysId, @RequestParam int year) {
        scope.requireInScope(paysId);
        return service.year(paysId, year);
    }

    @GetMapping("/{paysId}/{year}/{month}/events")
    @PreAuthorize(READ)
    public List<PeriodClosureService.EventView> events(@PathVariable Long paysId, @PathVariable int year,
                                                       @PathVariable int month) {
        scope.requireInScope(paysId);
        return service.events(paysId, year, month);
    }

    @PostMapping("/{paysId}/{year}/{month}/close")
    @PreAuthorize(CLOSE)
    public PeriodClosureService.MonthView close(@PathVariable Long paysId, @PathVariable int year,
                                                @PathVariable int month, @RequestBody(required = false) CloseRequest body) {
        scope.requireInScope(paysId);
        boolean confirm = body != null && Boolean.TRUE.equals(body.confirmNoResults());
        return service.close(paysId, year, month, confirm, userContext.currentUserId());
    }

    @PostMapping("/{paysId}/{year}/{month}/reopen")
    @PreAuthorize(REOPEN)
    public PeriodClosureService.MonthView reopen(@PathVariable Long paysId, @PathVariable int year,
                                                 @PathVariable int month, @RequestBody ReopenRequest body) {
        scope.requireInScope(paysId);
        return service.reopen(paysId, year, month, body != null ? body.reason() : null, userContext.currentUserId());
    }

    @PutMapping("/{paysId}/{year}/{month}/closing-date")
    @PreAuthorize(CLOSE)
    public PeriodClosureService.MonthView setClosingDate(@PathVariable Long paysId, @PathVariable int year,
                                                         @PathVariable int month, @RequestBody DateRequest body) {
        scope.requireInScope(paysId);
        return service.setClosingDate(paysId, year, month, body != null ? body.date() : null, userContext.currentUserId());
    }

    public record CloseRequest(Boolean confirmNoResults) {}
    public record ReopenRequest(String reason) {}
    public record DateRequest(LocalDate date) {}
}
```

- [ ] **Step 4 : vérifier**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest='PeriodClosure*'
```
Attendu : PASS.

- [ ] **Step 5 : commit**

```bash
cd /c/Temp/pay-close && git add src/main/java/com/daf360/payroll/modules/periodclosure/PeriodClosureController.java src/test/java/com/daf360/payroll/modules/periodclosure/PeriodClosureControllerSecurityTest.java && git commit -m "feat(period-closure): REST API — year view, events, close, reopen, closing date

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 10 : Tâche de nuit `PeriodAutoCloseJob` (TDD)

**Files:**
- Create: `C:/Temp/pay-close/src/main/java/com/daf360/payroll/modules/periodclosure/PeriodAutoCloseJob.java`
- Modify: `C:/Temp/pay-close/src/main/resources/application.yml`
- Test: `C:/Temp/pay-close/src/test/java/com/daf360/payroll/modules/periodclosure/PeriodAutoCloseJobTest.java`

- [ ] **Step 1 : écrire le test qui échoue**

```java
package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PeriodAutoCloseJobTest {

    private final PayrollPeriodSettingRepository settings = mock(PayrollPeriodSettingRepository.class);
    private final PeriodClosureService service = mock(PeriodClosureService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:30:00Z"), ZoneId.of("Africa/Tunis"));
    private final PeriodAutoCloseJob job = new PeriodAutoCloseJob(settings, service, clock);

    private static PayrollPeriodSetting pays(long id, Integer delay) {
        PayrollPeriodSetting s = new PayrollPeriodSetting();
        s.setPaysId(id);
        s.setClosingDay(25);
        s.setAutoCloseDelayDays(delay);
        return s;
    }

    @Test void onlyCountriesWithADelayAreProcessed() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5), pays(63, null)));
        when(service.autoClosePays(eq(179L), any())).thenReturn(1);
        assertThat(job.runOnce()).isEqualTo(1);
        verify(service).autoClosePays(179L, LocalDate.of(2026, 12, 1));
        verify(service, never()).autoClosePays(eq(63L), any());
    }

    @Test void oneFailingCountryDoesNotStopTheOthers() {
        when(settings.findAll()).thenReturn(List.of(pays(179, 5), pays(63, 3)));
        when(service.autoClosePays(eq(179L), any())).thenThrow(new RuntimeException("boom"));
        when(service.autoClosePays(eq(63L), any())).thenReturn(2);
        assertThat(job.runOnce()).isEqualTo(2);
    }
}
```

- [ ] **Step 2 : vérifier l'échec**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest=PeriodAutoCloseJobTest
```
Attendu : échec de compilation.

- [ ] **Step 3 : implémenter**

```java
package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSetting;
import com.daf360.payroll.modules.payroll.leavesettings.PayrollPeriodSettingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;

/**
 * Nightly automatic close (spec §5): for every country with an auto-close delay, closes the
 * months that are due (rule 7). Re-running is harmless (conditional UPDATE in the service).
 * Disabled with app.period-closure.auto-enabled=false.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.period-closure.auto-enabled", havingValue = "true", matchIfMissing = true)
public class PeriodAutoCloseJob {

    private final PayrollPeriodSettingRepository settings;
    private final PeriodClosureService service;
    private final Clock clock;

    public PeriodAutoCloseJob(PayrollPeriodSettingRepository settings, PeriodClosureService service, Clock clock) {
        this.settings = settings;
        this.service = service;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.period-closure.cron:0 0 1 * * *}", zone = "${app.period-closure.zone:Africa/Tunis}")
    public void nightly() {
        int closed = runOnce();
        if (closed > 0) log.info("Clôture automatique de la paie : {} mois clôturé(s).", closed);
    }

    /** One pass; returns the number of months closed. */
    int runOnce() {
        LocalDate today = LocalDate.now(clock);
        int closed = 0;
        for (PayrollPeriodSetting s : settings.findAll()) {
            if (s.getAutoCloseDelayDays() == null) continue;
            try {
                closed += service.autoClosePays(s.getPaysId(), today);
            } catch (RuntimeException e) {
                log.warn("Clôture automatique impossible pour le pays {} : {}", s.getPaysId(), e.getMessage());
            }
        }
        return closed;
    }
}
```

- [ ] **Step 4 : configuration** — dans `application.yml`, sous `app:` (après `mail-from: …`), ajouter :

```yaml
  # Monthly payroll closing (V46): nightly automatic close of the months that are due.
  period-closure:
    auto-enabled: ${PAYROLL_PERIOD_AUTO_CLOSE:true}
    cron: ${PAYROLL_PERIOD_AUTO_CLOSE_CRON:0 0 1 * * *}
    zone: ${PAYROLL_PERIOD_ZONE:Africa/Tunis}
```

- [ ] **Step 5 : vérifier toute la suite du module + compilation complète**

```bash
cd /c/Temp/pay-close && ./mvnw -q test -Dtest='PeriodClosure*,PeriodAutoCloseJobTest,ClosureCalendarTest,LeaveSettingsClosingTest,PayrollOrchestratorPeriodLockTest' && ./mvnw -q test 2>&1 | tail -30
```
Attendu : les tests ciblés PASS. Pour la suite complète, comparer avec `origin/main` : seuls les échecs déjà présents sur `main` sont acceptés (les noter, ne pas les corriger ici).

- [ ] **Step 6 : commit**

```bash
cd /c/Temp/pay-close && git add src/main/java/com/daf360/payroll/modules/periodclosure/PeriodAutoCloseJob.java src/main/resources/application.yml src/test/java/com/daf360/payroll/modules/periodclosure/PeriodAutoCloseJobTest.java && git commit -m "feat(period-closure): nightly automatic close job

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 11 : Front — API, utilitaires et service de recherche (TDD)

**Files (racine `C:/Temp/payf-close/src/app/`):**
- Modify: `core/payroll-api.service.ts`
- Create: `modules/period-closure/period-closure.util.ts`
- Test: `modules/period-closure/period-closure.util.spec.ts`
- Create: `core/period-closure-lookup.service.ts`

- [ ] **Step 1 : types et appels API** — dans `payroll-api.service.ts` :

a) À `LeaveSettingsDto`, ajouter :
```ts
  /** Jour de clôture objectif (V46) ; null = pas de date. */
  closingDay: number | null;
  /** Jours après l'objectif avant la clôture automatique ; null = jamais. */
  autoCloseDelayDays: number | null;
```
b) Après l'interface `LeaveSettingsDto`, ajouter :
```ts
/** Un mois de la page « Clôture de paie » (PeriodClosureService.MonthView). */
export type PeriodClosureState = 'CLOSED' | 'OVERDUE_NOT_CALCULATED' | 'OVERDUE' | 'DUE_SOON' | 'OPEN';
export interface PeriodClosureMonthDto {
  month: number;
  targetDate: string | null;
  targetDateSource: 'OVERRIDE' | 'RULE' | 'NONE';
  autoCloseDate: string | null;
  status: 'OPEN' | 'CLOSED';
  state: PeriodClosureState;
  closedAt: string | null;
  closedBy: number | null;
  closedByName: string | null;
  closedAuto: boolean;
  autoCloseSuspended: boolean;
  resultCount: number;
}
export interface PeriodClosureEventDto {
  id: number;
  eventType: 'CLOSED' | 'AUTO_CLOSED' | 'REOPENED' | 'DATE_CHANGED';
  reason: string | null;
  oldDate: string | null;
  newDate: string | null;
  actorId: number | null;
  actorName: string | null;
  createdAt: string;
}
```
c) Dans la classe, après `saveLeaveRule(...)` :
```ts
  saveLeaveClosing(paysId: number, closingDay: number | null, autoCloseDelayDays: number | null): Observable<LeaveSettingsDto> {
    return this.http.put<LeaveSettingsDto>(`${this.base}/admin/leave-settings/${paysId}/closing`,
      { closingDay, autoCloseDelayDays });
  }

  getPeriodClosures(paysId: number, year: number): Observable<PeriodClosureMonthDto[]> {
    return this.http.get<PeriodClosureMonthDto[]>(`${this.base}/period-closures`, { params: { paysId, year } });
  }

  closePeriod(paysId: number, year: number, month: number, confirmNoResults: boolean): Observable<PeriodClosureMonthDto> {
    return this.http.post<PeriodClosureMonthDto>(`${this.base}/period-closures/${paysId}/${year}/${month}/close`,
      { confirmNoResults });
  }

  reopenPeriod(paysId: number, year: number, month: number, reason: string): Observable<PeriodClosureMonthDto> {
    return this.http.post<PeriodClosureMonthDto>(`${this.base}/period-closures/${paysId}/${year}/${month}/reopen`,
      { reason });
  }

  setPeriodClosingDate(paysId: number, year: number, month: number, date: string | null): Observable<PeriodClosureMonthDto> {
    return this.http.put<PeriodClosureMonthDto>(`${this.base}/period-closures/${paysId}/${year}/${month}/closing-date`,
      { date });
  }

  getPeriodClosureEvents(paysId: number, year: number, month: number): Observable<PeriodClosureEventDto[]> {
    return this.http.get<PeriodClosureEventDto[]>(`${this.base}/period-closures/${paysId}/${year}/${month}/events`);
  }
```

- [ ] **Step 2 : écrire le test des utilitaires (échoue)**

```ts
import { describe, expect, it } from 'vitest';
import { autoCloseExample, reasonError, stateVariant, REASON_MIN } from './period-closure.util';

describe('period-closure util', () => {
  it('maps each state to a badge variant', () => {
    expect(stateVariant('CLOSED')).toBe('success');
    expect(stateVariant('OVERDUE')).toBe('danger');
    expect(stateVariant('OVERDUE_NOT_CALCULATED')).toBe('danger');
    expect(stateVariant('DUE_SOON')).toBe('warning');
    expect(stateVariant('OPEN')).toBe('neutral');
  });

  it('checks the reopening reason length after trimming', () => {
    expect(reasonError('   court   ')).toBe('TOO_SHORT');
    expect(reasonError('x'.repeat(REASON_MIN))).toBeNull();
    expect(reasonError('x'.repeat(501))).toBe('TOO_LONG');
  });

  it('computes the example dates of the admin card', () => {
    expect(autoCloseExample(25, 5, 2026, 11)).toEqual({ target: '2026-11-25', autoClose: '2026-11-30' });
    expect(autoCloseExample(31, null, 2026, 11)).toEqual({ target: '2026-11-30', autoClose: null });
    expect(autoCloseExample(null, null, 2026, 11)).toBeNull();
  });
});
```

- [ ] **Step 3 : vérifier l'échec**

```bash
cd /c/Temp/payf-close && npx ng test --watch=false --include='src/app/modules/period-closure/**/*.spec.ts'
```
Attendu : échec (module `./period-closure.util` introuvable). Si l'option `--include` n'est pas acceptée par le builder du projet, lancer `npx ng test --watch=false` et lire le résultat de ce fichier.

- [ ] **Step 4 : implémenter les utilitaires**

```ts
import type { PeriodClosureState } from '../../core/payroll-api.service';

/** Same bounds as PeriodClosureService (REASON_MIN / REASON_MAX). */
export const REASON_MIN = 10;
export const REASON_MAX = 500;

export type BadgeVariant = 'success' | 'danger' | 'warning' | 'neutral';

export function stateVariant(state: PeriodClosureState): BadgeVariant {
  switch (state) {
    case 'CLOSED': return 'success';
    case 'OVERDUE':
    case 'OVERDUE_NOT_CALCULATED': return 'danger';
    case 'DUE_SOON': return 'warning';
    default: return 'neutral';
  }
}

export function reasonError(reason: string): 'TOO_SHORT' | 'TOO_LONG' | null {
  const r = (reason ?? '').trim();
  if (r.length < REASON_MIN) return 'TOO_SHORT';
  if (r.length > REASON_MAX) return 'TOO_LONG';
  return null;
}

function iso(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

/** Target (clamped to the month's last day) and auto-close date — same rule as ClosureCalendar. */
export function autoCloseExample(closingDay: number | null, delay: number | null, year: number, month: number):
    { target: string; autoClose: string | null } | null {
  if (closingDay == null) return null;
  const last = new Date(year, month, 0).getDate();
  const target = new Date(year, month - 1, Math.min(closingDay, last));
  const auto = delay == null ? null : new Date(target.getFullYear(), target.getMonth(), target.getDate() + delay);
  return { target: iso(target), autoClose: auto ? iso(auto) : null };
}
```

- [ ] **Step 5 : service de recherche pour les formulaires de calcul**

```ts
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, of, shareReplay } from 'rxjs';
import { PayrollApiService, type PeriodClosureMonthDto } from './payroll-api.service';

/**
 * « Ce mois est-il clôturé ? » pour les pop-up « Calculer la paie » (V46). Une lecture par
 * (pays, année), gardée le temps de la page ; `forget` après une clôture/réouverture. Une
 * erreur (droit manquant, service injoignable) répond « inconnu » (null) : le serveur reste
 * l'autorité et renverra 409 si le mois est clôturé.
 */
@Injectable({ providedIn: 'root' })
export class PeriodClosureLookupService {
  private readonly api = inject(PayrollApiService);
  private readonly cache = new Map<string, Observable<PeriodClosureMonthDto[] | null>>();

  month(paysId: number, year: number, month: number): Observable<PeriodClosureMonthDto | null> {
    const key = `${paysId}-${year}`;
    let year$ = this.cache.get(key);
    if (!year$) {
      year$ = this.api.getPeriodClosures(paysId, year).pipe(
        catchError(() => of(null)),
        shareReplay(1),
      );
      this.cache.set(key, year$);
    }
    return year$.pipe(map(list => list?.find(m => m.month === month) ?? null));
  }

  forget(paysId: number, year: number): void {
    this.cache.delete(`${paysId}-${year}`);
  }
}
```

- [ ] **Step 6 : vérifier**

```bash
cd /c/Temp/payf-close && npx ng test --watch=false --include='src/app/modules/period-closure/**/*.spec.ts' && npx tsc -p tsconfig.app.json --noEmit
```
Attendu : 3 tests PASS ; `tsc` sans erreur.

- [ ] **Step 7 : commit**

```bash
cd /c/Temp/payf-close && git add src/app/core/payroll-api.service.ts src/app/core/period-closure-lookup.service.ts src/app/modules/period-closure/period-closure.util.ts src/app/modules/period-closure/period-closure.util.spec.ts && git commit -m "feat(period-closure): API client, pure helpers and closed-month lookup

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 12 : Front — carte « Clôture mensuelle » dans « Absences et période de paie »

**Files:**
- Modify: `C:/Temp/payf-close/src/app/core/payroll-nav.ts`
- Modify: `C:/Temp/payf-close/src/app/modules/parameter-sets/admin/leave-settings-admin.component.ts`
- Modify: `C:/Temp/payf-close/public/i18n/fr.json`, `C:/Temp/payf-close/public/i18n/en.json`

- [ ] **Step 1 : permissions** — dans `payroll-nav.ts`, après `PAYROLL_LEAVE_SETTINGS_EDIT_PERMISSIONS` :

```ts
/** Clôture de paie (V46) — mêmes codes que PeriodClosureController / PUT …/closing. */
export const PAYROLL_PERIOD_CLOSURE_VIEW_PERMISSIONS = [
  'PAYROLL_VIEW_RESULTS', 'PAYROLL_RUN_ENGINE', 'PAYROLL_CLOSE_PERIOD', 'PAYROLL_SUPER_ADMIN',
];
export const PAYROLL_CLOSE_PERIOD_PERMISSIONS = ['PAYROLL_CLOSE_PERIOD', 'PAYROLL_SUPER_ADMIN'];
export const PAYROLL_REOPEN_PERIOD_PERMISSIONS = ['PAYROLL_REOPEN_PERIOD', 'PAYROLL_SUPER_ADMIN'];
```

- [ ] **Step 2 : traductions** — dans `fr.json`, sous l'objet `PAYROLL.LEAVE_SETTINGS` existant, ajouter les clés (et leurs équivalents dans `en.json`, même emplacement) :

```json
"CLOSING_CARD_TITLE": "Clôture mensuelle",
"CLOSING_HINT": "Date objectif de clôture de chaque mois et clôture automatique.",
"CLOSING_HELP": "La paie se clôture à la main depuis Paie › Clôture de paie. Le jour de clôture sert d'objectif ; si un délai est renseigné, un mois calculé et toujours ouvert se clôture tout seul la nuit suivant l'objectif + le délai.",
"CLOSING_DAY": "Jour de clôture",
"CLOSING_DAY_HINT": "1 à 31 ; ramené au dernier jour des mois plus courts. Vide = pas d'objectif.",
"AUTO_CLOSE_DELAY": "Clôture automatique après (jours)",
"AUTO_CLOSE_DELAY_HINT": "0 à 60 ; vide = pas de clôture automatique.",
"CLOSING_NONE": "Non défini",
"AUTO_CLOSE_OFF": "Désactivée",
"AUTO_CLOSE_DAYS": "{{days}} jour(s) après l'objectif",
"CLOSING_EXAMPLE": "{{month}} : objectif le {{target}}",
"CLOSING_EXAMPLE_AUTO": "{{month}} : objectif le {{target}}, clôture automatique dans la nuit suivant le {{auto}}",
"EDIT_CLOSING": "Modifier la clôture",
"SAVE_CLOSING": "Enregistrer"
```

`en.json` :
```json
"CLOSING_CARD_TITLE": "Monthly closing",
"CLOSING_HINT": "Target closing date of each month and automatic closing.",
"CLOSING_HELP": "Payroll is closed by hand in Payroll › Payroll closing. The closing day is a target; with a delay, a calculated month still open closes by itself the night after target + delay.",
"CLOSING_DAY": "Closing day",
"CLOSING_DAY_HINT": "1 to 31; moved to the last day of shorter months. Empty = no target.",
"AUTO_CLOSE_DELAY": "Automatic closing after (days)",
"AUTO_CLOSE_DELAY_HINT": "0 to 60; empty = no automatic closing.",
"CLOSING_NONE": "Not set",
"AUTO_CLOSE_OFF": "Off",
"AUTO_CLOSE_DAYS": "{{days}} day(s) after the target",
"CLOSING_EXAMPLE": "{{month}}: target {{target}}",
"CLOSING_EXAMPLE_AUTO": "{{month}}: target {{target}}, automatic closing the night after {{auto}}",
"EDIT_CLOSING": "Edit closing",
"SAVE_CLOSING": "Save"
```

- [ ] **Step 3 : carte et pop-up** — dans le gabarit de `leave-settings-admin.component.ts`, dans `@case ('period')`, juste avant la balise fermante `</div>` de `<div class="ls-grid">` (après la carte « TIMELINE »), insérer :

```html
          <daf-section-card
            [title]="'PAYROLL.LEAVE_SETTINGS.CLOSING_CARD_TITLE' | translate"
            [hint]="'PAYROLL.LEAVE_SETTINGS.CLOSING_HINT' | translate"
            [help]="'PAYROLL.LEAVE_SETTINGS.CLOSING_HELP' | translate">
            <div class="ls-card">
              <dl class="ls-facts">
                <div class="ls-fact">
                  <dt>{{ 'PAYROLL.LEAVE_SETTINGS.CLOSING_DAY' | translate }}</dt>
                  <dd>{{ s.closingDay ?? ('PAYROLL.LEAVE_SETTINGS.CLOSING_NONE' | translate) }}</dd>
                </div>
                <div class="ls-fact">
                  <dt>{{ 'PAYROLL.LEAVE_SETTINGS.AUTO_CLOSE_DELAY' | translate }}</dt>
                  <dd>{{ s.autoCloseDelayDays == null
                        ? ('PAYROLL.LEAVE_SETTINGS.AUTO_CLOSE_OFF' | translate)
                        : ('PAYROLL.LEAVE_SETTINGS.AUTO_CLOSE_DAYS' | translate: { days: s.autoCloseDelayDays }) }}</dd>
                </div>
                @if (closingExampleText(s.closingDay, s.autoCloseDelayDays); as ex) {
                  <div class="ls-fact">
                    <dt>{{ 'PAYROLL.LEAVE_SETTINGS.FACT_CURRENT' | translate }}</dt>
                    <dd class="ls-fact__strong">{{ ex }}</dd>
                  </div>
                }
              </dl>
              @if (canEditClosing()) {
                <div class="ls-card__actions">
                  <daf-button
                    [label]="'PAYROLL.LEAVE_SETTINGS.EDIT_CLOSING' | translate"
                    variant="teal"
                    [options]="{ iconStart: 'edit', size: 'sm' }"
                    (onClick)="openClosing()" />
                </div>
              }
            </div>
          </daf-section-card>
```

et, après le `</ng-template>` de `#periodTpl`, ajouter la pop-up :

```html
    <!-- Pop-up : clôture mensuelle (jour objectif, délai de clôture automatique) -->
    <ng-template #closingTpl>
      <div class="ls-modal">
        <div class="ls-days">
          <daf-form-field
            [value]="closingDayDraft() ?? ''"
            [options]="{ type: 'number', align: 'end', fullWidth: true,
                         label: ('PAYROLL.LEAVE_SETTINGS.CLOSING_DAY' | translate),
                         hint: ('PAYROLL.LEAVE_SETTINGS.CLOSING_DAY_HINT' | translate) }"
            (valueChange)="closingDayDraft.set(toNumber($event)); closingError.set(null)" />
          <daf-form-field
            [value]="autoDelayDraft() ?? ''"
            [options]="{ type: 'number', align: 'end', fullWidth: true,
                         label: ('PAYROLL.LEAVE_SETTINGS.AUTO_CLOSE_DELAY' | translate),
                         hint: ('PAYROLL.LEAVE_SETTINGS.AUTO_CLOSE_DELAY_HINT' | translate) }"
            (valueChange)="autoDelayDraft.set(toNumber($event)); closingError.set(null)" />
        </div>
        @if (closingExampleText(closingDayDraft(), autoDelayDraft()); as ex) {
          <p class="ls-example">{{ ex }}</p>
        }
        @if (closingError()) {
          <div class="admin-error-banner" role="alert">{{ closingError() }}</div>
        }
        <app-admin-modal-footer
          [saveLabel]="'PAYROLL.LEAVE_SETTINGS.SAVE_CLOSING' | translate"
          [cancelLabel]="'PAYROLL.LEAVE_SETTINGS.RESET_PERIOD' | translate"
          [saving]="saving()"
          (save)="saveClosing()"
          (cancel)="closingModal?.close()" />
      </div>
    </ng-template>
```

Vérifier le nom réel de l'événement de sortie de `daf-form-field` dans un autre usage du fichier (ex. pop-up des majorations `daysTpl`) et l'utiliser à la place de `valueChange` s'il diffère.

- [ ] **Step 4 : code du composant** — dans la classe, ajouter l'import `PAYROLL_CLOSE_PERIOD_PERMISSIONS` (depuis `payroll-nav`) et `autoCloseExample` (depuis `../../period-closure/period-closure.util`), puis, après `savePeriod()` :

```ts
  // ── Clôture mensuelle (V46) ──────────────────────────────────────────────

  readonly canEditClosing = computed(() =>
    PAYROLL_CLOSE_PERIOD_PERMISSIONS.some(code => this.userStore.hasPermission(code)));
  readonly closingDayDraft = signal<number | null>(null);
  readonly autoDelayDraft = signal<number | null>(null);
  readonly closingError = signal<string | null>(null);
  private readonly closingTpl = viewChild.required<TemplateRef<unknown>>('closingTpl');
  closingModal: ModalRef | null = null;

  /** « Novembre 2026 : objectif le 25/11/2026, clôture automatique dans la nuit suivant le 30/11/2026 ». */
  closingExampleText(day: number | null, delay: number | null): string | null {
    const now = new Date();
    const ex = autoCloseExample(day, delay, now.getFullYear(), now.getMonth() + 1);
    if (!ex) return null;
    const fmt = (iso: string) => new Date(iso + 'T00:00:00').toLocaleDateString(this.locale());
    const month = now.toLocaleDateString(this.locale(), { month: 'long', year: 'numeric' });
    const label = month.charAt(0).toUpperCase() + month.slice(1);
    return ex.autoClose
      ? this.t('PAYROLL.LEAVE_SETTINGS.CLOSING_EXAMPLE_AUTO', { month: label, target: fmt(ex.target), auto: fmt(ex.autoClose) })
      : this.t('PAYROLL.LEAVE_SETTINGS.CLOSING_EXAMPLE', { month: label, target: fmt(ex.target) });
  }

  openClosing(): void {
    const s = this.settings();
    this.closingDayDraft.set(s?.closingDay ?? null);
    this.autoDelayDraft.set(s?.autoCloseDelayDays ?? null);
    this.closingError.set(null);
    this.closingModal = this.modal.open({
      title: this.t('PAYROLL.LEAVE_SETTINGS.CLOSING_CARD_TITLE'),
      icon: 'event_available',
      body: this.closingTpl(),
      size: 'md',
      closeOnBackdrop: false,
    });
  }

  saveClosing(): void {
    const id = this.paysId();
    if (id == null || this.saving()) return;
    this.saving.set(true);
    this.closingError.set(null);
    this.api.saveLeaveClosing(id, this.closingDayDraft(), this.autoDelayDraft()).subscribe({
      next: s => { this.saving.set(false); this.apply(s); this.closingModal?.close(); },
      error: err => { this.saving.set(false); this.closingError.set(errorText(err) ?? this.t('PAYROLL.ADMIN.ERROR')); },
    });
  }
```
Ajouter au bloc `styles` : `.ls-example { margin: 0; color: var(--daf-text-muted, #5b6b73); }`.

- [ ] **Step 5 : vérifier la compilation**

```bash
cd /c/Temp/payf-close && npx tsc -p tsconfig.app.json --noEmit && npx ng build --configuration development 2>&1 | tail -15
```
Attendu : aucune erreur. Puis **annuler** toute modification de `tsconfig.federation.json` éventuellement réécrit par le build : `git checkout -- tsconfig.federation.json 2>/dev/null; git status --short`.

- [ ] **Step 6 : commit**

```bash
cd /c/Temp/payf-close && git add src/app/core/payroll-nav.ts src/app/modules/parameter-sets/admin/leave-settings-admin.component.ts public/i18n/fr.json public/i18n/en.json && git commit -m "feat(period-closure): « Clôture mensuelle » card in Absences et période de paie

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 13 : Front — page « Clôture de paie »

**Files:**
- Create: `C:/Temp/payf-close/src/app/modules/period-closure/period-closure.routes.ts`
- Create: `C:/Temp/payf-close/src/app/modules/period-closure/period-closure.component.ts`
- Modify: `C:/Temp/payf-close/src/app/core/payroll-nav.ts` (entrée de menu)
- Modify: `C:/Temp/payf-close/src/app/app.routes.ts`
- Modify: `C:/Temp/payf-close/public/i18n/fr.json`, `en.json`

- [ ] **Step 1 : route**

```ts
import { Routes } from '@angular/router';

/** `/payroll/period-closure` — gated on PAYROLL_PERIOD_CLOSURE_VIEW_PERMISSIONS in app.routes. */
export const PERIOD_CLOSURE_ROUTES: Routes = [
  {
    path: '',
    loadComponent: () => import('./period-closure.component').then(m => m.PeriodClosureComponent),
  },
];
```

Dans `app.routes.ts`, importer `PAYROLL_PERIOD_CLOSURE_VIEW_PERMISSIONS` depuis `./core/payroll-nav` et ajouter, juste après le bloc `salary-advances` :

```ts
      {
        path: 'period-closure',
        canActivate: [permissionGuard],
        data: { permissions: PAYROLL_PERIOD_CLOSURE_VIEW_PERMISSIONS },
        loadChildren: () =>
          import('./modules/period-closure/period-closure.routes').then(m => m.PERIOD_CLOSURE_ROUTES),
      },
```

- [ ] **Step 2 : entrée de menu** — dans `PAYROLL_NAV_DEFS`, groupe `pay`, après l'entrée `engine-results` :

```ts
      {
        id:          'period-closure',
        labelKey:    'PAYROLL.layout.NAV.PERIOD_CLOSURE',
        icon:        'event_available',
        route:       'period-closure',
        permissions: PAYROLL_PERIOD_CLOSURE_VIEW_PERMISSIONS,
      },
```
(Déplacer la déclaration des constantes `PAYROLL_PERIOD_CLOSURE_*` au-dessus de `PAYROLL_NAV_DEFS` si elles se trouvent après.)

- [ ] **Step 3 : traductions** — `fr.json` : sous `PAYROLL.layout.NAV` ajouter `"PERIOD_CLOSURE": "Clôture de paie"` ; sous l'objet de descriptions des cartes d'accueil qui contient `"SALARY_ADVANCES": "…"` (même objet que `"ENGINE_RESULTS": "Browse payroll calculation results."` en anglais) ajouter `"PERIOD_CLOSURE": "Clôturer les mois de paie et suivre les échéances."` ; et un nouvel objet racine sous `PAYROLL` :

```json
"PERIOD_CLOSURE": {
  "TITLE": "Clôture de paie",
  "SUBTITLE": "Un mois clôturé ne peut plus être recalculé. La réouverture demande un motif.",
  "YEAR": "Année",
  "NO_PAYS": "Choisissez un pays dans la barre du haut.",
  "COL_MONTH": "Mois",
  "COL_TARGET": "Date objectif",
  "COL_AUTO": "Clôture auto prévue",
  "COL_STATE": "État",
  "COL_CLOSED": "Clôturé par / le",
  "COL_RESULTS": "Salariés calculés",
  "SOURCE_RULE": "règle du pays",
  "SOURCE_OVERRIDE": "propre au mois",
  "NONE": "—",
  "SUSPENDED": "suspendue (mois rouvert)",
  "AUTO": "automatiquement",
  "STATE": {
    "CLOSED": "Clôturé",
    "OVERDUE_NOT_CALCULATED": "En retard — paie non calculée",
    "OVERDUE": "En retard",
    "DUE_SOON": "Bientôt",
    "OPEN": "Ouvert"
  },
  "ACTION_CLOSE": "Clôturer",
  "ACTION_REOPEN": "Rouvrir",
  "ACTION_HISTORY": "Historique",
  "ACTION_DATE": "Changer la date",
  "CLOSE_TITLE": "Clôturer {{month}}",
  "CLOSE_TEXT": "Le calcul de paie de ce mois sera refusé tant qu'il n'est pas rouvert.",
  "CLOSE_NO_RESULTS": "Aucun résultat de paie pour ce mois. Je confirme vouloir le clôturer quand même.",
  "REOPEN_TITLE": "Rouvrir {{month}}",
  "REOPEN_REASON": "Motif de la réouverture",
  "REOPEN_REASON_HINT": "Obligatoire, 10 à 500 caractères. Conservé dans l'historique.",
  "REASON_TOO_SHORT": "Le motif doit faire au moins 10 caractères.",
  "REASON_TOO_LONG": "Le motif ne doit pas dépasser 500 caractères.",
  "DATE_TITLE": "Date de clôture de {{month}}",
  "DATE_LABEL": "Date propre au mois",
  "DATE_HINT": "Vide = revenir à la règle du pays.",
  "SAVE": "Enregistrer",
  "CONFIRM_CLOSE": "Clôturer",
  "CONFIRM_REOPEN": "Rouvrir",
  "CANCEL": "Annuler",
  "HISTORY_TITLE": "Historique de {{month}}",
  "HISTORY_EMPTY": "Aucun événement.",
  "EVENT": {
    "CLOSED": "Clôturé",
    "AUTO_CLOSED": "Clôturé automatiquement",
    "REOPENED": "Rouvert",
    "DATE_CHANGED": "Date modifiée"
  },
  "LOAD_ERROR": "Impossible de charger les mois de paie."
}
```
`en.json` : mêmes clés, traduites (`"PERIOD_CLOSURE": "Payroll closing"` dans NAV ; `"TITLE": "Payroll closing"`, `"SUBTITLE": "A closed month can no longer be recalculated. Reopening requires a reason."`, états « Closed / Overdue — payroll not calculated / Overdue / Due soon / Open », actions « Close / Reopen / History / Change date », etc.).

- [ ] **Step 4 : composant** — s'inspirer de `modules/salary-advances/salary-advances.component.ts` pour l'en-tête de page et des tableaux de `leave-settings-admin.component.ts` (`daf-data-table`, `TableConfig`, `BadgeCell`, `ModalService`). Code :

```ts
import { ChangeDetectionStrategy, Component, TemplateRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  ButtonComponent, DafCellDirective, DataTableComponent, FormFieldComponent, ModalService, SelectComponent,
  type BadgeCell, type ModalRef, type SelectOption, type TableColumn, type TableConfig, type TableRow,
} from '@khalilrebhiitec/daf360';
import {
  PayrollApiService, type PeriodClosureEventDto, type PeriodClosureMonthDto,
} from '../../core/payroll-api.service';
import { CountryPickerService } from '../../core/country-picker.service';
import { PeriodClosureLookupService } from '../../core/period-closure-lookup.service';
import { PAYROLL_CLOSE_PERIOD_PERMISSIONS, PAYROLL_REOPEN_PERIOD_PERMISSIONS } from '../../core/payroll-nav';
import { UserStore } from '../../core/user.store';
import { reasonError, stateVariant } from './period-closure.util';

/**
 * Paie › Clôture de paie (V46). Le pays est celui de la barre du haut (CountryPickerService),
 * l'année se choisit ici. Un tableau des 12 mois : date objectif, clôture automatique prévue,
 * état, auteur ; actions selon les permissions (clôturer, rouvrir avec motif, date, historique).
 */
@Component({
  selector: 'app-period-closure',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TranslatePipe, ButtonComponent, DafCellDirective, DataTableComponent, FormFieldComponent, SelectComponent],
  template: `
    <div class="pc-page">
      <header class="pc-head">
        <div>
          <h1 class="pc-title">{{ 'PAYROLL.PERIOD_CLOSURE.TITLE' | translate }}</h1>
          <p class="pc-sub">{{ 'PAYROLL.PERIOD_CLOSURE.SUBTITLE' | translate }}</p>
        </div>
        <daf-select [options]="yearOptions()" [selected]="['' + year()]"
          [config]="{ label: ('PAYROLL.PERIOD_CLOSURE.YEAR' | translate) }"
          (selectedChange)="year.set(+$event[0])" />
      </header>

      @if (!paysId()) {
        <p class="pc-empty">{{ 'PAYROLL.PERIOD_CLOSURE.NO_PAYS' | translate }}</p>
      } @else if (loadError()) {
        <div class="admin-error-banner" role="alert">{{ loadError() }}</div>
      } @else {
        <div class="pc-table">
          <daf-data-table [columns]="columns()" [rows]="rows()" [config]="tableConfig()">
            <ng-template [dafCell]="'target'" let-row>
              <span class="pc-date">
                <span>{{ row['target'] }}</span>
                @if (row['targetSource']) { <span class="pc-muted">{{ row['targetSource'] }}</span> }
              </span>
            </ng-template>
          </daf-data-table>
        </div>
        @if (actionError()) {
          <div class="admin-error-banner" role="alert">{{ actionError() }}</div>
        }
      }
    </div>

    <ng-template #closeTpl>
      <div class="pc-modal">
        <p>{{ 'PAYROLL.PERIOD_CLOSURE.CLOSE_TEXT' | translate }}</p>
        @if (selected()?.resultCount === 0) {
          <label class="pc-check">
            <input type="checkbox" [checked]="confirmNoResults()" (change)="confirmNoResults.set($any($event.target).checked)" />
            {{ 'PAYROLL.PERIOD_CLOSURE.CLOSE_NO_RESULTS' | translate }}
          </label>
        }
        @if (modalError()) { <div class="admin-error-banner" role="alert">{{ modalError() }}</div> }
        <div class="pc-actions">
          <daf-button [label]="'PAYROLL.PERIOD_CLOSURE.CANCEL' | translate" variant="secondary" (onClick)="modalRef?.close()" />
          <daf-button [label]="'PAYROLL.PERIOD_CLOSURE.CONFIRM_CLOSE' | translate" variant="teal"
            [options]="{ disabled: busy() || (selected()?.resultCount === 0 && !confirmNoResults()) }"
            (onClick)="confirmClose()" />
        </div>
      </div>
    </ng-template>

    <ng-template #reopenTpl>
      <div class="pc-modal">
        <label class="pc-label" for="pc-reason">{{ 'PAYROLL.PERIOD_CLOSURE.REOPEN_REASON' | translate }}</label>
        <textarea id="pc-reason" class="pc-textarea" rows="4" maxlength="500"
          [value]="reason()" (input)="reason.set($any($event.target).value); modalError.set(null)"></textarea>
        <small class="pc-muted">{{ 'PAYROLL.PERIOD_CLOSURE.REOPEN_REASON_HINT' | translate }}</small>
        @if (modalError()) { <div class="admin-error-banner" role="alert">{{ modalError() }}</div> }
        <div class="pc-actions">
          <daf-button [label]="'PAYROLL.PERIOD_CLOSURE.CANCEL' | translate" variant="secondary" (onClick)="modalRef?.close()" />
          <daf-button [label]="'PAYROLL.PERIOD_CLOSURE.CONFIRM_REOPEN' | translate" variant="teal"
            [options]="{ disabled: busy() }" (onClick)="confirmReopen()" />
        </div>
      </div>
    </ng-template>

    <ng-template #dateTpl>
      <div class="pc-modal">
        <label class="pc-label" for="pc-date">{{ 'PAYROLL.PERIOD_CLOSURE.DATE_LABEL' | translate }}</label>
        <input id="pc-date" class="pc-input" type="date" [value]="dateDraft() ?? ''"
          (input)="dateDraft.set($any($event.target).value || null); modalError.set(null)" />
        <small class="pc-muted">{{ 'PAYROLL.PERIOD_CLOSURE.DATE_HINT' | translate }}</small>
        @if (modalError()) { <div class="admin-error-banner" role="alert">{{ modalError() }}</div> }
        <div class="pc-actions">
          <daf-button [label]="'PAYROLL.PERIOD_CLOSURE.CANCEL' | translate" variant="secondary" (onClick)="modalRef?.close()" />
          <daf-button [label]="'PAYROLL.PERIOD_CLOSURE.SAVE' | translate" variant="teal"
            [options]="{ disabled: busy() }" (onClick)="confirmDate()" />
        </div>
      </div>
    </ng-template>

    <ng-template #historyTpl>
      <div class="pc-modal">
        @if (!history().length) {
          <p class="pc-muted">{{ 'PAYROLL.PERIOD_CLOSURE.HISTORY_EMPTY' | translate }}</p>
        } @else {
          <ul class="pc-history">
            @for (e of history(); track e.id) {
              <li>
                <strong>{{ ('PAYROLL.PERIOD_CLOSURE.EVENT.' + e.eventType) | translate }}</strong>
                — {{ dateTime(e.createdAt) }}{{ e.actorName ? ' — ' + e.actorName : '' }}
                @if (e.reason) { <div class="pc-reason">« {{ e.reason }} »</div> }
                @if (e.eventType === 'DATE_CHANGED') {
                  <div class="pc-muted">{{ day(e.oldDate) }} → {{ day(e.newDate) }}</div>
                }
              </li>
            }
          </ul>
        }
      </div>
    </ng-template>
  `,
  styles: [`
    .pc-page { display: flex; flex-direction: column; gap: 16px; padding: 16px 24px; }
    .pc-head { display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; flex-wrap: wrap; }
    .pc-title { margin: 0; font-size: 1.4rem; }
    .pc-sub, .pc-muted { margin: 0; color: var(--daf-text-muted, #5b6b73); font-size: .85rem; }
    .pc-date { display: flex; flex-direction: column; }
    .pc-modal { display: flex; flex-direction: column; gap: 12px; }
    .pc-actions { display: flex; justify-content: flex-end; gap: 8px; }
    .pc-textarea, .pc-input { width: 100%; font: inherit; padding: 8px; border: 1px solid var(--daf-border, #d5dde1); border-radius: 6px; }
    .pc-check { display: flex; gap: 8px; align-items: flex-start; }
    .pc-history { margin: 0; padding-left: 18px; display: flex; flex-direction: column; gap: 8px; }
    .pc-reason { font-style: italic; }
  `],
})
export class PeriodClosureComponent {
  private readonly api = inject(PayrollApiService);
  private readonly lookup = inject(PeriodClosureLookupService);
  private readonly translate = inject(TranslateService);
  private readonly userStore = inject(UserStore);
  private readonly modal = inject(ModalService);
  private readonly countries = inject(CountryPickerService);

  readonly paysId = computed(() => {
    const id = this.countries.activeCountry();
    return id == null || id === '' ? null : Number(id);
  });
  readonly year = signal(new Date().getFullYear());
  readonly months = signal<PeriodClosureMonthDto[]>([]);
  readonly loadError = signal<string | null>(null);
  readonly actionError = signal<string | null>(null);
  readonly modalError = signal<string | null>(null);
  readonly busy = signal(false);
  readonly selected = signal<PeriodClosureMonthDto | null>(null);
  readonly confirmNoResults = signal(false);
  readonly reason = signal('');
  readonly dateDraft = signal<string | null>(null);
  readonly history = signal<PeriodClosureEventDto[]>([]);
  modalRef: ModalRef | null = null;

  private readonly closeTpl = viewChild.required<TemplateRef<unknown>>('closeTpl');
  private readonly reopenTpl = viewChild.required<TemplateRef<unknown>>('reopenTpl');
  private readonly dateTpl = viewChild.required<TemplateRef<unknown>>('dateTpl');
  private readonly historyTpl = viewChild.required<TemplateRef<unknown>>('historyTpl');

  readonly canClose = computed(() => PAYROLL_CLOSE_PERIOD_PERMISSIONS.some(c => this.userStore.hasPermission(c)));
  readonly canReopen = computed(() => PAYROLL_REOPEN_PERIOD_PERMISSIONS.some(c => this.userStore.hasPermission(c)));

  readonly yearOptions = computed<SelectOption[]>(() => {
    const now = new Date().getFullYear();
    return [now - 2, now - 1, now, now + 1].map(y => ({ value: '' + y, label: '' + y }));
  });

  private readonly reload = effect(() => {
    const id = this.paysId(), y = this.year();
    untracked(() => this.load(id, y));
  });

  private t(key: string, params?: Record<string, unknown>): string {
    this.translate.currentLang();
    return this.translate.instant(key, params);
  }
  private locale(): string { return this.translate.currentLang() === 'en' ? 'en-GB' : 'fr-FR'; }
  day(iso: string | null): string {
    return iso ? new Date(iso + 'T00:00:00').toLocaleDateString(this.locale()) : this.t('PAYROLL.PERIOD_CLOSURE.NONE');
  }
  dateTime(iso: string): string { return new Date(iso).toLocaleString(this.locale()); }
  private monthLabel(m: number): string {
    const s = new Date(this.year(), m - 1, 1).toLocaleDateString(this.locale(), { month: 'long', year: 'numeric' });
    return s.charAt(0).toUpperCase() + s.slice(1);
  }

  readonly columns = computed<TableColumn[]>(() => [
    { key: 'month',   label: this.t('PAYROLL.PERIOD_CLOSURE.COL_MONTH') },
    { key: 'target',  label: this.t('PAYROLL.PERIOD_CLOSURE.COL_TARGET') },
    { key: 'auto',    label: this.t('PAYROLL.PERIOD_CLOSURE.COL_AUTO') },
    { key: 'state',   label: this.t('PAYROLL.PERIOD_CLOSURE.COL_STATE'), type: 'badge' },
    { key: 'closed',  label: this.t('PAYROLL.PERIOD_CLOSURE.COL_CLOSED') },
    { key: 'results', label: this.t('PAYROLL.PERIOD_CLOSURE.COL_RESULTS'), align: 'end' },
  ] as TableColumn[]);

  readonly rows = computed<TableRow[]>(() => this.months().map(m => ({
    month: this.monthLabel(m.month),
    target: this.day(m.targetDate),
    targetSource: m.targetDateSource === 'NONE' ? ''
      : this.t(m.targetDateSource === 'OVERRIDE' ? 'PAYROLL.PERIOD_CLOSURE.SOURCE_OVERRIDE' : 'PAYROLL.PERIOD_CLOSURE.SOURCE_RULE'),
    auto: m.autoCloseSuspended ? this.t('PAYROLL.PERIOD_CLOSURE.SUSPENDED') : this.day(m.autoCloseDate),
    state: { label: this.t('PAYROLL.PERIOD_CLOSURE.STATE.' + m.state),
             options: { variant: stateVariant(m.state), size: 'sm' } } satisfies BadgeCell,
    closed: m.status === 'CLOSED'
      ? `${m.closedAuto ? this.t('PAYROLL.PERIOD_CLOSURE.AUTO') : (m.closedByName ?? '')} — ${m.closedAt ? this.dateTime(m.closedAt) : ''}`
      : this.t('PAYROLL.PERIOD_CLOSURE.NONE'),
    results: m.resultCount,
    _source: m,
  })));

  readonly tableConfig = computed<TableConfig>(() => ({
    hoverable: true,
    rowId: row => (row['_source'] as PeriodClosureMonthDto).month,
    actions: [
      { id: 'close', icon: 'lock', tooltip: this.t('PAYROLL.PERIOD_CLOSURE.ACTION_CLOSE'),
        visible: (row: TableRow) => this.canClose() && (row['_source'] as PeriodClosureMonthDto).status === 'OPEN',
        onClick: (row: TableRow) => this.openClose(row['_source'] as PeriodClosureMonthDto) },
      { id: 'reopen', icon: 'lock_open', tooltip: this.t('PAYROLL.PERIOD_CLOSURE.ACTION_REOPEN'),
        visible: (row: TableRow) => this.canReopen() && (row['_source'] as PeriodClosureMonthDto).status === 'CLOSED',
        onClick: (row: TableRow) => this.openReopen(row['_source'] as PeriodClosureMonthDto) },
      { id: 'date', icon: 'edit_calendar', tooltip: this.t('PAYROLL.PERIOD_CLOSURE.ACTION_DATE'),
        visible: (row: TableRow) => this.canClose() && (row['_source'] as PeriodClosureMonthDto).status === 'OPEN',
        onClick: (row: TableRow) => this.openDate(row['_source'] as PeriodClosureMonthDto) },
      { id: 'history', icon: 'history', tooltip: this.t('PAYROLL.PERIOD_CLOSURE.ACTION_HISTORY'),
        onClick: (row: TableRow) => this.openHistory(row['_source'] as PeriodClosureMonthDto) },
    ],
  }) as TableConfig);

  private seq = 0;
  private load(id: number | null, year: number): void {
    const s = ++this.seq;
    this.months.set([]);
    this.loadError.set(null);
    if (id == null) return;
    this.api.getPeriodClosures(id, year).subscribe({
      next: list => { if (s === this.seq) this.months.set(list); },
      error: err => { if (s === this.seq) this.loadError.set(errorText(err) ?? this.t('PAYROLL.PERIOD_CLOSURE.LOAD_ERROR')); },
    });
  }

  private replace(m: PeriodClosureMonthDto): void {
    this.months.update(list => list.map(x => (x.month === m.month ? m : x)));
    const id = this.paysId();
    if (id != null) this.lookup.forget(id, this.year());
  }

  private open(tpl: TemplateRef<unknown>, title: string, icon: string): void {
    this.modalError.set(null);
    this.modalRef = this.modal.open({ title, icon, body: tpl, size: 'md', closeOnBackdrop: false });
  }

  openClose(m: PeriodClosureMonthDto): void {
    this.selected.set(m);
    this.confirmNoResults.set(false);
    this.open(this.closeTpl(), this.t('PAYROLL.PERIOD_CLOSURE.CLOSE_TITLE', { month: this.monthLabel(m.month) }), 'lock');
  }
  openReopen(m: PeriodClosureMonthDto): void {
    this.selected.set(m);
    this.reason.set('');
    this.open(this.reopenTpl(), this.t('PAYROLL.PERIOD_CLOSURE.REOPEN_TITLE', { month: this.monthLabel(m.month) }), 'lock_open');
  }
  openDate(m: PeriodClosureMonthDto): void {
    this.selected.set(m);
    this.dateDraft.set(m.targetDateSource === 'OVERRIDE' ? m.targetDate : null);
    this.open(this.dateTpl(), this.t('PAYROLL.PERIOD_CLOSURE.DATE_TITLE', { month: this.monthLabel(m.month) }), 'edit_calendar');
  }
  openHistory(m: PeriodClosureMonthDto): void {
    const id = this.paysId();
    if (id == null) return;
    this.history.set([]);
    this.api.getPeriodClosureEvents(id, this.year(), m.month).subscribe({
      next: list => this.history.set(list),
      error: err => this.actionError.set(errorText(err) ?? this.t('PAYROLL.PERIOD_CLOSURE.LOAD_ERROR')),
    });
    this.open(this.historyTpl(), this.t('PAYROLL.PERIOD_CLOSURE.HISTORY_TITLE', { month: this.monthLabel(m.month) }), 'history');
  }

  confirmClose(): void {
    const id = this.paysId(), m = this.selected();
    if (id == null || !m || this.busy()) return;
    this.busy.set(true);
    this.api.closePeriod(id, this.year(), m.month, this.confirmNoResults()).subscribe({
      next: v => { this.busy.set(false); this.replace(v); this.modalRef?.close(); },
      error: err => { this.busy.set(false); this.modalError.set(errorText(err) ?? this.t('PAYROLL.PERIOD_CLOSURE.LOAD_ERROR')); },
    });
  }
  confirmReopen(): void {
    const id = this.paysId(), m = this.selected();
    if (id == null || !m || this.busy()) return;
    const err = reasonError(this.reason());
    if (err) { this.modalError.set(this.t('PAYROLL.PERIOD_CLOSURE.REASON_' + err)); return; }
    this.busy.set(true);
    this.api.reopenPeriod(id, this.year(), m.month, this.reason().trim()).subscribe({
      next: v => { this.busy.set(false); this.replace(v); this.modalRef?.close(); },
      error: e => { this.busy.set(false); this.modalError.set(errorText(e) ?? this.t('PAYROLL.PERIOD_CLOSURE.LOAD_ERROR')); },
    });
  }
  confirmDate(): void {
    const id = this.paysId(), m = this.selected();
    if (id == null || !m || this.busy()) return;
    this.busy.set(true);
    this.api.setPeriodClosingDate(id, this.year(), m.month, this.dateDraft()).subscribe({
      next: v => { this.busy.set(false); this.replace(v); this.modalRef?.close(); },
      error: e => { this.busy.set(false); this.modalError.set(errorText(e) ?? this.t('PAYROLL.PERIOD_CLOSURE.LOAD_ERROR')); },
    });
  }
}

function errorText(err: unknown): string | null {
  const body = (err as { error?: { detail?: string; message?: string } } | null)?.error;
  return body?.detail ?? body?.message ?? null;
}
```

**Adapter aux API réelles de la lib** (vérifier avant de compiler, ne pas deviner) :
- `TableColumn` : nom exact des propriétés de type badge et d'alignement (voir les colonnes de `leave-settings-admin.component.ts` et `engine-results-list.component.ts`).
- `TableConfig.actions` : nom exact de la propriété de visibilité par ligne (`visible`, `hidden`, `condition`…). Si aucune n'existe, construire `actions` par ligne autrement (ex. une colonne `[dafCell]="'actions'"` avec des `daf-button` conditionnés par `@if`), comme dans un autre écran de la Paie qui a des actions conditionnelles.
- `CountryPickerService.activeCountry()` : type réel (nombre ou chaîne) ; s'aligner sur `salary-advances.component.ts`.
- `daf-select` (`selectedChange` renvoie un tableau de chaînes, comme dans `leave-settings-admin`).

- [ ] **Step 5 : vérifier la compilation**

```bash
cd /c/Temp/payf-close && npx tsc -p tsconfig.app.json --noEmit && npx ng build --configuration development 2>&1 | tail -15; git checkout -- tsconfig.federation.json 2>/dev/null; git status --short
```
Attendu : aucune erreur ; seuls les fichiers de cette tâche modifiés.

- [ ] **Step 6 : commit**

```bash
cd /c/Temp/payf-close && git add src/app/modules/period-closure/period-closure.routes.ts src/app/modules/period-closure/period-closure.component.ts src/app/core/payroll-nav.ts src/app/app.routes.ts public/i18n/fr.json public/i18n/en.json && git commit -m "feat(period-closure): « Clôture de paie » page — 12 months, close, reopen, date, history

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 14 : Front — blocage des deux formulaires « Calculer la paie »

**Files:**
- Modify: `C:/Temp/payf-close/src/app/modules/engine-results/engine-results.component.ts` + `.html`
- Modify: `C:/Temp/payf-close/src/app/modules/engine-results/engine-results-list.component.ts` + `.html`
- Modify: `public/i18n/fr.json`, `en.json`

- [ ] **Step 1 : traductions** — sous `PAYROLL.ENGINE_RESULTS` :
  - fr : `"MONTH_CLOSED": "Ce mois est clôturé (le {{date}}{{by}}). Rouvrez-le dans Paie › Clôture de paie pour recalculer."`, `"MONTH_CLOSED_BY": " par {{name}}"`, `"MONTH_CLOSED_AUTO": " automatiquement"`
  - en : `"MONTH_CLOSED": "This month is closed ({{date}}{{by}}). Reopen it in Payroll › Payroll closing to recalculate."`, `"MONTH_CLOSED_BY": " by {{name}}"`, `"MONTH_CLOSED_AUTO": " automatically"`

- [ ] **Step 2 : formulaire individuel (`engine-results.component.ts`)** — injecter `PeriodClosureLookupService` et ajouter près des signaux `calc*` :

```ts
  private readonly closureLookup = inject(PeriodClosureLookupService);
  /** Le mois choisi dans la pop-up est clôturé (V46) : texte du bandeau, sinon null. */
  readonly calcClosedText = signal<string | null>(null);
  private closedSeq = 0;
  private readonly watchClosed = effect(() => {
    const open = this.calcOpen(), paysId = this.calcPaysId(), year = this.calcYear(), month = this.calcMonth();
    untracked(() => {
      const seq = ++this.closedSeq;
      this.calcClosedText.set(null);
      if (!open || !paysId) return;
      this.closureLookup.month(paysId, year, month).subscribe(m => {
        if (seq !== this.closedSeq || !m || m.status !== 'CLOSED') return;
        this.calcClosedText.set(closedText(m, k => this.t(k.key, k.params), this.translate.currentLang()));
      });
    });
  });
```
et, dans `submitCalc()`, juste après `if (this.calcRunning()) return;` :
```ts
    if (this.calcClosedText()) { this.calcError.set(this.calcClosedText()); return; }
```
Dans `canCalc` (computed existant), ajouter la condition `&& !this.calcClosedText()`.

Ajouter, dans un nouveau fichier partagé `src/app/modules/period-closure/closed-text.ts` (importé par les deux composants) :
```ts
import type { PeriodClosureMonthDto } from '../../core/payroll-api.service';

/** « Ce mois est clôturé (le 05/11/2026 par X). Rouvrez-le … » — bandeau des pop-up de calcul. */
export function closedText(m: PeriodClosureMonthDto,
                           t: (k: { key: string; params?: Record<string, unknown> }) => string,
                           lang: string | undefined): string {
  const date = m.closedAt ? new Date(m.closedAt).toLocaleDateString(lang === 'en' ? 'en-GB' : 'fr-FR') : '';
  const by = m.closedAuto
    ? t({ key: 'PAYROLL.ENGINE_RESULTS.MONTH_CLOSED_AUTO' })
    : m.closedByName ? t({ key: 'PAYROLL.ENGINE_RESULTS.MONTH_CLOSED_BY', params: { name: m.closedByName } }) : '';
  return t({ key: 'PAYROLL.ENGINE_RESULTS.MONTH_CLOSED', params: { date, by } });
}
```

Dans `engine-results.component.html`, dans le gabarit de la pop-up « Calculer la paie » (commentaire `Formulaire « Calculer la paie » (pop-up)`), juste sous les sélecteurs de mois et d'année :
```html
@if (calcClosedText()) {
  <div class="admin-error-banner" role="alert">{{ calcClosedText() }}</div>
}
```
(utiliser la classe de bandeau d'erreur déjà employée dans ce gabarit si elle diffère de `admin-error-banner`).

- [ ] **Step 3 : calcul groupé (`engine-results-list.component.ts`)** — même principe avec `batchPaysId`, `batchYear`, `batchMonth` :

```ts
  private readonly closureLookup = inject(PeriodClosureLookupService);
  readonly batchClosedText = signal<string | null>(null);
  private batchClosedSeq = 0;
  private readonly watchBatchClosed = effect(() => {
    const paysId = this.batchPaysId(), year = this.batchYear(), month = this.batchMonth();
    untracked(() => {
      const seq = ++this.batchClosedSeq;
      this.batchClosedText.set(null);
      if (!paysId) return;
      this.closureLookup.month(paysId, year, month).subscribe(m => {
        if (seq !== this.batchClosedSeq || !m || m.status !== 'CLOSED') return;
        this.batchClosedText.set(closedText(m, k => this.t(k.key, k.params), this.translate.currentLang()));
      });
    });
  });
```
Ajouter `&& !this.batchClosedText()` à la condition qui autorise le lancement (le `computed` vers la ligne 968 qui commence par `return !!this.batchPaysId() && …`), un garde `if (this.batchClosedText()) return;` en tête de `runBatch()`, et le bandeau dans le formulaire « Calculer la paie du pays » de `engine-results-list.component.html` sous le choix du mois.

Si un des composants n'a pas de méthode `t(key, params)`, utiliser `this.translate.instant(key, params)`.

- [ ] **Step 4 : vérifier**

```bash
cd /c/Temp/payf-close && npx tsc -p tsconfig.app.json --noEmit && npx ng test --watch=false && npx ng build --configuration development 2>&1 | tail -10; git checkout -- tsconfig.federation.json 2>/dev/null; git status --short
```
Attendu : compilation OK, tests vitest PASS.

- [ ] **Step 5 : commit**

```bash
cd /c/Temp/payf-close && git add src/app/modules/period-closure/closed-text.ts src/app/modules/engine-results/engine-results.component.ts src/app/modules/engine-results/engine-results.component.html src/app/modules/engine-results/engine-results-list.component.ts src/app/modules/engine-results/engine-results-list.component.html public/i18n/fr.json public/i18n/en.json && git commit -m "feat(period-closure): « Calculer la paie » pop-ups refuse a closed month

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 15 : Vérification de bout en bout en local

Pré-requis : V46 et V167 appliquées en local (Tasks 1-2). Ne rien écrire hors de la base locale.

- [ ] **Step 1 : démarrer le backend Paie du worktree** sur un port libre (ex. 8899) pour ne pas gêner le service déjà lancé :

```bash
cd /c/Temp/pay-close && ./mvnw -q spring-boot:run -Dspring-boot.run.arguments="--server.port=8899 --app.period-closure.auto-enabled=false" 
```
(en arrière-plan ; variables d'environnement DB identiques à celles du service local, sans les afficher.)

- [ ] **Step 2 : jeton local** avec `scratchpad/mint.js` (sub=1) portant `PAYROLL_CLOSE_PERIOD,PAYROLL_REOPEN_PERIOD,PAYROLL_RUN_ENGINE,PAYROLL_VIEW_RESULTS,PAYROLL_SUPER_ADMIN`. Ne jamais afficher le jeton.

- [ ] **Step 3 : scénario API (pays 179)**
  1. `PUT /api/payroll/admin/leave-settings/179/closing {"closingDay":25,"autoCloseDelayDays":5}` → 200, `closingDay=25`.
  2. `GET /api/payroll/period-closures?paysId=179&year=2026` → 12 mois ; octobre `targetDate=2026-10-25`, `state` OVERDUE (ou OVERDUE_NOT_CALCULATED s'il n'y a pas de résultat local).
  3. `POST …/179/2026/10/close {"confirmNoResults":true}` → 200, `status=CLOSED`.
  4. `POST /api/payroll/run` pour un salarié du 179 en 10/2026 → **409** « Le mois 10/2026 est clôturé — rouvrez-le pour recalculer. » ; `POST /api/payroll/run/preview` même corps → 200.
  5. `POST …/reopen {"reason":"court"}` → 400 ; `{"reason":"Test de réouverture locale"}` → 200, `autoCloseSuspended=true`.
  6. `POST /api/payroll/run` → 201 (ou l'erreur métier habituelle sans lien avec la clôture).
  7. `GET …/179/2026/10/events` → REOPENED (avec motif) puis CLOSED.
  8. `PUT …/179/2026/12/closing-date {"date":"2026-12-18"}` → `targetDateSource=OVERRIDE`.

- [ ] **Step 4 : tâche automatique** — avec la base locale : mettre un mois calculé (ex. 09/2026 s'il a des résultats) OPEN et non suspendu, puis appeler `runOnce()` via un test d'intégration jetable ou en relançant le service avec `--app.period-closure.cron="*/30 * * * * *" --app.period-closure.auto-enabled=true` pendant une minute. Vérifier en SQL (lecture locale) : 09/2026 CLOSED `closed_auto=1`, un seul événement AUTO_CLOSED après deux passages ; octobre (suspendu) reste OPEN. Arrêter ensuite ce processus (par son identifiant).

- [ ] **Step 5 : navigateur** — servir le front du worktree (`npx ng serve --port 4215` dans `C:/Temp/payf-close`, en pointant `payrollApiUrl` sur le backend 8899 via un fichier d'environnement local non commité ou la configuration déjà utilisée pour les tests locaux) et vérifier :
  - Administration › Absences et période de paie : carte « Clôture mensuelle », pop-up, phrase d'exemple ;
  - Paie › Clôture de paie : badges, Clôturer (case à cocher sans résultat), Rouvrir (motif court refusé), Changer la date, Historique ;
  - Résultats : pop-up « Calculer la paie » sur un mois clôturé → bandeau + bouton bloqué ; idem pour le calcul groupé.
  Arrêter les serveurs lancés pour la vérification (par leur identifiant). Revenir à la configuration d'origine du front si un fichier a été modifié pour le test.

- [ ] **Step 6 : nettoyage des données de test locales** — remettre la règle et les mois comme avant le test (supprimer les lignes de `payroll_period_closures` / `_events` créées pour 179 et remettre `closing_day`/`auto_close_delay_days` à NULL si l'utilisateur le souhaite ; lui demander avant de supprimer).

- [ ] **Step 7 : bilan** — lister à l'utilisateur : commits par repo (`git log --oneline origin/main..HEAD` dans chaque worktree), tests passés, ce qui a été vérifié dans le navigateur, ordre de déploiement (SQL V46 + V167 → rh-service → payroll-service → payroll-frontend), et rappeler que rien n'est poussé.

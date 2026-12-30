-- ─────────────────────────────────────────────────────────────────────────────
-- Historique des simulations : on n'y garde que ce que l'utilisateur ENREGISTRE.
--
--   simulation_results.is_saved
--       Le simulateur (/payroll/simulator/new) calcule une simulation en brouillon
--       (is_saved = 0) : elle a son id, sa fiche et ses exports, mais n'apparaît pas dans
--       l'historique tant que l'utilisateur n'a pas cliqué « Enregistrer »
--       (POST /api/payroll/simulations/{id}/save). « Ne pas enregistrer » supprime le
--       brouillon (DELETE /api/payroll/simulations/{id}). Les lignes existantes, et toute
--       simulation lancée hors du simulateur (RH, coût d'embauche…), restent enregistrées.
--
--   cohort_saved_simulations
--       Simulations cohorte enregistrées — jusqu'ici gardées dans le navigateur
--       (localStorage). `payload` = la saisie et la réponse du calcul, en JSON, telles que
--       le front les relit ; `scope_key` = le périmètre (pays + groupe, ou pays + employé),
--       qui regroupe les versions d'une même simulation.
--
-- Idempotent.
-- ─────────────────────────────────────────────────────────────────────────────
IF COL_LENGTH('dbo.simulation_results', 'is_saved') IS NULL
    ALTER TABLE dbo.simulation_results
        ADD is_saved BIT NOT NULL CONSTRAINT DF_simulation_results_is_saved DEFAULT 1;
GO

IF OBJECT_ID('dbo.cohort_saved_simulations', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.cohort_saved_simulations (
        id          BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_cohort_saved_simulations PRIMARY KEY,
        pays_id     BIGINT          NOT NULL,
        scope_key   NVARCHAR(400)   NOT NULL,
        scope_mode  VARCHAR(10)     NOT NULL,
        payload     NVARCHAR(MAX)   NOT NULL,
        created_by  BIGINT          NULL,
        created_at  DATETIMEOFFSET  NOT NULL CONSTRAINT DF_cohort_saved_simulations_created_at DEFAULT SYSDATETIMEOFFSET()
    );
END
GO

IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = 'IX_cohort_saved_simulations_pays' AND object_id = OBJECT_ID('dbo.cohort_saved_simulations'))
    CREATE INDEX IX_cohort_saved_simulations_pays ON dbo.cohort_saved_simulations (pays_id, created_at);
GO

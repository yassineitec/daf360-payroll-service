-- ─────────────────────────────────────────────────────────────────────────────
-- Simulateur : versions modifiées + journal d'activité de la fiche /payroll/simulator/:id.
--
--   simulation_results.source_simulation_id
--       « Modifier la simulation » n'écrase jamais une simulation : elle en crée une nouvelle,
--       qui pointe ici vers celle d'origine (même pays). NULL pour une simulation normale.
--       Mappée par SimulationResult, écrite par SimulationActivityService.linkSource,
--       lue par le panneau « Activité » (GET /api/payroll/simulations/{id}/activity).
--
--   simulation_activity
--       Une ligne par export de la fiche (EXPORT_XLSX / EXPORT_PDF).
--       Écrite par SimulationActivityService.record, lue par le même panneau « Activité ».
--
-- Ces deux objets existaient déjà en base locale (ajoutés à la main) : structure reprise
-- à l'identique. Idempotent.
-- ─────────────────────────────────────────────────────────────────────────────
IF COL_LENGTH('dbo.simulation_results', 'source_simulation_id') IS NULL
    ALTER TABLE dbo.simulation_results ADD source_simulation_id BIGINT NULL;
GO

IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = 'IX_simulation_results_source' AND object_id = OBJECT_ID('dbo.simulation_results'))
    CREATE INDEX IX_simulation_results_source ON dbo.simulation_results (source_simulation_id);
GO

IF OBJECT_ID('dbo.simulation_activity', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.simulation_activity (
        id             BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_simulation_activity PRIMARY KEY,
        simulation_id  BIGINT          NOT NULL,
        action         VARCHAR(30)     NOT NULL,
        actor_id       BIGINT          NULL,
        at             DATETIMEOFFSET  NOT NULL CONSTRAINT DF_simulation_activity_at DEFAULT SYSDATETIMEOFFSET()
    );
END
GO

IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = 'IX_simulation_activity_simulation' AND object_id = OBJECT_ID('dbo.simulation_activity'))
    CREATE INDEX IX_simulation_activity_simulation ON dbo.simulation_activity (simulation_id, at);
GO

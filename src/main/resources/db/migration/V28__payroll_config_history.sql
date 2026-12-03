-- ─────────────────────────────────────────────────────────────────────────────
-- Historique de la configuration de la paie (Administration de la paie).
-- Une ligne par modification : jeu de paramètres (champs, barème IRPP, charges sociales,
-- avantages, rubriques, soumission, validations, activation, archivage), règles d'avance…
--
--   domain     : PARAMETER_SET | ADVANCE_POLICY | … (ce qui a été modifié)
--   entity_id  : l'objet modifié (id du jeu de paramètres, id du pays pour une règle d'avance…)
--   action     : CREATE, UPDATE_FIELDS, UPDATE_RATES, SUBMIT, APPROVE_HR, ACTIVATE…
--   changes    : JSON [{"field","item","before","after"}] — seules les valeurs changées,
--                déjà lisibles (pas d'ids)
--
-- Écrit par ConfigHistoryRecorder, lu par ConfigHistoryService. Insertion seule. Idempotent.
-- ─────────────────────────────────────────────────────────────────────────────
IF OBJECT_ID('dbo.payroll_config_history', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.payroll_config_history (
        id             BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payroll_config_history PRIMARY KEY,
        pays_id        BIGINT          NULL,
        domain         NVARCHAR(40)    NOT NULL,
        entity_id      BIGINT          NULL,
        reference      NVARCHAR(200)   NULL,
        action         NVARCHAR(60)    NOT NULL,
        actor_user_id  BIGINT          NULL,
        changes        NVARCHAR(MAX)   NULL,
        comment        NVARCHAR(1000)  NULL,
        created_at     DATETIMEOFFSET  NOT NULL CONSTRAINT DF_payroll_config_history_created DEFAULT SYSDATETIMEOFFSET()
    );
    CREATE INDEX IX_payroll_config_history_entity ON dbo.payroll_config_history (domain, entity_id, created_at);
    CREATE INDEX IX_payroll_config_history_pays   ON dbo.payroll_config_history (pays_id, created_at);
END

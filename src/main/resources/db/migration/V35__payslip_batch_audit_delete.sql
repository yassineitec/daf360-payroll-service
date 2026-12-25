-- ─────────────────────────────────────────────────────────────────────────────
-- Suppression logique des lots de fiches de paie, dans le journal payslip_batch_audit (V34).
--
--   DELETE   : un lot est supprimé (lot en cours ou lot remplacé).
--              batch_id = NULL (le mois n'a plus de lot en cours du fait de cette action),
--              replaced_batch_id = le lot supprimé, snapshot = son contenu complet.
--   UNDELETE : « Restaurer » un lot supprimé — il revient là où il était :
--              • le mois n'a pas de lot en cours → il redevient le lot en cours
--                (batch_id = lui, replaced_batch_id NULL) ;
--              • le mois a un lot en cours → il revient parmi les lots remplacés
--                (batch_id = le lot en cours, replaced_batch_id = lui, snapshot = son contenu).
--
-- État d'un lot absent de payslip_batches = la dernière ligne qui le nomme dans
-- replaced_batch_id : DELETE → supprimé ; sinon → remplacé par batch_id.
-- Idempotent.
-- ─────────────────────────────────────────────────────────────────────────────
IF EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_payslip_batch_audit_action')
    ALTER TABLE dbo.payslip_batch_audit DROP CONSTRAINT CK_payslip_batch_audit_action;
GO

ALTER TABLE dbo.payslip_batch_audit ADD CONSTRAINT CK_payslip_batch_audit_action
    CHECK (action IN ('CREATE', 'REPLACE', 'RESTORE', 'ARCHIVE', 'DELETE', 'UNDELETE'));
GO

-- batch_id devient facultatif (DELETE) : l'index qui le porte doit être recréé autour.
IF EXISTS (SELECT 1 FROM sys.columns
            WHERE object_id = OBJECT_ID('dbo.payslip_batch_audit') AND name = 'batch_id' AND is_nullable = 0)
BEGIN
    IF EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_payslip_batch_audit_batch'
                AND object_id = OBJECT_ID('dbo.payslip_batch_audit'))
        DROP INDEX IX_payslip_batch_audit_batch ON dbo.payslip_batch_audit;
    ALTER TABLE dbo.payslip_batch_audit ALTER COLUMN batch_id BIGINT NULL;
END;
GO

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_payslip_batch_audit_batch'
                AND object_id = OBJECT_ID('dbo.payslip_batch_audit'))
    CREATE INDEX IX_payslip_batch_audit_batch ON dbo.payslip_batch_audit (batch_id, done_at);
GO

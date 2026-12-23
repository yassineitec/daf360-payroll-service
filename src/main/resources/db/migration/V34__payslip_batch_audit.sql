-- ─────────────────────────────────────────────────────────────────────────────
-- Journal des lots de fiches de paie : remplace payslip_batches_archive /
-- payslip_lines_archive (V33) par une seule table d'audit.
--
-- payslip_batches / payslip_lines gardent un seul lot par pays et par mois (le lot en cours).
-- Chaque action écrit une ligne dans payslip_batch_audit :
--
--   action            : CREATE  (1er lot du mois)
--                       REPLACE (« Changer » : un nouveau lot remplace le lot en cours)
--                       RESTORE (« Restaurer » : un lot remplacé redevient le lot en cours)
--                       ARCHIVE (lot plus ancien que le lot en cours, enregistré directement remplacé)
--   batch_id          : le lot en cours du mois après l'action
--   replaced_batch_id : le lot qui sort (null pour CREATE)
--   snapshot          : JSON complet du lot qui sort et de ses fiches (montants, matricule,
--                       statut, lien SharePoint) — c'est lui qui permet de le restaurer
--   done_by / done_at : qui et quand
--
-- Un lot est « remplacé » s'il n'est pas dans payslip_batches et qu'une ligne d'audit le
-- nomme dans replaced_batch_id (la plus récente donne son contenu et son remplaçant).
-- Insertion seule. Idempotent.
-- ─────────────────────────────────────────────────────────────────────────────
IF OBJECT_ID('dbo.payslip_batch_audit', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.payslip_batch_audit (
        id                 BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payslip_batch_audit PRIMARY KEY,
        batch_id           BIGINT          NOT NULL,
        pays_id            BIGINT          NOT NULL,
        period_year        INT             NOT NULL,
        period_month       INT             NOT NULL,
        action             NVARCHAR(20)    NOT NULL,
        replaced_batch_id  BIGINT          NULL,
        snapshot           NVARCHAR(MAX)   NULL,
        done_by            BIGINT          NULL,
        done_at            DATETIMEOFFSET  NOT NULL CONSTRAINT DF_payslip_batch_audit_done DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT CK_payslip_batch_audit_action CHECK (action IN ('CREATE', 'REPLACE', 'RESTORE', 'ARCHIVE')),
        CONSTRAINT CK_payslip_batch_audit_snapshot CHECK (snapshot IS NULL OR ISJSON(snapshot) = 1)
    );
    CREATE INDEX IX_payslip_batch_audit_replaced ON dbo.payslip_batch_audit (replaced_batch_id, id);
    CREATE INDEX IX_payslip_batch_audit_period   ON dbo.payslip_batch_audit (pays_id, period_year, period_month, done_at);
    CREATE INDEX IX_payslip_batch_audit_batch    ON dbo.payslip_batch_audit (batch_id, done_at);
END;
GO

-- Reprise : chaque lot archivé (V33) devient une ligne REPLACE avec son contenu en JSON.
IF OBJECT_ID('dbo.payslip_batches_archive', 'U') IS NOT NULL
BEGIN
    EXEC sp_executesql N'
    INSERT INTO dbo.payslip_batch_audit
        (batch_id, pays_id, period_year, period_month, action, replaced_batch_id, snapshot, done_by, done_at)
    SELECT a.replaced_by_id, a.pays_id, a.period_year, a.period_month, ''REPLACE'', a.id,
           (SELECT b.id, b.pays_id AS paysId, b.period_year AS periodYear, b.period_month AS periodMonth,
                   b.file_name AS fileName, b.activity_ref AS activityRef, b.total_pages AS totalPages,
                   b.success_count AS successCount, b.error_count AS errorCount,
                   b.unidentified_count AS unidentifiedCount, b.duplicate_count AS duplicateCount,
                   b.to_verify_count AS toVerifyCount, b.gross_total AS grossTotal,
                   b.contributions_total AS contributionsTotal, b.net_total AS netTotal,
                   b.created_by AS createdBy, b.created_at AS createdAt,
                   (SELECT l.page_number AS pageNumber, l.matricule, l.employee_full_name AS employeeFullName,
                           l.status, l.read_by AS readBy, l.sharepoint_url AS sharePointUrl,
                           l.error_message AS errorMessage, l.gross_salary AS grossSalary,
                           l.total_contributions AS totalContributions, l.net_pay AS netPay
                      FROM dbo.payslip_lines_archive l
                     WHERE l.batch_id = b.id
                     ORDER BY l.page_number
                       FOR JSON PATH) AS lines
              FROM dbo.payslip_batches_archive b
             WHERE b.id = a.id
               FOR JSON PATH, WITHOUT_ARRAY_WRAPPER),
           a.replaced_by, a.replaced_at
      FROM dbo.payslip_batches_archive a
     WHERE NOT EXISTS (SELECT 1 FROM dbo.payslip_batch_audit x WHERE x.replaced_batch_id = a.id)
     ORDER BY a.replaced_at, a.id;';

    DROP TABLE dbo.payslip_lines_archive;
    DROP TABLE dbo.payslip_batches_archive;
END;
GO

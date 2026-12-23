-- ─────────────────────────────────────────────────────────────────────────────
-- Lots de fiches de paie : un seul lot par pays et par mois dans payslip_batches,
-- les lots remplacés rangés dans des tables d'archive.
--
--   payslip_batches / payslip_lines
--       Le lot EN COURS de chaque pays + mois (index unique UX_payslip_batch_period) et ses fiches.
--   payslip_batches_archive / payslip_lines_archive
--       Les lots remplacés (« Changer » sur /payroll/payslips/new) et leurs fiches, mêmes
--       colonnes + replaced_by_id (lot qui l'a remplacé), replaced_at, replaced_by (utilisateur).
--       « Restaurer » échange : le lot archivé revient dans payslip_batches, le lot en cours
--       part en archive. Un lot garde son id d'une table à l'autre.
--
--   payslip_batch_seq / payslip_line_seq
--       Les ids viennent de séquences communes aux deux paires de tables (plus d'IDENTITY) :
--       un id n'est jamais réutilisé, et un lot déplacé garde le sien.
--
-- Remplace les colonnes replaced_by_id / replaced_at de V32 : les lots marqués remplacés
-- passent en archive, les autres restent. Les tables V31 sont reconstruites (IDENTITY → séquence).
-- Déplacements faits par PayslipBatchArchiver.
-- ─────────────────────────────────────────────────────────────────────────────

-- 1. Séquences, démarrées après les ids existants.
IF OBJECT_ID('dbo.payslip_batch_seq', 'SO') IS NULL
BEGIN
    DECLARE @nextBatch BIGINT = (SELECT ISNULL(MAX(id), 0) + 1 FROM dbo.payslip_batches);
    DECLARE @sqlBatch NVARCHAR(200) = N'CREATE SEQUENCE dbo.payslip_batch_seq AS BIGINT START WITH ' + CAST(@nextBatch AS NVARCHAR(20)) + N' INCREMENT BY 1';
    EXEC sp_executesql @sqlBatch;
END
GO

IF OBJECT_ID('dbo.payslip_line_seq', 'SO') IS NULL
BEGIN
    DECLARE @nextLine BIGINT = (SELECT ISNULL(MAX(id), 0) + 1 FROM dbo.payslip_lines);
    DECLARE @sqlLine NVARCHAR(200) = N'CREATE SEQUENCE dbo.payslip_line_seq AS BIGINT START WITH ' + CAST(@nextLine AS NVARCHAR(20)) + N' INCREMENT BY 1';
    EXEC sp_executesql @sqlLine;
END
GO

-- 2. Nouvelles tables.
CREATE TABLE dbo.payslip_batches_v33 (
    id                   BIGINT          NOT NULL CONSTRAINT PK_payslip_batch PRIMARY KEY
                                         CONSTRAINT DF_payslip_batch_id DEFAULT (NEXT VALUE FOR dbo.payslip_batch_seq),
    pays_id              BIGINT          NOT NULL,
    period_year          INT             NOT NULL,
    period_month         INT             NOT NULL,
    file_name            NVARCHAR(255)   NOT NULL,
    activity_ref         VARCHAR(64)     NULL,
    total_pages          INT             NOT NULL,
    success_count        INT             NOT NULL,
    error_count          INT             NOT NULL,
    unidentified_count   INT             NOT NULL,
    duplicate_count      INT             NOT NULL,
    to_verify_count      INT             NOT NULL CONSTRAINT DF_payslip_batch_to_verify DEFAULT 0,
    gross_total          DECIMAL(19,3)   NULL,
    contributions_total  DECIMAL(19,3)   NULL,
    net_total            DECIMAL(19,3)   NULL,
    created_by           BIGINT          NULL,
    created_at           DATETIMEOFFSET  NOT NULL CONSTRAINT DF_payslip_batch_created DEFAULT SYSDATETIMEOFFSET(),
    CONSTRAINT CK_payslip_batch_month CHECK (period_month BETWEEN 1 AND 12)
);

CREATE TABLE dbo.payslip_batches_archive (
    id                   BIGINT          NOT NULL CONSTRAINT PK_payslip_batch_archive PRIMARY KEY,
    pays_id              BIGINT          NOT NULL,
    period_year          INT             NOT NULL,
    period_month         INT             NOT NULL,
    file_name            NVARCHAR(255)   NOT NULL,
    activity_ref         VARCHAR(64)     NULL,
    total_pages          INT             NOT NULL,
    success_count        INT             NOT NULL,
    error_count          INT             NOT NULL,
    unidentified_count   INT             NOT NULL,
    duplicate_count      INT             NOT NULL,
    to_verify_count      INT             NOT NULL,
    gross_total          DECIMAL(19,3)   NULL,
    contributions_total  DECIMAL(19,3)   NULL,
    net_total            DECIMAL(19,3)   NULL,
    created_by           BIGINT          NULL,
    created_at           DATETIMEOFFSET  NOT NULL,
    replaced_by_id       BIGINT          NOT NULL,
    replaced_at          DATETIMEOFFSET  NOT NULL,
    replaced_by          BIGINT          NULL,
    CONSTRAINT CK_payslip_batch_archive_month CHECK (period_month BETWEEN 1 AND 12)
);

CREATE TABLE dbo.payslip_lines_v33 (
    id                   BIGINT          NOT NULL CONSTRAINT PK_payslip_line PRIMARY KEY
                                         CONSTRAINT DF_payslip_line_id DEFAULT (NEXT VALUE FOR dbo.payslip_line_seq),
    batch_id             BIGINT          NOT NULL
        CONSTRAINT FK_payslip_line_batch REFERENCES dbo.payslip_batches_v33 (id) ON DELETE CASCADE,
    page_number          INT             NOT NULL,
    matricule            NVARCHAR(50)    NULL,
    employee_full_name   NVARCHAR(255)   NULL,
    status               VARCHAR(20)     NOT NULL,
    read_by              VARCHAR(10)     NULL,
    sharepoint_url       NVARCHAR(2000)  NULL,
    error_message        NVARCHAR(1000)  NULL,
    gross_salary         DECIMAL(19,3)   NULL,
    total_contributions  DECIMAL(19,3)   NULL,
    net_pay              DECIMAL(19,3)   NULL
);

CREATE TABLE dbo.payslip_lines_archive (
    id                   BIGINT          NOT NULL CONSTRAINT PK_payslip_line_archive PRIMARY KEY,
    batch_id             BIGINT          NOT NULL
        CONSTRAINT FK_payslip_line_archive_batch REFERENCES dbo.payslip_batches_archive (id) ON DELETE CASCADE,
    page_number          INT             NOT NULL,
    matricule            NVARCHAR(50)    NULL,
    employee_full_name   NVARCHAR(255)   NULL,
    status               VARCHAR(20)     NOT NULL,
    read_by              VARCHAR(10)     NULL,
    sharepoint_url       NVARCHAR(2000)  NULL,
    error_message        NVARCHAR(1000)  NULL,
    gross_salary         DECIMAL(19,3)   NULL,
    total_contributions  DECIMAL(19,3)   NULL,
    net_pay              DECIMAL(19,3)   NULL
);
GO

-- 3. Reprise des données V31/V32 : lots en cours d'un côté, lots remplacés de l'autre.
INSERT INTO dbo.payslip_batches_v33
    (id, pays_id, period_year, period_month, file_name, activity_ref, total_pages, success_count,
     error_count, unidentified_count, duplicate_count, to_verify_count, gross_total,
     contributions_total, net_total, created_by, created_at)
SELECT id, pays_id, period_year, period_month, file_name, activity_ref, total_pages, success_count,
       error_count, unidentified_count, duplicate_count, to_verify_count, gross_total,
       contributions_total, net_total, created_by, created_at
FROM dbo.payslip_batches
WHERE replaced_by_id IS NULL;

INSERT INTO dbo.payslip_batches_archive
    (id, pays_id, period_year, period_month, file_name, activity_ref, total_pages, success_count,
     error_count, unidentified_count, duplicate_count, to_verify_count, gross_total,
     contributions_total, net_total, created_by, created_at, replaced_by_id, replaced_at, replaced_by)
SELECT id, pays_id, period_year, period_month, file_name, activity_ref, total_pages, success_count,
       error_count, unidentified_count, duplicate_count, to_verify_count, gross_total,
       contributions_total, net_total, created_by, created_at,
       replaced_by_id, ISNULL(replaced_at, SYSDATETIMEOFFSET()), NULL
FROM dbo.payslip_batches
WHERE replaced_by_id IS NOT NULL;

INSERT INTO dbo.payslip_lines_v33
    (id, batch_id, page_number, matricule, employee_full_name, status, read_by, sharepoint_url,
     error_message, gross_salary, total_contributions, net_pay)
SELECT l.id, l.batch_id, l.page_number, l.matricule, l.employee_full_name, l.status, l.read_by,
       l.sharepoint_url, l.error_message, l.gross_salary, l.total_contributions, l.net_pay
FROM dbo.payslip_lines l
JOIN dbo.payslip_batches b ON b.id = l.batch_id
WHERE b.replaced_by_id IS NULL;

INSERT INTO dbo.payslip_lines_archive
    (id, batch_id, page_number, matricule, employee_full_name, status, read_by, sharepoint_url,
     error_message, gross_salary, total_contributions, net_pay)
SELECT l.id, l.batch_id, l.page_number, l.matricule, l.employee_full_name, l.status, l.read_by,
       l.sharepoint_url, l.error_message, l.gross_salary, l.total_contributions, l.net_pay
FROM dbo.payslip_lines l
JOIN dbo.payslip_batches b ON b.id = l.batch_id
WHERE b.replaced_by_id IS NOT NULL;
GO

-- 4. Les anciennes tables cèdent leur nom.
DROP TABLE dbo.payslip_lines;
DROP TABLE dbo.payslip_batches;
GO

EXEC sp_rename 'dbo.payslip_batches_v33', 'payslip_batches';
EXEC sp_rename 'dbo.payslip_lines_v33', 'payslip_lines';
GO

-- 5. Index : un seul lot en cours par pays + mois.
CREATE UNIQUE INDEX UX_payslip_batch_period ON dbo.payslip_batches (pays_id, period_year, period_month);
CREATE INDEX IX_payslip_line_batch ON dbo.payslip_lines (batch_id, page_number);
CREATE INDEX IX_payslip_line_matricule ON dbo.payslip_lines (matricule);
CREATE INDEX IX_payslip_batch_archive_period ON dbo.payslip_batches_archive (pays_id, period_year, period_month);
CREATE INDEX IX_payslip_line_archive_batch ON dbo.payslip_lines_archive (batch_id, page_number);
GO

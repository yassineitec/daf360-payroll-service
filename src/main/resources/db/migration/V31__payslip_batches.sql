-- ─────────────────────────────────────────────────────────────────────────────
-- Lots de fiches de paie importés sur /payroll/payslips.
--
-- Le traitement du PDF (matricule, montants, dépôt SharePoint) reste dans daf360-rh-service ;
-- le front payroll enregistre ici le résultat qu'il en reçoit, pour que la liste et le
-- rapport d'un lot ne vivent plus seulement dans le navigateur qui l'a traité.
--
--   payslip_batches  une ligne par lot (un PDF envoyé pour un pays et un mois) + ses totaux
--   payslip_lines    une ligne par page du PDF : matricule, statut, montants lus
--
-- Écrites par PayslipBatchRecordService, lues par GET /api/payroll/payslip-batches.
-- Idempotent.
-- ─────────────────────────────────────────────────────────────────────────────
IF OBJECT_ID('dbo.payslip_batches', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.payslip_batches (
        id                   BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payslip_batches PRIMARY KEY,
        pays_id              BIGINT          NOT NULL,
        period_year          INT             NOT NULL,
        period_month         INT             NOT NULL,
        file_name            NVARCHAR(255)   NOT NULL,
        -- Clé de l'« Activité » du lot dans le journal d'audit RH (ref envoyée au traitement).
        activity_ref         VARCHAR(64)     NULL,
        total_pages          INT             NOT NULL,
        success_count        INT             NOT NULL,
        error_count          INT             NOT NULL,
        unidentified_count   INT             NOT NULL,
        duplicate_count      INT             NOT NULL,
        to_verify_count      INT             NOT NULL CONSTRAINT DF_payslip_batches_to_verify DEFAULT 0,
        -- Sommes des montants lus, doublons exclus (les 3 cartes du rapport).
        gross_total          DECIMAL(19,3)   NULL,
        contributions_total  DECIMAL(19,3)   NULL,
        net_total            DECIMAL(19,3)   NULL,
        created_by           BIGINT          NULL,
        created_at           DATETIMEOFFSET  NOT NULL CONSTRAINT DF_payslip_batches_created DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT CK_payslip_batches_month CHECK (period_month BETWEEN 1 AND 12)
    );
END
GO

IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = 'IX_payslip_batches_period' AND object_id = OBJECT_ID('dbo.payslip_batches'))
    CREATE INDEX IX_payslip_batches_period ON dbo.payslip_batches (pays_id, period_year, period_month);
GO

IF OBJECT_ID('dbo.payslip_lines', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.payslip_lines (
        id                   BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payslip_lines PRIMARY KEY,
        batch_id             BIGINT          NOT NULL
            CONSTRAINT FK_payslip_lines_batch REFERENCES dbo.payslip_batches (id) ON DELETE CASCADE,
        page_number          INT             NOT NULL,
        matricule            NVARCHAR(50)    NULL,
        employee_full_name   NVARCHAR(255)   NULL,
        -- SUCCESS | ERROR | UNIDENTIFIED | DUPLICATE | TO_VERIFY
        status               VARCHAR(20)     NOT NULL,
        -- TEXT | OCR
        read_by              VARCHAR(10)     NULL,
        sharepoint_url       NVARCHAR(2000)  NULL,
        error_message        NVARCHAR(1000)  NULL,
        gross_salary         DECIMAL(19,3)   NULL,
        total_contributions  DECIMAL(19,3)   NULL,
        net_pay              DECIMAL(19,3)   NULL
    );
END
GO

IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = 'IX_payslip_lines_batch' AND object_id = OBJECT_ID('dbo.payslip_lines'))
    CREATE INDEX IX_payslip_lines_batch ON dbo.payslip_lines (batch_id, page_number);
GO

IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = 'IX_payslip_lines_matricule' AND object_id = OBJECT_ID('dbo.payslip_lines'))
    CREATE INDEX IX_payslip_lines_matricule ON dbo.payslip_lines (matricule);
GO

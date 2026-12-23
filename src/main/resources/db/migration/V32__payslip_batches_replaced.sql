-- ─────────────────────────────────────────────────────────────────────────────
-- Lots de fiches de paie : un seul lot « en cours » par pays et par mois.
--
--   payslip_batches.replaced_by_id / replaced_at
--       Redistribuer un mois (« Changer » sur /payroll/payslips/new) ne supprime pas l'ancien
--       lot : il est marqué remplacé par le nouveau et reste consultable. « Restaurer » le
--       remet en cours (le lot en cours passe alors à son tour en remplacé).
--       NULL = lot en cours. Écrites par PayslipBatchRecordService (save / restore).
--
-- Rattrapage : pour chaque pays + mois ayant déjà plusieurs lots, le plus récent reste en
-- cours et les autres sont marqués remplacés par lui. Idempotent.
-- ─────────────────────────────────────────────────────────────────────────────
IF COL_LENGTH('dbo.payslip_batches', 'replaced_by_id') IS NULL
    ALTER TABLE dbo.payslip_batches ADD replaced_by_id BIGINT NULL;
GO

IF COL_LENGTH('dbo.payslip_batches', 'replaced_at') IS NULL
    ALTER TABLE dbo.payslip_batches ADD replaced_at DATETIMEOFFSET NULL;
GO

;WITH ranked AS (
    SELECT id, pays_id, period_year, period_month,
           ROW_NUMBER() OVER (PARTITION BY pays_id, period_year, period_month
                              ORDER BY created_at DESC, id DESC) AS rn
    FROM dbo.payslip_batches
    WHERE replaced_by_id IS NULL
), latest AS (
    SELECT id, pays_id, period_year, period_month FROM ranked WHERE rn = 1
)
UPDATE b
SET    b.replaced_by_id = l.id,
       b.replaced_at    = SYSDATETIMEOFFSET()
FROM   dbo.payslip_batches b
JOIN   ranked r ON r.id = b.id AND r.rn > 1
JOIN   latest l ON l.pays_id = b.pays_id AND l.period_year = b.period_year AND l.period_month = b.period_month;
GO

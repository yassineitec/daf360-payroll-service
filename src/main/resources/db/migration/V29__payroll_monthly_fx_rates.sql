-- ─────────────────────────────────────────────────────────────────────────────
-- Taux mensuels de la finance, en cache dans la paie (2026-12-08).
-- Copie de GET /api/fact/ref/fx-rates/monthly (facturation), tirée des taux mensuels
-- d'Administration → Taux de change (pl_monthly_exchange_rates), avec les mêmes règles que
-- les pages finance : taux gelé → taux du mois → dernier confirmé → mois le plus proche.
--
--   rate_to_eur            : valeur en EUR d'une unité, taux moyen du mois (flux : paie, coûts)
--   month_end_rate_to_eur  : valeur en EUR d'une unité, taux de fin de mois (soldes)
--   *_approximate          : 1 = taux provisoire (ni gelé ni confirmé, ou emprunté à un autre mois)
--
-- Remplace payroll_fx_rates (un seul taux par devise, sans mois), gardée mais plus lue.
-- Écrit par PayrollMonthlyFxService (synchro 15 min + mois manquant à la demande). Idempotent.
-- ─────────────────────────────────────────────────────────────────────────────
IF OBJECT_ID('dbo.payroll_monthly_fx_rates', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.payroll_monthly_fx_rates (
        id                     BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT PK_payroll_monthly_fx_rates PRIMARY KEY,
        currency_code          VARCHAR(3)      NOT NULL,
        period_year            INT             NOT NULL,
        period_month           INT             NOT NULL,
        rate_to_eur            DECIMAL(19, 8)  NOT NULL,
        rate_approximate       BIT             NOT NULL CONSTRAINT DF_payroll_monthly_fx_rates_approx DEFAULT 0,
        month_end_rate_to_eur  DECIMAL(19, 8)  NULL,
        month_end_approximate  BIT             NOT NULL CONSTRAINT DF_payroll_monthly_fx_rates_me_approx DEFAULT 1,
        synced_at              DATETIME2       NOT NULL CONSTRAINT DF_payroll_monthly_fx_rates_synced DEFAULT SYSDATETIME(),
        CONSTRAINT UQ_payroll_monthly_fx_rates UNIQUE (currency_code, period_year, period_month)
    );
END

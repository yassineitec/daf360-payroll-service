package com.daf360.payroll.modules.simulation.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.util.List;

public record SimulationRequest(
        @NotNull Long paysId,
        // NET_TO_BRUT (default): required. BRUT_TO_NET: ignored. Validated in service.
        @Positive BigDecimal inputNet,
        Long profileUserId,
        String contractType,              // CDI|CDD|STAGE|CIVP  (defaults to CDI)
        Integer joursTravailes,           // working days for FIXE_JOURNALIER rubriques (defaults to 22)
        List<String> selectedBenefitCodes,// null = apply all active benefits; empty = no benefits
        Boolean isMarried,                 // family IRPP-base deduction; null = not married
        Integer children,                  // dependent children count; null = 0
        String candidateLabel,            // free-text label saved in result (for PDF report)
        String poste,                     // job title saved in result
        String grade,                     // grade saved in result
        String discipline,                // discipline saved in result
        // ── simulation direction ──────────────────────────────────────────────
        SimulationMode mode,              // null → NET_TO_BRUT (backward-compatible default)
        @Positive BigDecimal inputGross,  // BRUT_TO_NET: required. NET_TO_BRUT: ignored.
        // null/omitted = the country's working currency (today's behavior, zero change for
        // existing callers). When set and different, inputNet/inputGross are converted to the
        // working currency before the engine runs -- see IndividualSimulationService.
        String inputCurrency,
        // Months of the tax year paid, for the IRPP: null = 12 (full year, today's behavior).
        // Fewer for a mid-year hire (hired in July = 6): the IRPP is computed on salary × months.
        @Min(1) @Max(12) Integer taxMonths,
        // Month simulated (1–12) + taxable already paid this year before it (« cumul annuel »): when both
        // are set the IRPP projects the year like Sage (prior + taxable × months left) and taxMonths is
        // ignored. Also accepted as "payrollMonth" / "ytdImposablePaid".
        @JsonAlias("payrollMonth") @Min(1) @Max(12) Integer payMonth,
        @JsonAlias("ytdImposablePaid") @PositiveOrZero BigDecimal priorTaxableYtd,
        // Meal voucher gross-up (« trGrossMethod »): ONE_PASS (default, = SAGE: net + tax on the net, as on
        // the Sage payslip) or EXACT (the employee keeps exactly the net).
        @JsonAlias("trGrossMethod") String voucherGrossUp,
        // Meal voucher days earned this month (null = 22, a full month): net earned = days × face value,
        // the full configured amount is still withheld.
        @Min(0) @Max(31) Integer voucherDays,
        // ── Meal voucher (TR) rule, all optional (null = default) ─────────────────
        // Ticket face value per day: null = configured amount / 22 (198 / 22 = 9).
        @PositiveOrZero BigDecimal trFaceValuePerDay,
        // CNSS-exempt part of the face value per day: null = 8.
        @PositiveOrZero BigDecimal cnssExemptPerDay,
        // CNSS on the TR excess: NONE | MONTHLY | ACCRUED_YEAR_END (null = ACCRUED_YEAR_END: payslip
        // unchanged, the CNSS due is only reported and accumulated).
        String cnssOnTrExcessMode,
        // ACCRUED_YEAR_END + payMonth 12: deduct the year-to-date employee share in December. null = false.
        Boolean settleTrCnssInDecember,
        // TR CNSS already accrued this year before payMonth (employee / employer shares). null = 0.
        @PositiveOrZero BigDecimal priorTrCnssAccruedEmployee,
        @PositiveOrZero BigDecimal priorTrCnssAccruedEmployer,
        // IRPP / CSS already withheld this year before payMonth (lines 3600 / 3800 of the previous payslips).
        // With payMonth + priorTaxableYtd + priorIrppYtd the IRPP follows the Sage regularisation:
        // (IRPP of the projected year − IRPP already withheld) / months left; same for the CSS when given.
        @JsonAlias("ytdIrppPaid") @PositiveOrZero BigDecimal priorIrppYtd,
        @JsonAlias("ytdCssPaid") @PositiveOrZero BigDecimal priorCssYtd
) {}

package com.daf360.payroll.modules.simulation.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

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
        @Min(1) @Max(12) Integer taxMonths
) {}

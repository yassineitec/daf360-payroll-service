package com.daf360.payroll.modules.payslip.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Lots de fiches de paie enregistrés dans la base payroll. {@link BatchResult} et {@link PageResult}
 * reprennent à l'identique PayslipBatchResultDto / PayslipPageResultDto de daf360-rh-service :
 * le front envoie tel quel le résultat que le service RH lui a rendu.
 */
public final class PayslipBatchDtos {

    private PayslipBatchDtos() {}

    public record PageResult(
            Integer pageNumber,
            String matricule,
            String readBy,
            String employeeFullName,
            @NotBlank String status,
            String sharePointUrl,
            String errorMessage,
            BigDecimal grossSalary,
            BigDecimal totalContributions,
            BigDecimal netPay) {}

    public record BatchResult(
            int totalPages,
            int successCount,
            int errorCount,
            int unidentifiedCount,
            int duplicateCount,
            Integer toVerifyCount,
            @NotNull @Valid List<PageResult> details) {}

    /**
     * Enregistrement d'un lot. {@code processedAt} n'est lu que pour reprendre un lot déjà
     * traité (journal du navigateur d'avant la table) ; absent = maintenant.
     */
    public record SaveBatchRequest(
            @NotNull Long paysId,
            @NotNull @Min(2000) @Max(2100) Integer periodYear,
            @NotNull @Min(1) @Max(12) Integer periodMonth,
            @NotBlank @Size(max = 255) String fileName,
            @Size(max = 64) String activityRef,
            OffsetDateTime processedAt,
            @NotNull @Valid BatchResult result,
            /** REPLACE (défaut) : le lot devient le lot du mois. APPEND (« Compléter ») : ses fiches
             *  s'ajoutent à celles du lot en cours du mois (même matricule : la nouvelle gagne). */
            @Pattern(regexp = "REPLACE|APPEND") String mode) {}

    /** Un lot tel que la liste et le rapport l'affichent. */
    public record BatchDto(
            Long id,
            OffsetDateTime processedAt,
            Long paysId,
            String paysLabel,
            String paysIso,
            int periodYear,
            int periodMonth,
            String fileName,
            String activityRef,
            BigDecimal grossTotal,
            BigDecimal contributionsTotal,
            BigDecimal netTotal,
            Long createdBy,
            /** Lot qui l'a remplacé ; null = lot en cours du pays pour ce mois. */
            Long replacedById,
            OffsetDateTime replacedAt,
            /** Date de la suppression logique ; null = lot non supprimé. */
            OffsetDateTime deletedAt,
            BatchResult result) {}
}

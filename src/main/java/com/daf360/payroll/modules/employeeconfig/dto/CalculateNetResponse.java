package com.daf360.payroll.modules.employeeconfig.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * @param netInHand  net obtenu, dans la devise de travail
 * @param grossTotal salaire brut du bulletin (salaire de base + rubriques fixes du pays :
 *                   primes, indemnités), même devise ; nul si le moteur ne l'a pas fourni
 * @param taxMonths  mois d'imposition retenus pour l'IRPP (12 = année complète ; moins pour un
 *                   collaborateur embauché dans l'année en cours, d'après sa date d'embauche RH)
 * @param hireDate   date d'embauche RH qui a fixé {@code taxMonths} (null si année complète)
 */
public record CalculateNetResponse(
        BigDecimal netInHand,
        BigDecimal grossTotal,
        Integer taxMonths,
        LocalDate hireDate
) {
    public CalculateNetResponse(BigDecimal netInHand) {
        this(netInHand, null, 12, null);
    }
}

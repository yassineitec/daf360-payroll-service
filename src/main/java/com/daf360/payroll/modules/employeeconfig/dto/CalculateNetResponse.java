package com.daf360.payroll.modules.employeeconfig.dto;

import java.math.BigDecimal;

/**
 * @param netInHand  net du bulletin, dans la devise de travail du pays
 * @param grossTotal salaire brut du bulletin (salaire de base + rubriques fixes du pays :
 *                   primes, indemnités), même devise ; nul si le moteur ne l'a pas fourni
 */
public record CalculateNetResponse(
        BigDecimal netInHand,
        BigDecimal grossTotal
) {
    public CalculateNetResponse(BigDecimal netInHand) {
        this(netInHand, null);
    }
}

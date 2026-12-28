package com.daf360.payroll.modules.employeeconfig.dto;

import java.math.BigDecimal;

/**
 * @param grossSalary salaire de base trouvé, dans la devise de saisie (celle du champ « Salaire de base »)
 * @param netInHand   net obtenu avec ce salaire de base, dans la devise de travail — même convention que
 *                    {@link CalculateNetResponse#netInHand()}
 * @param convergenceOk false si le moteur n'a pas convergé dans la tolérance du jeu de paramètres
 * @param grossTotal  salaire brut du bulletin (base + rubriques fixes du pays), devise de travail ;
 *                    nul si l'aperçu du bulletin n'a pas pu être calculé
 */
public record CalculateGrossResponse(
        BigDecimal grossSalary,
        BigDecimal netInHand,
        boolean convergenceOk,
        BigDecimal grossTotal
) {
    public CalculateGrossResponse(BigDecimal grossSalary, BigDecimal netInHand, boolean convergenceOk) {
        this(grossSalary, netInHand, convergenceOk, null);
    }
}

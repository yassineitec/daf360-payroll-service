package com.daf360.payroll.modules.employeeconfig.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * @param grossSalary salaire de base trouvé, dans la devise de saisie (celle du champ « Salaire de base »)
 * @param netInHand   net obtenu avec ce salaire de base, dans la devise de travail — même convention que
 *                    {@link CalculateNetResponse#netInHand()}
 * @param convergenceOk false si le moteur n'a pas convergé dans la tolérance du jeu de paramètres
 * @param grossTotal  salaire brut du bulletin (base + rubriques fixes du pays), devise de travail
 * @param taxMonths   mois d'imposition retenus (voir {@link CalculateNetResponse#taxMonths()})
 * @param hireDate    date d'embauche RH qui a fixé {@code taxMonths} (null si année complète)
 */
public record CalculateGrossResponse(
        BigDecimal grossSalary,
        BigDecimal netInHand,
        boolean convergenceOk,
        BigDecimal grossTotal,
        Integer taxMonths,
        LocalDate hireDate
) {
    public CalculateGrossResponse(BigDecimal grossSalary, BigDecimal netInHand, boolean convergenceOk) {
        this(grossSalary, netInHand, convergenceOk, null, 12, null);
    }
}

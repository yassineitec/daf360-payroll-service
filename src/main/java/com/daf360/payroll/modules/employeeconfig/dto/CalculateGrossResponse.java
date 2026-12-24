package com.daf360.payroll.modules.employeeconfig.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * @param grossSalary brut trouvé, dans la devise de saisie (celle du champ « Salaire brut »)
 * @param netInHand   net obtenu avec ce brut, dans la devise de travail — même convention que
 *                    {@link CalculateNetResponse#netInHand()}
 * @param convergenceOk false si le moteur n'a pas convergé dans la tolérance du jeu de paramètres
 * @param taxMonths   mois d'imposition retenus (voir {@link CalculateNetResponse#taxMonths()})
 * @param hireDate    date d'embauche RH qui a fixé {@code taxMonths} (null si année complète)
 */
public record CalculateGrossResponse(
        BigDecimal grossSalary,
        BigDecimal netInHand,
        boolean convergenceOk,
        Integer taxMonths,
        LocalDate hireDate
) {
    public CalculateGrossResponse(BigDecimal grossSalary, BigDecimal netInHand, boolean convergenceOk) {
        this(grossSalary, netInHand, convergenceOk, 12, null);
    }
}

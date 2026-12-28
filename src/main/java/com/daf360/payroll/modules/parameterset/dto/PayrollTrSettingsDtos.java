package com.daf360.payroll.modules.parameterset.dto;

import java.math.BigDecimal;
import java.util.List;

public final class PayrollTrSettingsDtos {
    private PayrollTrSettingsDtos() {}

    /** Champ null = défaut du moteur (pour faceValuePerDay : montant ÷ jours d'un mois complet). */
    public record TrSettingsValues(String grossUpMethod, Integer fullMonthDays, BigDecimal faceValuePerDay,
                                   BigDecimal cnssExemptPerDay, String cnssExcessMode, Boolean settleCnssInDecember) {
        public boolean allNull() {
            return grossUpMethod == null && fullMonthDays == null && faceValuePerDay == null
                    && cnssExemptPerDay == null && cnssExcessMode == null && settleCnssInDecember == null;
        }
    }

    public record TrSettingsResponse(Long parameterSetId, TrSettingsValues saved, TrSettingsValues effective,
                                     TrSettingsValues defaults, List<String> methods, List<String> cnssModes,
                                     boolean hasVoucherRubrique) {}
}

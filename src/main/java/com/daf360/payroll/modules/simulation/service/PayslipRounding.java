package com.daf360.payroll.modules.simulation.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;

/**
 * « ARRONDI » of the Tunisian (Sage) payslip: the net to pay is the net brought to the whole dinar
 * above — read in the 2026 payroll journal, where every NET is a whole dinar and net − net before
 * rounding lies in [−0.021, 0.968]. A few millimes over a dinar are dropped, hence the 0.025 slack.
 * Only for an amount in dinars (TND): other currencies keep their exact net.
 */
final class PayslipRounding {

    static final String CODE = "ARRONDI";
    static final BigDecimal SLACK = new BigDecimal("0.025");

    /** Net before rounding, the rounding line and the net to pay (same currency). */
    record Rounded(BigDecimal netBeforeRounding, BigDecimal arrondi, BigDecimal netToPay) {

        /** The payslip line stored with the rubriques (« Lignes du bulletin »). */
        Map<String, Object> line() {
            Map<String, Object> m = new HashMap<>();
            m.put("code",              CODE);
            m.put("labelFr",           "Arrondi");
            m.put("labelEn",           "Rounding");
            m.put("nature",            null);
            m.put("calcMode",          CODE);
            m.put("direction",         arrondi.signum() < 0 ? "DEBIT" : "CREDIT");
            m.put("amount",            arrondi.abs());
            m.put("netBeforeRounding", netBeforeRounding);
            m.put("netToPay",          netToPay);
            return m;
        }
    }

    private PayslipRounding() {}

    /** The rounding of {@code net}, or null when it does not apply (not TND, no positive net). */
    static Rounded of(BigDecimal net, String currency) {
        if (net == null || net.signum() <= 0 || !"TND".equalsIgnoreCase(currency)) return null;
        BigDecimal before = net.setScale(3, RoundingMode.HALF_UP);
        BigDecimal toPay = before.subtract(SLACK).setScale(0, RoundingMode.CEILING);
        return new Rounded(before, toPay.subtract(before), toPay);
    }
}

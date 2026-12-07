package com.daf360.payroll.modules.simulation.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class PayslipRoundingTest {

    private static PayslipRounding.Rounded of(String net, String cur) {
        return PayslipRounding.of(new BigDecimal(net), cur);
    }

    @Test
    void roundsUpToTheDinar_likeTheSagePayslip() {
        // synthetic amounts: net before rounding 20 685,256 → ARRONDI 0,744 → net à payer 20 686
        PayslipRounding.Rounded r = of("20685.2561", "TND");
        assertThat(r.netBeforeRounding()).isEqualByComparingTo("20685.256");
        assertThat(r.arrondi()).isEqualByComparingTo("0.744");
        assertThat(r.netToPay()).isEqualByComparingTo("20686");
        assertThat(r.line()).containsEntry("code", "ARRONDI").containsEntry("direction", "CREDIT");
    }

    @Test
    void aFewMillimesAboveADinar_areDropped() {
        PayslipRounding.Rounded r = of("3656.012", "tnd");
        assertThat(r.netToPay()).isEqualByComparingTo("3656");
        assertThat(r.arrondi()).isEqualByComparingTo("-0.012");
        assertThat(r.line()).containsEntry("direction", "DEBIT");
        assertThat(of("3656.000", "TND").arrondi()).isZero();
        assertThat(of("3656.030", "TND").netToPay()).isEqualByComparingTo("3657");
    }

    @Test
    void netToGross_paysTheContractNet_evenAFewMillimesAboveTheDinarBelow() {
        PayslipRounding.Rounded r = PayslipRounding.of(new BigDecimal("5899.002"), "TND", new BigDecimal("5900"));
        assertThat(r.netToPay()).isEqualByComparingTo("5900");
        assertThat(r.arrondi()).isEqualByComparingTo("0.998");
        // a target with decimals, or a net not just under it: the ordinary rule
        assertThat(PayslipRounding.of(new BigDecimal("5899.002"), "TND", new BigDecimal("5900.5")).netToPay())
                .isEqualByComparingTo("5899");
        assertThat(PayslipRounding.of(new BigDecimal("5897.40"), "TND", new BigDecimal("5900")).netToPay())
                .isEqualByComparingTo("5898");
    }

    @Test
    void otherCurrenciesAndNoNet_areNotRounded() {
        assertThat(of("1500.40", "USD")).isNull();
        assertThat(of("1500.40", null)).isNull();
        assertThat(of("0", "TND")).isNull();
    }
}

package com.daf360.payroll.modules.ref.service;

import com.daf360.payroll.modules.ref.entity.PayrollMonthlyFxRate;
import com.daf360.payroll.modules.ref.repository.PayrollMonthlyFxRateRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Taux de change de la paie = taux mensuels de la finance (2026-12-08), comme les pages
 * finance ({@code FinanceFxService} côté facturation). Une seule source : Administration →
 * Taux de change (pl_monthly_exchange_rates), lue par {@code GET /api/fact/ref/fx-rates/monthly}
 * et gardée en cache dans {@code payroll_monthly_fx_rates}.
 *
 * <p>Pour un montant d'un mois donné :
 * <ol>
 *   <li>taux du mois en cache (la finance a déjà appliqué gelé → mois → dernier confirmé → mois
 *       le plus proche, et dit si le taux est provisoire) ;</li>
 *   <li>mois absent du cache → demandé à la finance (au plus une fois toutes les 15 min par mois) ;</li>
 *   <li>finance injoignable → mois en cache le plus proche pour cette devise, marqué provisoire (≈) ;</li>
 *   <li>sinon aucun taux : l'appelant n'affiche pas le montant converti (jamais de taux deviné).</li>
 * </ol>
 * Les taux saisis dans payroll_countries, le YAML app.fx-rates et payroll_fx_rates ne sont plus lus.
 * Un montant légal (net payé en devise locale) ne se convertit jamais : seuls l'affichage et les
 * consolidations EUR / USD / CHF passent par ici.
 */
@Service
public class PayrollMonthlyFxService {

    private static final Logger log = LoggerFactory.getLogger(PayrollMonthlyFxService.class);

    /** Fuseau de l'entreprise : le « mois en cours » est celui de Tunis, comme côté finance. */
    public static final ZoneId ZONE = ZoneId.of("Africa/Tunis");
    /** Nom de la source, repris dans les instantanés d'audit et les messages. */
    public static final String SOURCE = "Taux mensuels finance";
    /** Mois synchronisés toutes les 15 min : le mois en cours et les 12 précédents. Les mois plus
     *  anciens sont demandés à la finance quand un calcul en a besoin. */
    static final int SYNC_PAST_MONTHS = 12;
    private static final Duration RETRY_AFTER = Duration.ofMinutes(15);
    private static final MathContext MC = new MathContext(16, RoundingMode.HALF_UP);

    /** AVG = taux moyen du mois (flux : paie, coûts) ; MONTH_END = fin de mois (soldes). */
    public enum RateKind { AVG, MONTH_END }

    /** Valeur en EUR d'une unité ; {@code month} = mois d'où vient le taux (≠ mois demandé si emprunté). */
    public record EurRate(BigDecimal eurPerUnit, boolean approximate, YearMonth month) {}

    /** 1 unité de la devise de départ = {@code value} unités de la devise d'arrivée. */
    public record Rate(BigDecimal value, boolean approximate) {}

    public record Result(BigDecimal amount, boolean approximate) {}

    /** Une ligne du mois, pour l'écran (sélecteur de devise). */
    public record MonthRate(String currencyCode, BigDecimal rateToEur, boolean approximate,
                            BigDecimal monthEndRateToEur, boolean monthEndApproximate,
                            LocalDateTime syncedAt) {}

    private final PayrollMonthlyFxRateRepository repo;
    private final RestTemplate restTemplate;
    private final Map<YearMonth, Instant> lastFetch = new ConcurrentHashMap<>();

    @Value("${app.facturation-service-url:http://localhost:8892}")
    private String facturationServiceUrl;

    public PayrollMonthlyFxService(PayrollMonthlyFxRateRepository repo, RestTemplate restTemplate) {
        this.repo = repo;
        this.restTemplate = restTemplate;
    }

    public YearMonth currentMonth() {
        return YearMonth.now(ZONE);
    }

    // ── Taux ───────────────────────────────────────────────────────────────────

    /** Valeur en EUR d'une unité de {@code currency} pour {@code month} (nul = mois en cours). */
    public Optional<EurRate> eurRate(String currency, YearMonth month, RateKind kind) {
        if (currency == null || currency.isBlank()) return Optional.empty();
        String code = currency.trim().toUpperCase();
        YearMonth ym = month != null ? month : currentMonth();
        if ("EUR".equals(code)) return Optional.of(new EurRate(BigDecimal.ONE, false, ym));
        RateKind k = kind != null ? kind : RateKind.AVG;

        Optional<PayrollMonthlyFxRate> row = find(code, ym);
        if (row.isEmpty() && fetchMonth(ym)) row = find(code, ym);
        if (row.isPresent()) return Optional.ofNullable(toEurRate(row.get(), k, false));

        // Finance injoignable ou mois inconnu : mois en cache le plus proche, antérieur d'abord.
        return repo.findByCurrencyCode(code).stream()
                .filter(r -> usable(r.getRateToEur()))
                .min(Comparator.<PayrollMonthlyFxRate>comparingLong(r -> Math.abs(distance(ym, r)))
                        .thenComparing(r -> distance(ym, r) < 0 ? 0 : 1))
                .map(r -> toEurRate(r, k, true));
    }

    /** Taux de {@code from} vers {@code to} pour {@code month}, composé par l'EUR. */
    public Optional<Rate> rate(String from, String to, YearMonth month, RateKind kind) {
        if (from == null || to == null || from.isBlank() || to.isBlank()) return Optional.empty();
        if (from.trim().equalsIgnoreCase(to.trim())) return Optional.of(new Rate(BigDecimal.ONE, false));
        Optional<EurRate> f = eurRate(from, month, kind);
        if (f.isEmpty()) return Optional.empty();
        Optional<EurRate> t = eurRate(to, month, kind);
        if (t.isEmpty()) return Optional.empty();
        return Optional.of(new Rate(f.get().eurPerUnit().divide(t.get().eurPerUnit(), MC),
                f.get().approximate() || t.get().approximate()));
    }

    /** {@code amount} converti, vide si l'une des deux devises n'a aucun taux. */
    public Optional<Result> convert(BigDecimal amount, String from, String to, YearMonth month, RateKind kind) {
        if (amount == null) return Optional.empty();
        return rate(from, to, month, kind)
                .map(r -> new Result(amount.multiply(r.value()).setScale(4, RoundingMode.HALF_UP), r.approximate()));
    }

    /** Toutes les devises du mois (demandé à la finance s'il n'est pas en cache). */
    public List<MonthRate> ratesForMonth(YearMonth month) {
        YearMonth ym = month != null ? month : currentMonth();
        List<PayrollMonthlyFxRate> rows = repo.findByPeriodYearAndPeriodMonth(ym.getYear(), ym.getMonthValue());
        if (rows.isEmpty() && fetchMonth(ym)) {
            rows = repo.findByPeriodYearAndPeriodMonth(ym.getYear(), ym.getMonthValue());
        }
        return rows.stream()
                .sorted(Comparator.comparing(PayrollMonthlyFxRate::getCurrencyCode))
                .map(r -> new MonthRate(r.getCurrencyCode(), r.getRateToEur(), r.isRateApproximate(),
                        r.getMonthEndRateToEur(), r.isMonthEndApproximate(), r.getSyncedAt()))
                .toList();
    }

    /** Date de la dernière synchro du taux de {@code currency} pour {@code month}. */
    public Optional<LocalDateTime> syncedAt(String currency, YearMonth month) {
        if (currency == null) return Optional.empty();
        YearMonth ym = month != null ? month : currentMonth();
        return find(currency.trim().toUpperCase(), ym).map(PayrollMonthlyFxRate::getSyncedAt);
    }

    // ── Synchro ────────────────────────────────────────────────────────────────

    /** Synchro périodique (ProfileSyncService, toutes les 15 min) : mois en cours + 12 précédents. */
    public int syncRecentMonths() {
        YearMonth now = currentMonth();
        return syncRange(now.minusMonths(SYNC_PAST_MONTHS), now);
    }

    /**
     * Recopie les taux de la finance pour les mois {@code from}..{@code to} (mise à jour des lignes
     * existantes, création des autres). Une devise absente de la réponse garde sa ligne.
     *
     * @return le nombre de lignes écrites
     * @throws org.springframework.web.client.RestClientException si la finance ne répond pas
     */
    public int syncRange(YearMonth from, YearMonth to) {
        String url = facturationServiceUrl + "/api/fact/ref/fx-rates/monthly?from=" + from + "&to=" + to;
        ResponseEntity<List<Map<String, Object>>> response = restTemplate.exchange(
                url, HttpMethod.GET, null, new ParameterizedTypeReference<>() {});
        List<Map<String, Object>> body = response.getBody();
        if (body == null || body.isEmpty()) {
            log.warn("Taux mensuels : {} n'a renvoyé aucun taux", url);
            return 0;
        }

        Map<YearMonth, Map<String, PayrollMonthlyFxRate>> existing = new HashMap<>();
        LocalDateTime now = LocalDateTime.now();
        List<PayrollMonthlyFxRate> toSave = new ArrayList<>();
        for (Map<String, Object> m : body) {
            final YearMonth ym;
            try {
                ym = YearMonth.parse(String.valueOf(m.get("month")));
            } catch (Exception e) {
                continue;
            }
            String code = String.valueOf(m.get("currencyCode")).trim().toUpperCase();
            BigDecimal rate = decimal(m.get("rateToEur"));
            if (code.length() != 3 || !usable(rate)) continue;
            PayrollMonthlyFxRate row = existing
                    .computeIfAbsent(ym, k -> {
                        Map<String, PayrollMonthlyFxRate> byCode = new HashMap<>();
                        repo.findByPeriodYearAndPeriodMonth(k.getYear(), k.getMonthValue())
                                .forEach(r -> byCode.put(r.getCurrencyCode(), r));
                        return byCode;
                    })
                    .computeIfAbsent(code, c -> {
                        PayrollMonthlyFxRate r = new PayrollMonthlyFxRate();
                        r.setCurrencyCode(c);
                        r.setPeriodYear(ym.getYear());
                        r.setPeriodMonth(ym.getMonthValue());
                        return r;
                    });
            BigDecimal monthEnd = decimal(m.get("monthEndRateToEur"));
            row.setRateToEur(rate);
            row.setRateApproximate(Boolean.TRUE.equals(m.get("approximate")));
            row.setMonthEndRateToEur(usable(monthEnd) ? monthEnd : null);
            row.setMonthEndApproximate(!usable(monthEnd) || Boolean.TRUE.equals(m.get("monthEndApproximate")));
            row.setSyncedAt(now);
            toSave.add(row);
        }
        repo.saveAll(toSave);
        log.info("Taux mensuels : {} taux synchronisés ({} → {})", toSave.size(), from, to);
        return toSave.size();
    }

    /** Demande un mois absent du cache à la finance ; vrai si des taux ont été écrits. */
    private boolean fetchMonth(YearMonth ym) {
        Instant now = Instant.now();
        Instant last = lastFetch.get(ym);
        if (last != null && last.plus(RETRY_AFTER).isAfter(now)) return false;
        lastFetch.put(ym, now);
        try {
            return syncRange(ym, ym) > 0;
        } catch (Exception e) {
            log.warn("Taux mensuels : mois {} indisponible auprès de la finance ({})", ym, e.getMessage());
            return false;
        }
    }

    // ── Outils ─────────────────────────────────────────────────────────────────

    private Optional<PayrollMonthlyFxRate> find(String code, YearMonth ym) {
        return repo.findByCurrencyCodeAndPeriodYearAndPeriodMonth(code, ym.getYear(), ym.getMonthValue())
                .filter(r -> usable(r.getRateToEur()));
    }

    private static EurRate toEurRate(PayrollMonthlyFxRate r, RateKind kind, boolean borrowed) {
        YearMonth from = YearMonth.of(r.getPeriodYear(), r.getPeriodMonth());
        if (kind == RateKind.MONTH_END && usable(r.getMonthEndRateToEur())) {
            return new EurRate(r.getMonthEndRateToEur(), borrowed || r.isMonthEndApproximate(), from);
        }
        // Pas de taux de fin de mois : le taux moyen du mois, marqué provisoire.
        return new EurRate(r.getRateToEur(),
                borrowed || r.isRateApproximate() || kind == RateKind.MONTH_END, from);
    }

    /** Mois de la ligne moins mois demandé (négatif = antérieur). */
    private static long distance(YearMonth wanted, PayrollMonthlyFxRate r) {
        return (r.getPeriodYear() * 12L + r.getPeriodMonth()) - (wanted.getYear() * 12L + wanted.getMonthValue());
    }

    private static BigDecimal decimal(Object o) {
        if (o == null) return null;
        try {
            return new BigDecimal(o.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean usable(BigDecimal r) {
        return r != null && r.signum() > 0;
    }
}

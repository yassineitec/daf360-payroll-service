package com.daf360.payroll.engine;

import com.daf360.payroll.engine.PayrollSimulatorService.PayrollResult;
import com.daf360.payroll.engine.PayrollSimulatorService.TaxOptions;
import com.daf360.payroll.engine.PayrollSimulatorService.TrCnssExcessMode;
import com.daf360.payroll.engine.PayrollSimulatorService.TrRule;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.PayrollRubrique;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test bench on a real payroll journal of the external bureau (Sage), one sheet per month (JP01 … JP 06).
 *
 * <p><b>The journal is confidential and never stored in the repository.</b> The test runs only when its
 * path is given: {@code -Dpayroll.bench.journal=<path to .xlsx>} or the env variable
 * {@code PAYROLL_BENCH_JOURNAL}; otherwise it is skipped. It prints counts only — never a name or an
 * identifier.
 *
 * <p>Per payslip row: salary gross subject to CNSS = CNSS / 9.68 %; everything else in the gross (meal
 * voucher as paid, non-CNSS items) is passed as a fixed taxable credit — the bench checks the CNSS, the
 * taxable base, the IRPP and the CSS, not the meal voucher gross-up (its rule is still unknown). The cumuls
 * (taxable, IRPP, CSS already withheld) are summed from the employee's previous rows of the journal, and the
 * family deduction is the one that reproduces the employee's January payslip (single, or married + 0–4
 * children). Skipped: rows with no CNSS (exempt contracts), employees absent in January or whose family
 * deduction is not single/married + 0–4 children.
 */
class PayrollJournalBenchTest {

    private static final String[] SHEETS = {"JP01", "JP02", "JP03", "JP 04", "JP 05", "JP 06"};
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final BigDecimal CNSS_RATE = new BigDecimal("0.0968");

    private final PayrollSimulatorService simulator = new PayrollSimulatorService(
            new IrppCalculatorService(new ObjectMapper()),
            new ConvergenceEngine(),
            new TopologicalEvaluator(new FormulaEvaluatorService()));

    private static ParameterSet tunisia() {
        ParameterSet ps = new ParameterSet();
        ps.setIrppBrackets("[" +
                "{\"lower\":0,\"upper\":5000,\"rate\":0}," +
                "{\"lower\":5000,\"upper\":10000,\"rate\":0.15}," +
                "{\"lower\":10000,\"upper\":20000,\"rate\":0.25}," +
                "{\"lower\":20000,\"upper\":30000,\"rate\":0.30}," +
                "{\"lower\":30000,\"upper\":40000,\"rate\":0.33}," +
                "{\"lower\":40000,\"upper\":50000,\"rate\":0.36}," +
                "{\"lower\":50000,\"upper\":70000,\"rate\":0.38}," +
                "{\"lower\":70000,\"upper\":null,\"rate\":0.40}]");
        ps.setConvergenceTolerance(new BigDecimal("0.01"));
        ps.setMaxConvergenceIterations(50);
        ps.setAbattementRatePct(new BigDecimal("0.10"));
        ps.setAbattementAnnualCap(new BigDecimal("2000"));
        ps.setFamilyDeductionMarriedAmount(new BigDecimal("300"));
        ps.setFamilyDeductionPerChildAmount(new BigDecimal("100"));
        ps.setFamilyDeductionMaxChildren(4);
        return ps;
    }

    private static List<SocialChargeRate> rates() {
        return List.of(rate("CNSS", "0.0968", "0.1657", "GROSS"), rate("CSS", "0.005", "0", "TAXABLE_BASE2"));
    }

    private static SocialChargeRate rate(String code, String ee, String er, String base) {
        SocialChargeRate r = new SocialChargeRate();
        r.setContractType("CDI");
        r.setChargeCode(code);
        r.setChargeLabel(code);
        r.setEmployeeRate(new BigDecimal(ee));
        r.setEmployerRate(new BigDecimal(er));
        r.setBaseCalculation(base);
        r.setEvalOrder(0);
        return r;
    }

    /** Meal voucher as paid + other non-CNSS items: taxable, not subject to social charges. */
    private static PayrollRubrique taxableNonSocial(BigDecimal amount) {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("NON_CNSS");
        r.setLabelFr("Éléments hors CNSS");
        r.setNature("AVANTAGE");
        r.setCalcMode("FIXE_MENSUEL");
        r.setAmount(amount);
        r.setDirection("CREDIT");
        r.setIsSubjectToIrpp(true);
        r.setIsSubjectToSocialCharges(false);
        r.setIsActive(true);
        return r;
    }

    /** One payslip row: only the amounts the bench needs. */
    record Slip(int month, BigDecimal brut, BigDecimal cnss, BigDecimal imposable, BigDecimal irpp, BigDecimal css) {}

    /** Amounts needed by the meal-voucher bench (no identifier). */
    record TrSlip(int month, BigDecimal base, BigDecimal presence, BigDecimal transport, BigDecimal tr,
                  BigDecimal avanceTr, BigDecimal net, boolean clean) {}

    private static File journal() {
        String path = System.getProperty("payroll.bench.journal", System.getenv("PAYROLL_BENCH_JOURNAL"));
        return path == null || path.isBlank() ? null : new File(path);
    }

    @Test
    @DisplayName("Banc d'essai : journal de paie réel (si fourni) — CNSS, imposable, IRPP, CSS à 0,5 DT")
    void journalBench() throws Exception {
        File file = journal();
        Assumptions.assumeTrue(file != null && file.isFile(),
                "no journal given (-Dpayroll.bench.journal or PAYROLL_BENCH_JOURNAL): skipped");

        Map<String, TreeMap<Integer, Slip>> byEmployee = read(file);
        int rows = 0, skipped = 0, irppOk = 0, cssOk = 0, cnssOk = 0, impOk = 0, allOk = 0;
        int noJanuary = 0, unknownFamily = 0, exempt = 0;
        Map<String, Integer> missByMonth = new TreeMap<>();

        for (TreeMap<Integer, Slip> slips : byEmployee.values()) {
            Slip jan = slips.get(1);
            if (jan == null) { noJanuary++; skipped += slips.size(); continue; }
            int[] family = jan.cnss().signum() == 0 ? null : familyFromJanuary(jan);
            if (family == null) {
                if (jan.cnss().signum() == 0) exempt += slips.size(); else unknownFamily += slips.size();
                skipped += slips.size();
                continue;
            }
            BigDecimal taxableYtd = BigDecimal.ZERO, irppYtd = BigDecimal.ZERO, cssYtd = BigDecimal.ZERO;
            for (Slip s : slips.values()) {
                if (s.cnss().signum() == 0) { exempt++; skipped++; }
                else {
                    PayrollResult r = run(s, family, taxableYtd, irppYtd, cssYtd);
                    BigDecimal salary = salaryGross(s);
                    BigDecimal credit = s.brut().subtract(salary);
                    BigDecimal cnss = salary.add(credit).subtract(r.taxableBase());
                    BigDecimal css = r.employeeCharges().subtract(cnss);
                    boolean i = close(r.irppAmount(), s.irpp()), c = close(css, s.css()),
                            n = close(cnss, s.cnss()), t = close(r.taxableBase(), s.imposable());
                    rows++;
                    irppOk += i ? 1 : 0; cssOk += c ? 1 : 0; cnssOk += n ? 1 : 0; impOk += t ? 1 : 0;
                    if (i && c && n && t) allOk++;
                    else missByMonth.merge("month " + s.month(), 1, Integer::sum);
                }
                taxableYtd = taxableYtd.add(s.imposable());
                irppYtd = irppYtd.add(s.irpp());
                cssYtd = cssYtd.add(s.css());
            }
        }

        System.out.printf(Locale.ROOT, "BENCH|rows checked %d | skipped %d (exempt %d, not in January %d, family unknown %d)%n",
                rows, skipped, exempt, noJanuary, unknownFamily);
        System.out.printf(Locale.ROOT, "BENCH|within 0.5 DT: CNSS %d (%.1f%%) | imposable %d (%.1f%%) | IRPP %d (%.1f%%) | CSS %d (%.1f%%) | all four %d (%.1f%%)%n",
                cnssOk, pct(cnssOk, rows), impOk, pct(impOk, rows), irppOk, pct(irppOk, rows),
                cssOk, pct(cssOk, rows), allOk, pct(allOk, rows));
        System.out.println("BENCH|rows with a miss, by month: " + missByMonth);

        assertThat(rows).isPositive();
        // floors at the level reached on the 2026 journal (Jan–Jun): a drop means a regression
        assertThat(pct(cnssOk, rows)).isGreaterThanOrEqualTo(99.0);
        assertThat(pct(irppOk, rows)).isGreaterThanOrEqualTo(97.0);
        assertThat(pct(cssOk, rows)).isGreaterThanOrEqualTo(97.0);
    }

    private static PayrollRubrique fixed(String code, BigDecimal amount) {
        PayrollRubrique r = taxableNonSocial(amount);
        r.setCode(code);
        r.setIsSubjectToSocialCharges(true);
        return r;
    }

    private static PayrollRubrique voucher() {
        PayrollRubrique r = new PayrollRubrique();
        r.setCode("TICKETS_RESTO");
        r.setLabelFr("Tickets restaurant");
        r.setNature("AVANTAGE");
        r.setCalcMode(PayrollSimulatorService.CALC_MODE_NET_GARANTI);
        r.setAmount(new BigDecimal("198"));
        r.setDirection("CREDIT");
        r.setIsActive(true);
        return r;
    }

    /**
     * Meal voucher with the default Sage rule (no setting): months without variable pay items, full month,
     * a voucher, a round net to pay (the contract net). Gross to net from the base salary, and net to gross from
     * the net to pay, with the month's cumuls from the journal. Presence and transport are fixed pay items, so
     * the bisection runs on the base salary like Sage's.
     */
    @Test
    @DisplayName("Banc d'essai TR (règle Sage par défaut) : TR, IRPP, CSS, net arrondi ; net → brut : salaire de base")
    void journalBench_mealVoucher() throws Exception {
        File file = journal();
        Assumptions.assumeTrue(file != null && file.isFile(),
                "no journal given (-Dpayroll.bench.journal or PAYROLL_BENCH_JOURNAL): skipped");
        Map<String, TreeMap<Integer, Slip>> byEmployee = read(file);
        int rows = 0, trExact = 0, trHalf = 0, irppHalf = 0, cssHalf = 0, netEq = 0, baseExact = 0, baseHalf = 0,
                trBackHalf = 0, allHalf = 0;
        for (Map.Entry<String, TreeMap<Integer, Slip>> e : byEmployee.entrySet()) {
            TreeMap<Integer, Slip> slips = e.getValue();
            TreeMap<Integer, TrSlip> trs = TR_SLIPS.get(e.getKey());
            Slip jan = slips.get(1);
            if (jan == null || jan.cnss().signum() == 0 || trs == null) continue;
            int[] family = familyFromJanuary(jan);
            if (family == null) continue;
            BigDecimal taxableYtd = BigDecimal.ZERO, irppYtd = BigDecimal.ZERO, cssYtd = BigDecimal.ZERO;
            for (Slip s : slips.values()) {
                TrSlip t = trs.get(s.month());
                boolean eligible = t != null && t.clean() && t.tr().signum() > 0 && t.avanceTr().signum() > 0
                        && s.cnss().signum() > 0 && s.irpp().signum() > 0
                        && t.net().remainder(BigDecimal.TEN).signum() == 0;
                if (eligible) {
                    TaxOptions o = new TaxOptions(null, s.month(), taxableYtd, null,
                            t.avanceTr().divide(new BigDecimal("9"), 0, RoundingMode.HALF_UP).intValue(),
                            TrRule.ofMode(TrCnssExcessMode.NONE), irppYtd, cssYtd);
                    List<PayrollRubrique> rubriques = List.of(fixed("PR_PRES", t.presence()),
                            fixed("PR_TRANS", t.transport()), voucher());
                    PayrollResult fwd = simulator.computeFromGross(t.base(), tunisia(), rates(), List.of(), rubriques,
                            "CDI", 22, family[0] == 1, family[1], o);
                    BigDecimal tr = fwd.netGarantiLines().get(0).gross();
                    BigDecimal cnss = t.base().add(t.presence()).add(t.transport()).multiply(CNSS_RATE);
                    BigDecimal css = fwd.employeeCharges().subtract(cnss);
                    BigDecimal netPaid = fwd.netInHand().setScale(0, RoundingMode.CEILING);
                    PayrollResult back = simulator.computeFromNet(t.net(), tunisia(), rates(), List.of(), rubriques,
                            "CDI", 22, family[0] == 1, family[1], o);
                    rows++;
                    BigDecimal trBack = back.netGarantiLines().get(0).gross();
                    BigDecimal baseBack = back.gross().subtract(trBack);          // result gross includes the voucher
                    boolean a = close(tr, t.tr()), b = close(fwd.irppAmount(), s.irpp()), c = close(css, s.css()),
                            d = netPaid.compareTo(t.net()) == 0, f = close(baseBack, t.base()),
                            g = close(trBack, t.tr());
                    trExact += tr.subtract(t.tr()).abs().compareTo(new BigDecimal("0.0015")) <= 0 ? 1 : 0;
                    baseExact += baseBack.subtract(t.base()).abs().compareTo(new BigDecimal("0.0015")) <= 0 ? 1 : 0;
                    trHalf += a ? 1 : 0;
                    irppHalf += b ? 1 : 0;
                    cssHalf += c ? 1 : 0;
                    netEq += d ? 1 : 0;
                    baseHalf += f ? 1 : 0;
                    trBackHalf += g ? 1 : 0;
                    if (a && b && c && d) allHalf++;
                }
                taxableYtd = taxableYtd.add(s.imposable());
                irppYtd = irppYtd.add(s.irpp());
                cssYtd = cssYtd.add(s.css());
            }
        }
        System.out.printf(Locale.ROOT, "BENCH-TR|rows %d | gross->net: TR exact(millime) %d, TR<=0.5 %d (%.1f%%), IRPP<=0.5 %d (%.1f%%), CSS<=0.5 %d (%.1f%%), net paid equal %d (%.1f%%), all four %d (%.1f%%)%n",
                rows, trExact, trHalf, pct(trHalf, rows), irppHalf, pct(irppHalf, rows), cssHalf, pct(cssHalf, rows),
                netEq, pct(netEq, rows), allHalf, pct(allHalf, rows));
        System.out.printf(Locale.ROOT, "BENCH-TR|net->gross: base exact(millime) %d, base<=0.5 %d (%.1f%%), TR<=0.5 %d (%.1f%%)%n",
                baseExact, baseHalf, pct(baseHalf, rows), trBackHalf, pct(trBackHalf, rows));
        assertThat(rows).isPositive();
    }

    private PayrollResult run(Slip s, int[] family, BigDecimal taxableYtd, BigDecimal irppYtd, BigDecimal cssYtd) {
        BigDecimal salary = salaryGross(s);
        BigDecimal credit = s.brut().subtract(salary);
        List<PayrollRubrique> rubriques = credit.signum() > 0 ? List.of(taxableNonSocial(credit)) : List.of();
        TaxOptions o = s.month() == 1
                ? new TaxOptions(null, 1, BigDecimal.ZERO, null, null, TrRule.ofMode(TrCnssExcessMode.NONE),
                        BigDecimal.ZERO, BigDecimal.ZERO)
                : new TaxOptions(null, s.month(), taxableYtd, null, null, TrRule.ofMode(TrCnssExcessMode.NONE),
                        irppYtd, cssYtd);
        return simulator.computeFromGross(salary, tunisia(), rates(), List.of(), rubriques, "CDI", 22,
                family[0] == 1, family[1], o);
    }

    /** Single, or married + 0–4 children: the one whose January IRPP and CSS match the payslip; null if none. */
    private int[] familyFromJanuary(Slip jan) {
        int[][] options = {{0, 0}, {1, 0}, {1, 1}, {1, 2}, {1, 3}, {1, 4}};
        for (int[] f : options) {
            PayrollResult r = run(jan, f, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
            BigDecimal cnss = jan.brut().subtract(r.taxableBase());
            if (close(r.irppAmount(), jan.irpp()) && close(r.employeeCharges().subtract(cnss), jan.css())) return f;
        }
        return null;
    }

    private static BigDecimal salaryGross(Slip s) {
        return s.cnss().divide(CNSS_RATE, 3, RoundingMode.HALF_UP);
    }

    private static boolean close(BigDecimal a, BigDecimal b) {
        return a.subtract(b).abs().compareTo(HALF) <= 0;
    }

    private static double pct(int n, int total) {
        return total == 0 ? 0 : 100.0 * n / total;
    }

    // ── reading the journal (amount columns only; the identifier column is used as a map key, never printed) ──

    private static final Map<String, TreeMap<Integer, TrSlip>> TR_SLIPS = new LinkedHashMap<>();
    private static final String[] VARIABLE = {"PRIME OBJEC", "PR AID", "PR EXC", "HS", "CP", "RAPPEL"};

    private static Map<String, TreeMap<Integer, Slip>> read(File file) throws Exception {
        Map<String, TreeMap<Integer, Slip>> out = new LinkedHashMap<>();
        TR_SLIPS.clear();
        try (Workbook wb = WorkbookFactory.create(file, null, true)) {
            for (int m = 1; m <= SHEETS.length; m++) {
                Sheet sheet = wb.getSheet(SHEETS[m - 1]);
                if (sheet == null) continue;
                Map<String, Integer> col = header(sheet.getRow(sheet.getFirstRowNum()));
                for (Row row : sheet) {
                    if (row.getRowNum() == sheet.getFirstRowNum()) continue;
                    String key = text(row.getCell(col.get("MAT.")));
                    String name = col.containsKey("NOM") ? text(row.getCell(col.get("NOM"))) : "";
                    if (!key.matches("\\d+(\\.0)?") || name.isBlank()) continue;
                    BigDecimal brut = number(row, col, "BRUT");
                    if (brut.signum() <= 0) continue;
                    Slip s = new Slip(m, brut, number(row, col, "CNSS"), number(row, col, "IMPOSABLE"),
                            number(row, col, "IRPP"), number(row, col, "CSS"));
                    out.computeIfAbsent(key, k -> new TreeMap<>()).put(m, s);
                    boolean clean = number(row, col, "NOMBRE").compareTo(BigDecimal.ONE) == 0;
                    for (String v : VARIABLE) clean &= number(row, col, v).signum() == 0;
                    BigDecimal net = col.containsKey("SALAIRE NET") ? number(row, col, "SALAIRE NET") : number(row, col, "NET");
                    TR_SLIPS.computeIfAbsent(key, k -> new TreeMap<>()).put(m, new TrSlip(m, number(row, col, "BASE"),
                            number(row, col, "PR PRES"), number(row, col, "PR TRANS"), number(row, col, "TICK RESTAU"),
                            number(row, col, "AVANCE TR"), net, clean));
                }
            }
        }
        return out;
    }

    private static Map<String, Integer> header(Row row) {
        Map<String, Integer> col = new HashMap<>();
        for (Cell c : row) {
            String h = text(c).trim().toUpperCase(Locale.ROOT);
            if (!h.isEmpty()) col.putIfAbsent(h, c.getColumnIndex());
        }
        return col;
    }

    private static BigDecimal number(Row row, Map<String, Integer> col, String name) {
        Integer i = col.get(name);
        if (i == null) return BigDecimal.ZERO;
        Cell c = row.getCell(i);
        if (c == null) return BigDecimal.ZERO;
        CellType t = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        if (t == CellType.NUMERIC) return BigDecimal.valueOf(c.getNumericCellValue()).setScale(3, RoundingMode.HALF_UP);
        String v = text(c).replace(" ", "").replace(",", ".");
        try { return v.isEmpty() ? BigDecimal.ZERO : new BigDecimal(v).setScale(3, RoundingMode.HALF_UP); }
        catch (NumberFormatException e) { return BigDecimal.ZERO; }
    }

    private static String text(Cell c) {
        if (c == null) return "";
        CellType t = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        return switch (t) {
            case STRING -> c.getStringCellValue().trim();
            case NUMERIC -> BigDecimal.valueOf(c.getNumericCellValue()).stripTrailingZeros().toPlainString();
            default -> "";
        };
    }

    @SuppressWarnings("unused")
    private static List<String> sheets() { return new ArrayList<>(List.of(SHEETS)); }
}

package com.daf360.payroll.modules.employeeconfig.service;

import com.daf360.payroll.engine.FxSnapshotService;
import com.daf360.payroll.engine.PayrollSimulatorService;
import com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue;
import com.daf360.payroll.modules.employeeconfig.dto.CalculateNetRequest;
import com.daf360.payroll.modules.employeeconfig.dto.CalculateNetResponse;
import com.daf360.payroll.modules.employeeconfig.dto.EmployeePayrollConfigDto;
import com.daf360.payroll.modules.employeeconfig.dto.UpsertEmployeePayrollConfigRequest;
import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfig;
import com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfigHistory;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigHistoryRepository;
import com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigRepository;
import com.daf360.payroll.modules.parameterset.entity.ParameterSet;
import com.daf360.payroll.modules.parameterset.entity.SocialChargeRate;
import com.daf360.payroll.modules.parameterset.service.ParameterSetService;
import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.modules.ref.service.FxEntryConversionService;
import com.daf360.payroll.modules.simulation.client.HrEmployeeClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EmployeePayrollConfigServiceTest {

    @Mock EmployeePayrollConfigRepository repo;
    @Mock EmployeePayrollConfigHistoryRepository historyRepo;
    @Mock HrEmployeeClient hrEmployeeClient;
    @Mock ParameterSetService paramSetService;
    @Mock PayrollSimulatorService simulatorService;
    @Mock FxSnapshotService fxService;
    @Mock FxEntryConversionService fxEntryService;
    @Mock UsersRefRepository usersRefRepo;

    private static final FxSnapshotService.FxSnapshot TND =
            new FxSnapshotService.FxSnapshot("TND", new BigDecimal("0.30"), new BigDecimal("0.32"), new BigDecimal("0.28"));

    private EmployeePayrollConfigService service() {
        return new EmployeePayrollConfigService(
                repo, historyRepo, hrEmployeeClient, new EmployeeFamilyResolver(hrEmployeeClient),
                new ObjectMapper().findAndRegisterModules(), paramSetService, simulatorService, fxService, fxEntryService,
                usersRefRepo);
    }

    /** The simulator (gross → net) answers {@code net}. */
    private void engineNet(String net) {
        when(simulatorService.computeFromGross(
                any(BigDecimal.class), any(ParameterSet.class), anyList(), anyList(), anyList(),
                any(), anyInt(), any(), any()))
                .thenReturn(simResult(net, null));
    }

    private static PayrollSimulatorService.PayrollResult simResult(String net, String gross) {
        return new PayrollSimulatorService.PayrollResult(
                new BigDecimal(net), null, null, gross == null ? null : new BigDecimal(gross), null, null, null, null,
                null, null, null, 1, true, List.of());
    }

    /** Country 179 has an active parameter set (id 55) with no rates/benefits/rubriques. */
    private ParameterSet activeRules() {
        ParameterSet ps = new ParameterSet();
        ps.setId(55L);
        when(paramSetService.loadActiveEntity(179L)).thenReturn(ps);
        when(paramSetService.loadRates(55L)).thenReturn(List.of());
        when(paramSetService.loadBenefits(55L)).thenReturn(List.of());
        when(paramSetService.loadRubriques(55L)).thenReturn(List.of());
        return ps;
    }

    /** Verifies the simulator was asked for the net of {@code gross} with this contract/family. */
    private void verifySimulatorGross(String gross, String contract, Boolean married, Integer children) {
        verify(simulatorService).computeFromGross(
                eq(new BigDecimal(gross)), any(ParameterSet.class), anyList(), anyList(), anyList(),
                eq(contract), eq(22), eq(married), eq(children));
    }

    private void noActiveOldModelRules() {
        when(paramSetService.loadActiveEntity(anyLong())).thenThrow(new NoSuchElementException("none"));
    }

    private static UpsertEmployeePayrollConfigRequest req(String contract, String gross, String net, String currency) {
        return new UpsertEmployeePayrollConfigRequest(179L, contract, List.of(),
                gross == null ? null : new BigDecimal(gross), net == null ? null : new BigDecimal(net),
                "Ajustement", currency, null);
    }

    // ── V38: a salary change on an employee who already has one goes through approval ──

    private EmployeePayrollConfig savedConfig() {
        EmployeePayrollConfig existing = new EmployeePayrollConfig();
        existing.setProfileUserId(10L);
        existing.setPaysId(179L);
        existing.setContractType("CDI");
        existing.setCurrentGrossSalary(new BigDecimal("2500"));
        existing.setUpdatedAt(java.time.OffsetDateTime.now().minusDays(3));
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.of(existing));
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        engineNet("2000");
        return existing;
    }

    @Test
    void upsert_directSalaryChange_onAnAlreadyPaidEmployee_isRefused() {
        EmployeePayrollConfig existing = savedConfig();

        assertThrows(IllegalStateException.class, () -> service().upsert(10L, req("CDI", "2800", null, null), 1L));
        assertThrows(IllegalStateException.class, () -> service().upsert(10L, req("CDD", "2500", null, null), 1L));
        assertEquals(0, new BigDecimal("2500").compareTo(existing.getCurrentGrossSalary()));
        verify(historyRepo, never()).save(any());
    }

    @Test
    void upsert_sameSalaryResaved_isAllowed() {
        savedConfig();

        service().upsert(10L, req("CDI", "2500", null, null), 1L);

        verify(historyRepo).save(any());
    }

    @Test
    void applyApproved_bypassesTheGuard_andRecordsTheApprover() {
        EmployeePayrollConfig existing = savedConfig();
        java.time.OffsetDateTime at = java.time.OffsetDateTime.now();

        service().applyApproved(10L, req("CDI", "2800", null, null), 7L,
                new EmployeePayrollConfigService.Approval(42L, 99L, at));

        assertEquals(0, new BigDecimal("2800").compareTo(existing.getCurrentGrossSalary()));
        ArgumentCaptor<EmployeePayrollConfigHistory> h = ArgumentCaptor.forClass(EmployeePayrollConfigHistory.class);
        verify(historyRepo).save(h.capture());
        assertEquals(7L, h.getValue().getChangedBy());
        assertEquals(99L, h.getValue().getApprovedBy());
        assertEquals(42L, h.getValue().getSalaryChangeRequestId());
    }

    // ── Rémunération redesign (V37): effective date, benefits snapshot, history ──

    @Test
    void upsert_effectiveDate_storedOnConfigAndHistory_defaultsToToday() {
        activeRules();
        engineNet("2000");
        when(fxService.resolve(179L)).thenReturn(TND);
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        java.time.LocalDate first = java.time.LocalDate.of(2026, 12, 1);
        service().upsert(10L, new UpsertEmployeePayrollConfigRequest(179L, "CDI", List.of(),
                new BigDecimal("2500"), null, "Augmentation", null, first), 1L);
        service().upsert(10L, req("CDI", "2600", null, null), 1L);

        ArgumentCaptor<EmployeePayrollConfigHistory> saved = ArgumentCaptor.forClass(EmployeePayrollConfigHistory.class);
        verify(historyRepo, org.mockito.Mockito.times(2)).save(saved.capture());
        assertEquals(first, saved.getAllValues().get(0).getEffectiveDate());
        assertEquals(java.time.LocalDate.now(), saved.getAllValues().get(1).getEffectiveDate());
    }

    @Test
    void upsert_snapshotsSelectedBenefitsWithTheirAmounts() {
        ParameterSet ps = new ParameterSet();
        ps.setId(5L);
        when(paramSetService.loadActiveEntity(179L)).thenReturn(ps);
        when(paramSetService.loadRates(5L)).thenReturn(List.of());
        com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue meal = new com.daf360.payroll.modules.parameterset.entity.BenefitCatalogue();
        meal.setBenefitCode("MEAL");
        meal.setBenefitLabelFr("Tickets restaurant");
        meal.setMonthlyValue(new BigDecimal("198"));
        meal.setIsTaxable(false);
        when(paramSetService.loadBenefits(5L)).thenReturn(List.of(meal));
        when(paramSetService.loadRubriques(5L)).thenReturn(List.of());
        engineNet("2000");
        when(fxService.resolve(179L)).thenReturn(TND);
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service().upsert(10L, new UpsertEmployeePayrollConfigRequest(179L, "CDI", List.of("MEAL", "GONE"),
                new BigDecimal("2500"), null, "Embauche", null, null), 1L);

        ArgumentCaptor<EmployeePayrollConfigHistory> saved = ArgumentCaptor.forClass(EmployeePayrollConfigHistory.class);
        verify(historyRepo).save(saved.capture());
        String json = saved.getValue().getBenefitsSnapshot();
        assertTrue(json.contains("\"code\":\"MEAL\"") && json.contains("198") && json.contains("Tickets restaurant"), json);
        // A code no longer in the catalogue is kept, without an amount.
        assertTrue(json.contains("\"code\":\"GONE\""), json);
    }

    @Test
    void getHistory_previousValues_changerName_currency_andLegacyRowsWithoutSnapshot() {
        EmployeePayrollConfigHistory newer = historyRow(2L, "3000", "2300", 7L);
        newer.setBenefitsSnapshot("[{\"code\":\"MEAL\",\"labelFr\":\"Tickets restaurant\",\"labelEn\":null,\"monthlyValue\":198,\"taxable\":false}]");
        newer.setEffectiveDate(java.time.LocalDate.of(2026, 12, 1));
        EmployeePayrollConfigHistory older = historyRow(1L, "2500", "1950", 8L);
        older.setSelectedBenefitCodes("[\"MEAL\"]");
        when(historyRepo.findByProfileUserIdOrderByChangedAtDesc(10L)).thenReturn(List.of(newer, older));
        com.daf360.payroll.modules.ref.entity.UsersRef u = new com.daf360.payroll.modules.ref.entity.UsersRef();
        u.setId(7L);
        u.setFullName("Sana Ben Ali");
        when(usersRefRepo.findAllById(any())).thenReturn(List.of(u));
        when(fxService.resolve(179L)).thenReturn(TND);

        var list = service().getHistory(10L);

        assertEquals(2, list.size());
        assertEquals(new BigDecimal("2500"), list.get(0).previousGrossSalary());
        assertEquals(new BigDecimal("1950"), list.get(0).previousNetSalary());
        assertEquals("Sana Ben Ali", list.get(0).changedByName());
        assertEquals("TND", list.get(0).workingCurrency());
        assertEquals(java.time.LocalDate.of(2026, 12, 1), list.get(0).effectiveDate());
        assertEquals(0, new BigDecimal("198").compareTo(list.get(0).benefits().get(0).monthlyValue()));
        // Oldest row: nothing before it; user not synced; pre-V37 row → code only.
        assertNull(list.get(1).previousGrossSalary());
        assertNull(list.get(1).changedByName());
        assertEquals("MEAL", list.get(1).benefits().get(0).code());
        assertNull(list.get(1).benefits().get(0).monthlyValue());
    }

    private static EmployeePayrollConfigHistory historyRow(Long id, String gross, String net, Long changedBy) {
        EmployeePayrollConfigHistory h = new EmployeePayrollConfigHistory();
        h.setId(id);
        h.setProfileUserId(10L);
        h.setPaysId(179L);
        h.setContractType("CDI");
        h.setCurrentGrossSalary(new BigDecimal(gross));
        h.setCurrentNetSalary(new BigDecimal(net));
        h.setReason("r" + id);
        h.setChangedBy(changedBy);
        h.setChangedAt(java.time.OffsetDateTime.now().minusDays(id));
        return h;
    }

    // ── getOrDefault ───────────────────────────────────────────────────────

    @Test
    void getOrDefault_neverConfigured_returnsDefaultWithNullSalaries() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.empty());

        EmployeePayrollConfigDto dto = service().getOrDefault(10L);

        assertNull(dto.currentGrossSalary());
        assertNull(dto.currentNetSalary());
        assertEquals("CDI", dto.contractType());
        assertFalse(dto.familyFromHr());
    }

    @Test
    void getOrDefault_legacyRhContractCode_isNormalised() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.of(
                new HrEmployeeClient.HrEmployeeDto(10L, 179L, "FIXED_TERM", null, null, null, false, 0)));
        when(fxService.resolve(179L)).thenReturn(TND);

        assertEquals("CDD", service().getOrDefault(10L).contractType());
    }

    @Test
    void getOrDefault_familyComesFromRh_overStoredCopy() {
        EmployeePayrollConfig existing = new EmployeePayrollConfig();
        existing.setProfileUserId(10L);
        existing.setPaysId(179L);
        existing.setIsMarried(false);
        existing.setChildrenCount(0);
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.of(existing));
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.of(
                new HrEmployeeClient.HrEmployeeDto(10L, 179L, "CDI", null, null, null, true, 3)));
        when(fxService.resolve(179L)).thenReturn(TND);

        EmployeePayrollConfigDto dto = service().getOrDefault(10L);

        assertTrue(dto.isMarried());
        assertEquals(3, dto.childrenCount());
        assertTrue(dto.familyFromHr());
    }

    // ── calculateNet: simulator engine with the on-screen inputs ───────────

    @Test
    void calculateNet_usesSimulator_withOnScreenCountryAndContract_andRhFamily() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.of(
                new HrEmployeeClient.HrEmployeeDto(10L, 179L, "CDD", null, null, null, true, 2)));
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        engineNet("1579.55");

        CalculateNetResponse response = service().calculateNet(10L,
                new CalculateNetRequest(new BigDecimal("2070.28"), null, 179L, "PERMANENT"));

        assertEquals(new BigDecimal("1579.55"), response.netInHand());
        // Legacy contract code normalised; on-screen contract wins over RH's; family from RH.
        verifySimulatorGross("2070.28", "CDI", true, 2);
    }

    @Test
    void calculateNet_formValues_selectBenefitsAndFamily() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.empty());
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        BenefitCatalogue meal = new BenefitCatalogue();
        meal.setBenefitCode("MEAL");
        BenefitCatalogue transport = new BenefitCatalogue();
        transport.setBenefitCode("TRANSPORT");
        when(paramSetService.loadBenefits(55L)).thenReturn(List.of(meal, transport));
        engineNet("1500");

        service().calculateNet(10L, new BigDecimal("2000"), null,
                new com.daf360.payroll.modules.employeeconfig.dto.CalculationFormValues(
                        179L, "CDD", List.of("MEAL"), false, 1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BenefitCatalogue>> benefits = ArgumentCaptor.forClass(List.class);
        verify(simulatorService).computeFromGross(eq(new BigDecimal("2000")), any(ParameterSet.class), anyList(),
                benefits.capture(), anyList(), eq("CDD"), eq(22), eq(false), eq(1));
        assertEquals(List.of("MEAL"), benefits.getValue().stream().map(BenefitCatalogue::getBenefitCode).toList());
    }

    /** Both directions of the Configuration de paie go through the SAME simulator with the SAME
     *  parameter set — the engine of the Simulateur screen — so they agree with it and each other. */
    @Test
    void calculateNet_andCalculateGross_useTheSameSimulatorAndParameterSet() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.of(
                new HrEmployeeClient.HrEmployeeDto(10L, 179L, "CDI", null, null, null, false, 0)));
        when(fxService.resolve(179L)).thenReturn(TND);
        ParameterSet ps = activeRules();
        engineNet("1580.000");
        when(simulatorService.computeFromNet(
                any(BigDecimal.class), any(ParameterSet.class), anyList(), anyList(), anyList(),
                any(), anyInt(), any(), any()))
                .thenReturn(simResult("1580.000", "2104.567"));

        BigDecimal gross = service().calculateGross(10L, new BigDecimal("1580"), null).grossSalary();
        BigDecimal net = service().calculateNet(10L, new CalculateNetRequest(gross, null)).netInHand();

        assertEquals(new BigDecimal("1580.000"), net);
        verify(simulatorService).computeFromNet(eq(new BigDecimal("1580")), eq(ps), anyList(), anyList(), anyList(),
                eq("CDI"), eq(22), eq(false), eq(0));
        verify(simulatorService).computeFromGross(eq(new BigDecimal("2104.57")), eq(ps), anyList(), anyList(),
                anyList(), eq("CDI"), eq(22), eq(false), eq(0));
    }

    /** Jamais enregistré, pas de pays RH : les valeurs du formulaire suffisent au calcul
     *  (net → brut), et ce sont elles qui partent au moteur. */
    @Test
    void calculateGross_neverSaved_usesFormValues() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.empty());
        when(fxService.resolve(179L)).thenReturn(new com.daf360.payroll.engine.FxSnapshotService.FxSnapshot("TND", BigDecimal.ONE, new BigDecimal("0.3"), new BigDecimal("0.28")));

        ParameterSet ps = new ParameterSet();
        ps.setId(55L);
        when(paramSetService.loadActiveEntity(179L)).thenReturn(ps);
        when(paramSetService.loadRates(55L)).thenReturn(List.of());
        when(paramSetService.loadRubriques(55L)).thenReturn(List.of());
        BenefitCatalogue meal = new BenefitCatalogue();
        meal.setBenefitCode("MEAL");
        BenefitCatalogue transport = new BenefitCatalogue();
        transport.setBenefitCode("TRANSPORT");
        when(paramSetService.loadBenefits(55L)).thenReturn(List.of(meal, transport));

        when(simulatorService.computeFromNet(
                any(BigDecimal.class), any(ParameterSet.class), anyList(), anyList(), anyList(),
                any(String.class), anyInt(), any(), any()))
                .thenReturn(new PayrollSimulatorService.PayrollResult(
                        new BigDecimal("1580.000"), null, null, new BigDecimal("2104.567"), null, null, null, null,
                        null, null, null, 7, true, List.of()));

        com.daf360.payroll.modules.employeeconfig.dto.CalculateGrossResponse response = service().calculateGross(
                10L, new BigDecimal("1580"), null,
                new com.daf360.payroll.modules.employeeconfig.dto.CalculationFormValues(
                        179L, "CDD", List.of("MEAL"), true, 2));

        assertEquals(new BigDecimal("2104.57"), response.grossSalary());
        assertEquals(new BigDecimal("1580.000"), response.netInHand());

        ArgumentCaptor<String> contract = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Boolean> married = ArgumentCaptor.forClass(Boolean.class);
        ArgumentCaptor<Integer> children = ArgumentCaptor.forClass(Integer.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BenefitCatalogue>> benefits = ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(simulatorService).computeFromNet(
                eq(new BigDecimal("1580")), eq(ps), anyList(), benefits.capture(), anyList(),
                contract.capture(), eq(22), married.capture(), children.capture());
        assertEquals("CDD", contract.getValue());
        assertEquals(true, married.getValue());
        assertEquals(2, children.getValue());
        assertEquals(List.of("MEAL"), benefits.getValue().stream().map(BenefitCatalogue::getBenefitCode).toList());
    }

    @Test
    void calculateNet_convertsForeignInputCurrency() {
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        when(fxEntryService.convert(new BigDecimal("1000"), "EUR", "TND")).thenReturn(new BigDecimal("3400.00"));
        engineNet("2600");

        service().calculateNet(10L, new CalculateNetRequest(new BigDecimal("1000"), "EUR", 179L, "CDI"));

        verifySimulatorGross("3400.00", "CDI", false, 0);
    }

    @Test
    void calculateNet_nativeCurrency_isNoOp() {
        when(fxService.resolve(179L)).thenReturn(new FxSnapshotService.FxSnapshot("EUR", BigDecimal.ONE, null, null));
        when(fxEntryService.isNativeCurrency(179L, "TND")).thenReturn(true);
        activeRules();
        engineNet("1579.55");

        service().calculateNet(10L, new CalculateNetRequest(new BigDecimal("2070.28"), "TND", 179L, "CDI"));

        verifySimulatorGross("2070.28", "CDI", false, 0);
        verify(fxEntryService, never()).convert(any(BigDecimal.class), any(), any());
    }

    @Test
    void calculateNet_noCountryAnywhere_throws() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class, () -> service().calculateNet(10L,
                new CalculateNetRequest(new BigDecimal("5000"), null, null, null)));
        verifyNoInteractions(simulatorService);
    }

    // ── upsert ─────────────────────────────────────────────────────────────

    @Test
    void upsert_netIsRecomputedByEngine_notTakenFromClient_andPushedToRh() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        engineNet("3800.00");

        // Client sends a stale net (computed with other benefits/contract): ignored.
        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "5000.000", "9999", null), 99L);

        assertEquals(new BigDecimal("5000.000"), result.currentGrossSalary());
        assertEquals(new BigDecimal("3800.00"), result.currentNetSalary());
        ArgumentCaptor<EmployeePayrollConfigHistory> history = ArgumentCaptor.forClass(EmployeePayrollConfigHistory.class);
        verify(historyRepo).save(history.capture());
        assertEquals(new BigDecimal("3800.00"), history.getValue().getCurrentNetSalary());
        verify(hrEmployeeClient).pushCurrentNetSalary(10L, new BigDecimal("3800.00"));
        verifySimulatorGross("5000.000", "CDI", false, 0);
    }

    @Test
    void upsert_engineUnavailable_keepsClientNet() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        when(simulatorService.computeFromGross(
                any(BigDecimal.class), any(ParameterSet.class), anyList(), anyList(), anyList(),
                any(), anyInt(), any(), any()))
                .thenThrow(new IllegalStateException("engine failure"));

        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "5000", "3700", null), 99L);

        assertEquals(new BigDecimal("3700"), result.currentNetSalary());
    }

    @Test
    void upsert_noActiveParameterSet_keepsClientNet() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        noActiveOldModelRules();
        engineNet("1");

        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "5000", "3700", null), 99L);

        assertEquals(new BigDecimal("3700"), result.currentNetSalary());
        verifyNoInteractions(simulatorService);
    }

    @Test
    void upsert_convertsAndPersistsOriginalCurrency() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        when(fxEntryService.convert(new BigDecimal("1000"), "EUR", "TND")).thenReturn(new BigDecimal("3400.00"));
        engineNet("2600");

        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "1000", null, "eur"), 99L);

        assertEquals(new BigDecimal("3400.00"), result.currentGrossSalary());
        assertEquals("EUR", result.inputCurrency());
        assertEquals(new BigDecimal("1000"), result.inputAmountOriginal());
        assertEquals(new BigDecimal("2600"), result.currentNetSalary());
        verifySimulatorGross("3400.00", "CDI", false, 0);
    }

    @Test
    void upsert_staleConvertedEcho_isNotConvertedASecondTime() {
        // Stored: typed 1000 EUR → 3400 TND. An older client shows 3400 next to "EUR" and
        // sends it back on the next save — that must NOT become 3400 EUR → 11 560 TND.
        EmployeePayrollConfig existing = new EmployeePayrollConfig();
        existing.setId(1L);
        existing.setProfileUserId(10L);
        existing.setPaysId(179L);
        existing.setContractType("CDI");
        existing.setCurrentGrossSalary(new BigDecimal("3400.00"));
        existing.setInputCurrency("EUR");
        existing.setInputAmountOriginal(new BigDecimal("1000"));
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.of(existing));
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        noActiveOldModelRules();
        engineNet("2600");

        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "3400.00", null, "EUR"), 99L);

        assertEquals(new BigDecimal("3400.00"), result.currentGrossSalary());
        assertEquals("EUR", result.inputCurrency());
        assertEquals(new BigDecimal("1000"), result.inputAmountOriginal());
        verify(fxEntryService, never()).convert(any(BigDecimal.class), any(), any());
    }

    @Test
    void upsert_originalAmountResent_isConvertedNormally() {
        // The fixed clients send back the ORIGINAL typed amount: a normal conversion.
        EmployeePayrollConfig existing = new EmployeePayrollConfig();
        existing.setId(1L);
        existing.setProfileUserId(10L);
        existing.setPaysId(179L);
        existing.setCurrentGrossSalary(new BigDecimal("3400.00"));
        existing.setInputCurrency("EUR");
        existing.setInputAmountOriginal(new BigDecimal("1000"));
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.of(existing));
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        noActiveOldModelRules();
        when(fxEntryService.convert(new BigDecimal("1000"), "EUR", "TND")).thenReturn(new BigDecimal("3400.00"));
        engineNet("2600");

        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "1000", null, "EUR"), 99L);

        assertEquals(new BigDecimal("3400.00"), result.currentGrossSalary());
    }

    @Test
    void upsert_nativeCurrency_storesNullInputFields() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(new FxSnapshotService.FxSnapshot("EUR", BigDecimal.ONE, null, null));
        when(fxEntryService.isNativeCurrency(179L, "TND")).thenReturn(true);
        noActiveOldModelRules();
        engineNet("1579.55");

        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "2070.280", null, "TND"), 99L);

        assertEquals(new BigDecimal("2070.280"), result.currentGrossSalary());
        assertNull(result.inputCurrency());
        assertNull(result.inputAmountOriginal());
        verify(fxEntryService, never()).convert(any(BigDecimal.class), any(), any());
    }

    @Test
    void upsert_familyIsTakenFromRh_notResetToSingle() {
        // The Rémunération tab never sent the family fields; the save used to reset them to
        // "single, 0 children". Now RH supplies them and they're cached on the config.
        EmployeePayrollConfig existing = new EmployeePayrollConfig();
        existing.setProfileUserId(10L);
        existing.setPaysId(179L);
        existing.setIsMarried(true);
        existing.setChildrenCount(2);
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.of(existing));
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        engineNet("1500");
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.of(
                new HrEmployeeClient.HrEmployeeDto(10L, 179L, "CDI", null, null, null, true, 2)));

        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "2000", null, null), 99L);

        assertTrue(result.isMarried());
        assertEquals(2, result.childrenCount());
        assertTrue(existing.getIsMarried());
        assertEquals(2, existing.getChildrenCount());
        verifySimulatorGross("2000", "CDI", true, 2);
    }

    @Test
    void upsert_rhUnreachable_keepsCachedFamily() {
        EmployeePayrollConfig existing = new EmployeePayrollConfig();
        existing.setProfileUserId(10L);
        existing.setPaysId(179L);
        existing.setIsMarried(true);
        existing.setChildrenCount(2);
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.of(existing));
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        noActiveOldModelRules();
        engineNet("1500");
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.empty());

        EmployeePayrollConfigDto result = service().upsert(10L, req("CDI", "2000", null, null), 99L);

        assertTrue(result.isMarried());
        assertEquals(2, result.childrenCount());
        assertFalse(result.familyFromHr());
    }

    @Test
    void upsert_legacyContract_isNormalised_andUnpricedContractIsRefused() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(repo.save(any(EmployeePayrollConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(fxService.resolve(179L)).thenReturn(TND);
        ParameterSet ps = new ParameterSet();
        ps.setId(55L);
        when(paramSetService.loadActiveEntity(179L)).thenReturn(ps);
        SocialChargeRate cdi = new SocialChargeRate();
        cdi.setContractType("CDI");
        SocialChargeRate cdd = new SocialChargeRate();
        cdd.setContractType("CDD");
        when(paramSetService.loadRates(55L)).thenReturn(List.of(cdi, cdd));
        when(paramSetService.loadBenefits(55L)).thenReturn(List.of());
        when(paramSetService.loadRubriques(55L)).thenReturn(List.of());
        engineNet("1500");

        assertEquals("CDI", service().upsert(10L, req("PERMANENT", "2000", null, null), 99L).contractType());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service().upsert(10L, req("FREELANCE", "2000", null, null), 99L));
        assertTrue(ex.getMessage().contains("CDD, CDI"));
    }

    // ── Salary agreed at hiring → first salary ──

    private static com.daf360.payroll.modules.employeeconfig.dto.HiringSalaryRequest hiring(String net) {
        return new com.daf360.payroll.modules.employeeconfig.dto.HiringSalaryRequest(
                new BigDecimal(net), 179L, "CDI", java.time.LocalDate.of(2026, 12, 26));
    }

    /** The engine answers a net a little off the target, like the real one. */
    private void hiringEngine(boolean converged) {
        when(fxService.resolve(179L)).thenReturn(TND);
        activeRules();
        when(simulatorService.computeFromNet(any(BigDecimal.class), any(ParameterSet.class), anyList(), anyList(),
                anyList(), any(), anyInt(), any(), any()))
                .thenReturn(new PayrollSimulatorService.PayrollResult(new BigDecimal("1999.998"), null, null,
                        new BigDecimal("2612.345"), null, null, null, null, null, null, null, 9, converged, List.of()));
    }

    @Test
    void hiringSalary_firstSalary_keepsAgreedNet_fullYear_withHistory() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        when(hrEmployeeClient.findEmployeeByUserId(10L)).thenReturn(Optional.empty());
        hiringEngine(true);

        var saved = service().saveHiringSalary(10L, hiring("2000"), 99L);

        assertTrue(saved.saved());
        ArgumentCaptor<EmployeePayrollConfig> cfg = ArgumentCaptor.forClass(EmployeePayrollConfig.class);
        verify(repo).save(cfg.capture());
        assertEquals(new BigDecimal("2000"), cfg.getValue().getCurrentNetSalary());
        assertEquals(new BigDecimal("2612.35"), cfg.getValue().getCurrentGrossSalary());
        assertEquals(java.time.LocalDate.of(2026, 12, 26), cfg.getValue().getEffectiveDate());
        ArgumentCaptor<EmployeePayrollConfigHistory> h = ArgumentCaptor.forClass(EmployeePayrollConfigHistory.class);
        verify(historyRepo).save(h.capture());
        assertEquals(EmployeePayrollConfigService.HIRING_REASON, h.getValue().getReason());
        assertEquals(99L, h.getValue().getChangedBy());
        // The offer costing's inputs: no family, and the full-year overload (no tax months).
        verify(simulatorService).computeFromNet(eq(new BigDecimal("2000")), any(ParameterSet.class), anyList(),
                eq(List.of()), anyList(), eq("CDI"), eq(22), eq((Boolean) null), eq((Integer) null));
        verify(hrEmployeeClient, never()).pushCurrentNetSalary(any(), any());
    }

    @Test
    void hiringSalary_existingSalary_isNeverReplaced() {
        savedConfig();
        var result = service().saveHiringSalary(10L, hiring("3000"), 99L);
        assertTrue(result.alreadyExists());
        assertFalse(result.saved());
        assertEquals(new BigDecimal("2500"), result.grossSalary());
        verify(repo, never()).save(any());
        verify(historyRepo, never()).save(any());
    }

    @Test
    void hiringSalary_previewSavesNothing_andNoConvergenceIsRefused() {
        when(repo.findByProfileUserId(10L)).thenReturn(Optional.empty());
        hiringEngine(true);
        assertEquals(new BigDecimal("2612.35"), service().previewHiringSalary(10L, hiring("2000")).grossSalary());
        hiringEngine(false);
        assertThrows(IllegalArgumentException.class, () -> service().saveHiringSalary(10L, hiring("2000"), 99L));
        verify(repo, never()).save(any());
        verify(historyRepo, never()).save(any());
    }
}

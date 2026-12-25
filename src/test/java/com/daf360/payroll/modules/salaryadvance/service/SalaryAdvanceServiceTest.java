package com.daf360.payroll.modules.salaryadvance.service;

import com.daf360.payroll.modules.ref.repository.UsersRefRepository;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.modules.salaryadvance.client.HrAdvanceClient;
import com.daf360.payroll.modules.salaryadvance.client.HrAdvanceClient.EmployeeFacts;
import com.daf360.payroll.modules.salaryadvance.dto.SalaryAdvanceDtos.*;
import com.daf360.payroll.modules.salaryadvance.entity.*;
import com.daf360.payroll.modules.salaryadvance.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 *  1. Schedule — equal lines, remainder on the last, sums to the amount
 *  2. Schedule — consecutive months across a year boundary
 *  3. Eligibility — no RH profile → NO_PROFILE
 *  4. Eligibility — all blockers listed at once (seniority, open advance, departure)
 *  5. Submit — goes to PENDING_FINANCE; no ceiling on the amount without a threshold
 *  6. Submit — period above the rule's maximum is refused
 *  7. Finance approve — nobody approves their own advance
 *  8. Withdraw — refused once finance has decided
 *  9. Deducting the last line closes the advance (REPAID, nothing outstanding)
 * 10. Submit — above the country threshold → PENDING_DIRECTOR
 * 11. Approve — granted terms replace the asked ones, schedule built, contract « à signer »
 * 12. Approve — a grant above the threshold without the director's validation is refused
 * 13. Payout — refused while the contract is not signed (country requires it)
 */
@ExtendWith(MockitoExtension.class)
class SalaryAdvanceServiceTest {

    @Mock SalaryAdvanceRepository            advanceRepo;
    @Mock SalaryAdvanceInstallmentRepository installmentRepo;
    @Mock SalaryAdvancePolicyRepository      policyRepo;
    @Mock SalaryAdvanceHistoryRepository     historyRepo;
    @Mock UsersRefRepository                 usersRefRepo;
    @Mock UserContextService                 userContext;
    @Mock HrAdvanceClient                    hr;
    @Mock com.daf360.payroll.modules.confighistory.ConfigHistoryRecorder configHistory;
    @Mock com.daf360.payroll.modules.confighistory.ConfigHistoryService  configHistoryReader;
    @Mock com.daf360.payroll.modules.employeeconfig.repository.EmployeePayrollConfigRepository configRepo;

    @Mock com.daf360.payroll.modules.periodclosure.PeriodInputLockService inputLock;

    SalaryAdvanceService service;

    @org.junit.jupiter.api.BeforeEach
    void buildService() {
        service = new SalaryAdvanceService(advanceRepo, installmentRepo, policyRepo, historyRepo, usersRefRepo,
                userContext, hr, configHistory, configHistoryReader, configRepo, inputLock,
                java.time.Clock.systemDefaultZone());
    }

    private static final Long EMPLOYEE = 100L;
    private static final Long PAYROLL_USER = 200L;
    private static final Long PAYS = 179L;
    private static final String NOW = YearMonth.now().toString();

    private EmployeeFacts facts(boolean active, LocalDate hired, boolean leaving) {
        return new EmployeeFacts(EMPLOYEE, 1L, "Ali Ben Salah", PAYS, hired,
                active ? "ACTIVE" : "TERMINATED", active, leaving, "M-042", NOW);
    }

    private SalaryAdvancePolicy policy() {
        SalaryAdvancePolicy p = new SalaryAdvancePolicy();
        p.setPaysId(PAYS);
        p.setCurrency("TND");
        p.setMaxInstallments(3);
        p.setMinSeniorityMonths(3);
        p.setIsActive(true);
        return p;
    }

    private SalaryAdvance advance(SalaryAdvanceStatus status) {
        SalaryAdvance a = new SalaryAdvance();
        a.setId(7L);
        a.setProfileUserId(EMPLOYEE);
        a.setPaysId(PAYS);
        a.setCurrency("TND");
        a.setAmount(new BigDecimal("900.000"));
        a.setInstallments(3);
        a.setFirstDeductionMonth(YearMonth.now().atDay(1));
        a.setStatus(status);
        return a;
    }

    private void eligibleEmployee() {
        when(hr.employee(EMPLOYEE)).thenReturn(Optional.of(facts(true, LocalDate.now().minusYears(2), false)));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policy()));
    }

    // ── 1–2. Schedule ────────────────────────────────────────────────────────

    @Test
    void schedule_splitsEqually_lastLineTakesRemainder() {
        List<SalaryAdvanceInstallment> lines =
                SalaryAdvanceService.buildSchedule(7L, new BigDecimal("1000.000"), 3, YearMonth.of(2026, 10));

        assertThat(lines).extracting(SalaryAdvanceInstallment::getAmount)
                .containsExactly(new BigDecimal("333.333"), new BigDecimal("333.333"), new BigDecimal("333.334"));
        assertThat(lines).allMatch(l -> l.getStatus() == InstallmentStatus.PLANNED);
    }

    @Test
    void schedule_monthsAreConsecutive_acrossYearEnd() {
        List<SalaryAdvanceInstallment> lines =
                SalaryAdvanceService.buildSchedule(7L, new BigDecimal("300"), 3, YearMonth.of(2026, 11));

        assertThat(lines).extracting(SalaryAdvanceInstallment::period)
                .containsExactly(YearMonth.of(2026, 11), YearMonth.of(2026, 12), YearMonth.of(2027, 1));
    }

    // ── 3–4. Eligibility ─────────────────────────────────────────────────────

    @Test
    void eligibility_withoutRhProfile_isNoProfile() {
        when(hr.employee(EMPLOYEE)).thenReturn(Optional.empty());

        Eligibility e = service.eligibility(EMPLOYEE);

        assertThat(e.eligible()).isFalse();
        assertThat(e.blockers()).containsExactly("NO_PROFILE");
    }

    @Test
    void eligibility_listsEveryBlockerAtOnce() {
        when(hr.employee(EMPLOYEE)).thenReturn(Optional.of(facts(true, LocalDate.now().minusMonths(1), true)));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policy()));
        when(advanceRepo.existsByProfileUserIdAndStatusIn(eq(EMPLOYEE), anyCollection())).thenReturn(true);

        Eligibility e = service.eligibility(EMPLOYEE);

        assertThat(e.eligible()).isFalse();
        assertThat(e.blockers()).containsExactlyInAnyOrder("SENIORITY", "PENDING_ADVANCE", "OFFBOARDING");
    }

    // ── Plafond des retenues : 40 % du net ──────────────────────────────────

    /** Net 1 500, avance accordée de 2 000 sur 2 mois à partir du mois courant (1 000 / mois). */
    private void netAndRunningAdvance(String net) {
        com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfig cfg =
                new com.daf360.payroll.modules.employeeconfig.entity.EmployeePayrollConfig();
        cfg.setCurrentNetSalary(new BigDecimal(net));
        when(configRepo.findByProfileUserId(EMPLOYEE)).thenReturn(Optional.of(cfg));
        SalaryAdvance running = advance(SalaryAdvanceStatus.REPAYING);
        running.setId(3L);
        running.setAmount(new BigDecimal("2000"));
        running.setInstallments(2);
        when(advanceRepo.findByProfileUserIdOrderByCreatedAtDesc(EMPLOYEE)).thenReturn(List.of(running));
        when(installmentRepo.findBySalaryAdvanceIdOrderBySeqAsc(3L)).thenReturn(
                SalaryAdvanceService.buildSchedule(3L, new BigDecimal("2000"), 2, YearMonth.now()));
    }

    @Test
    void eligibility_runningAdvance_noLongerBlocks_andReportsTheCeiling() {
        eligibleEmployee();
        netAndRunningAdvance("1500");

        Eligibility e = service.eligibility(EMPLOYEE);

        assertThat(e.eligible()).isTrue();
        assertThat(e.maxMonthlyDeduction()).isEqualByComparingTo("600");
        assertThat(e.plannedDeductions()).extracting(MonthAmount::amount)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("1000"), new BigDecimal("1000"));
    }

    @Test
    void submit_aboveFortyPercentOfNet_isRefused() {
        eligibleEmployee();
        netAndRunningAdvance("1500");

        // 500 en un mois, le mois courant : 1 000 + 500 = 1 500 > 600.
        assertThatThrownBy(() -> service.submit(
                new SubmitRequest(new BigDecimal("500"), 1, LocalDate.now(), null), EMPLOYEE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("40 %")
                .hasMessageContaining("Mensualité possible ce mois-là : 0");
        verify(advanceRepo, never()).save(any());
    }

    @Test
    void submit_countryPercentage_isUsed() {
        SalaryAdvancePolicy p = policy();
        p.setMaxDeductionPct(new BigDecimal("80"));
        when(hr.employee(EMPLOYEE)).thenReturn(Optional.of(facts(true, LocalDate.now().minusYears(2), false)));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(p));
        netAndRunningAdvance("1500");
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));

        // 80 % de 1 500 = 1 200 : 1 000 déjà retenus + 200 passe ; 201 ne passerait pas.
        AdvanceDto dto = service.submit(new SubmitRequest(new BigDecimal("200"), 1, LocalDate.now(), null), EMPLOYEE);

        assertThat(dto.status()).isEqualTo(SalaryAdvanceStatus.PENDING_FINANCE);
        assertThatThrownBy(() -> service.submit(
                new SubmitRequest(new BigDecimal("201"), 1, LocalDate.now(), null), EMPLOYEE))
                .hasMessageContaining("Maximum autorisé : 80 %");
    }

    @Test
    void submit_noCountryLimit_isNotChecked() {
        SalaryAdvancePolicy p = policy();
        p.setMaxDeductionPct(null);
        when(hr.employee(EMPLOYEE)).thenReturn(Optional.of(facts(true, LocalDate.now().minusYears(2), false)));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(p));
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));

        AdvanceDto dto = service.submit(new SubmitRequest(new BigDecimal("5000"), 1, LocalDate.now(), null), EMPLOYEE);

        assertThat(dto.status()).isEqualTo(SalaryAdvanceStatus.PENDING_FINANCE);
        verifyNoInteractions(configRepo);
    }

    @Test
    void submit_afterTheRunningAdvanceEnds_isAccepted() {
        eligibleEmployee();
        netAndRunningAdvance("1500");
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));

        // Dans 2 mois, l'avance en cours est soldée : 600 tient pile dans les 40 %.
        AdvanceDto dto = service.submit(new SubmitRequest(new BigDecimal("600"), 1,
                YearMonth.now().plusMonths(2).atDay(1), null), EMPLOYEE);

        assertThat(dto.status()).isEqualTo(SalaryAdvanceStatus.PENDING_FINANCE);
    }

    // ── 5–6. Submit ──────────────────────────────────────────────────────────

    @Test
    void submit_largeAmount_goesToFinance() {
        eligibleEmployee();
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> {
            SalaryAdvance a = inv.getArgument(0);
            if (a.getId() == null) a.setId(7L);
            return a;
        });

        AdvanceDto dto = service.submit(new SubmitRequest(new BigDecimal("250000"), 3, LocalDate.now(), null), EMPLOYEE);

        assertThat(dto.status()).isEqualTo(SalaryAdvanceStatus.PENDING_FINANCE);
        assertThat(dto.amount()).isEqualByComparingTo("250000");
        assertThat(dto.requestedAmount()).isEqualByComparingTo("250000");
        assertThat(dto.requestedAvailabilityDate()).isEqualTo(LocalDate.now());
        assertThat(dto.firstDeductionMonth()).isNull();
        assertThat(dto.currency()).isEqualTo("TND");
    }

    @Test
    void submit_periodAboveMaximum_isRefused() {
        eligibleEmployee();

        assertThatThrownBy(() -> service.submit(new SubmitRequest(new BigDecimal("500"), 4, LocalDate.now(), null), EMPLOYEE))
                .isInstanceOf(IllegalArgumentException.class);
        verify(advanceRepo, never()).save(any());
    }

    // ── 7–8. Decisions ───────────────────────────────────────────────────────

    private ApproveRequest grant(String amount, int months) {
        return new ApproveRequest(new BigDecimal(amount), months, LocalDate.now(), NOW, null);
    }

    @Test
    void approve_ownAdvance_isForbidden() {
        when(advanceRepo.findById(7L)).thenReturn(Optional.of(advance(SalaryAdvanceStatus.PENDING_FINANCE)));

        assertThatThrownBy(() -> service.approve(7L, grant("900", 3), EMPLOYEE))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void cancelMine_afterDecision_isRefused() {
        when(advanceRepo.findById(7L)).thenReturn(Optional.of(advance(SalaryAdvanceStatus.APPROVED)));

        assertThatThrownBy(() -> service.cancelMine(7L, null, EMPLOYEE))
                .isInstanceOf(IllegalStateException.class);
    }

    // ── 9. Repayment ─────────────────────────────────────────────────────────

    @Test
    void markDeducted_lastLine_closesTheAdvance() {
        SalaryAdvance repaying = advance(SalaryAdvanceStatus.REPAYING);
        repaying.setOutstandingAmount(new BigDecimal("300.000"));
        SalaryAdvanceInstallment last = new SalaryAdvanceInstallment();
        last.setId(33L);
        last.setSalaryAdvanceId(7L);
        last.setSeq(3);
        last.setPeriod(YearMonth.now());
        last.setAmount(new BigDecimal("300.000"));
        last.setStatus(InstallmentStatus.PLANNED);

        when(installmentRepo.findAllById(any())).thenReturn(List.of(last));
        when(advanceRepo.findAllById(any())).thenReturn(List.of(repaying));
        when(installmentRepo.existsBySalaryAdvanceIdAndStatus(7L, InstallmentStatus.PLANNED)).thenReturn(false);
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));

        int updated = service.markDeducted(new InstallmentActionRequest(List.of(33L), null), PAYROLL_USER);

        assertThat(updated).isEqualTo(1);
        assertThat(last.getStatus()).isEqualTo(InstallmentStatus.DEDUCTED);
        assertThat(repaying.getStatus()).isEqualTo(SalaryAdvanceStatus.REPAID);
        assertThat(repaying.getOutstandingAmount()).isEqualByComparingTo("0");
    }

    // ── 10–13. Spec rework (V39) ─────────────────────────────────────────────

    private SalaryAdvancePolicy policyWithThreshold(String threshold) {
        SalaryAdvancePolicy p = policy();
        p.setDirectorThreshold(new BigDecimal(threshold));
        return p;
    }

    @Test
    void submit_aboveThreshold_goesToDirector() {
        when(hr.employee(EMPLOYEE)).thenReturn(Optional.of(facts(true, LocalDate.now().minusYears(2), false)));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policyWithThreshold("1000")));
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> {
            SalaryAdvance a = inv.getArgument(0);
            if (a.getId() == null) a.setId(7L);
            return a;
        });

        AdvanceDto dto = service.submit(new SubmitRequest(new BigDecimal("1500"), 3, LocalDate.now(), null), EMPLOYEE);

        assertThat(dto.status()).isEqualTo(SalaryAdvanceStatus.PENDING_DIRECTOR);
    }

    @Test
    void approve_setsGrantedTerms_buildsSchedule_contractToSign() {
        SalaryAdvance pending = advance(SalaryAdvanceStatus.PENDING_FINANCE);
        pending.setFirstDeductionMonth(null);
        when(advanceRepo.findById(7L)).thenReturn(Optional.of(pending));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policy()));
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));

        service.approve(7L, grant("600", 2), PAYROLL_USER);

        assertThat(pending.getStatus()).isEqualTo(SalaryAdvanceStatus.APPROVED);
        assertThat(pending.getAmount()).isEqualByComparingTo("600");
        assertThat(pending.getInstallments()).isEqualTo(2);
        assertThat(pending.getEffectiveDate()).isEqualTo(LocalDate.now());
        assertThat(pending.getFirstDeductionMonth()).isEqualTo(YearMonth.now().atDay(1));
        assertThat(pending.getContractStatus()).isEqualTo(ContractStatus.TO_SIGN);
        assertThat(pending.getOutstandingAmount()).isEqualByComparingTo("600");
        verify(installmentRepo).saveAll(argThat(lines -> ((List<?>) lines).size() == 2));
    }

    @Test
    void approve_aboveThreshold_withoutDirector_isRefused() {
        when(advanceRepo.findById(7L)).thenReturn(Optional.of(advance(SalaryAdvanceStatus.PENDING_FINANCE)));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policyWithThreshold("1000")));

        assertThatThrownBy(() -> service.approve(7L, grant("1500", 3), PAYROLL_USER))
                .isInstanceOf(IllegalStateException.class);
        verify(installmentRepo, never()).saveAll(any());
    }

    @Test
    void disburse_beforeSignedContract_isRefused() {
        SalaryAdvance approved = advance(SalaryAdvanceStatus.APPROVED);
        approved.setContractStatus(ContractStatus.TO_SIGN);
        when(advanceRepo.findById(7L)).thenReturn(Optional.of(approved));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policy()));

        assertThatThrownBy(() -> service.disburse(7L,
                new DisburseRequest("VIREMENT", null, LocalDate.now(), null), PAYROLL_USER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("contrat");
    }

    // ── 14. History of an advance that predates its journal ──────────────────

    @Test
    void history_ofAnAdvanceWithoutJournal_isRebuiltFromItsColumns() {
        SalaryAdvance a = advance(SalaryAdvanceStatus.REPAYING);
        java.time.OffsetDateTime t0 = java.time.OffsetDateTime.parse("2026-09-01T08:00:00Z");
        a.setCreatedAt(t0);
        a.setFinanceDecidedBy(PAYROLL_USER);
        a.setFinanceDecidedAt(t0.plusDays(1));
        a.setFinanceNotes("Accordé");
        a.setContractGeneratedAt(t0.plusDays(1).plusMinutes(5));
        a.setDisbursedBy(PAYROLL_USER);
        a.setDisbursedOn(LocalDate.of(2026, 9, 5));
        a.setDisbursedAt(t0.plusDays(4));
        a.setDisbursementMethod("VIREMENT");
        List<SalaryAdvanceInstallment> schedule =
                SalaryAdvanceService.buildSchedule(7L, new BigDecimal("900"), 3, YearMonth.of(2026, 10));
        schedule.get(0).setStatus(InstallmentStatus.DEDUCTED);
        schedule.get(0).setProcessedBy(PAYROLL_USER);
        schedule.get(0).setProcessedAt(t0.plusDays(60));

        List<SalaryAdvanceHistory> h = SalaryAdvanceService.rebuiltHistory(a, schedule);

        assertThat(h).extracting(SalaryAdvanceHistory::getFromStatus, SalaryAdvanceHistory::getToStatus)
                .containsExactly(
                        tuple(null, "PENDING_FINANCE"),          // filed
                        tuple("PENDING_FINANCE", "APPROVED"),    // finance decision
                        tuple("APPROVED", "APPROVED"),           // contract generated
                        tuple("APPROVED", "REPAYING"),           // paid out
                        tuple("REPAYING", "REPAYING"));          // first deduction
        assertThat(h.get(0).getActorUserId()).isEqualTo(EMPLOYEE);
        assertThat(h.get(1).getNotes()).isEqualTo("Accordé");
        assertThat(h.get(4).getNotes()).startsWith("Retenue sur paie");
        verifyNoInteractions(historyRepo);                       // rebuilt, never written
    }

    @Test
    void contractOnlyWhenRepaidOverMoreThanOneMonth() {
        SalaryAdvancePolicy required = new SalaryAdvancePolicy();
        required.setRequireSignedContract(true);
        SalaryAdvancePolicy optional = new SalaryAdvancePolicy();
        optional.setRequireSignedContract(false);

        SalaryAdvance oneMonth = new SalaryAdvance();
        oneMonth.setInstallments(1);
        SalaryAdvance threeMonths = new SalaryAdvance();
        threeMonths.setInstallments(3);

        assertThat(SalaryAdvanceService.needsContract(oneMonth)).isFalse();
        assertThat(SalaryAdvanceService.needsContract(threeMonths)).isTrue();
        // Un mois : jamais de contrat exigé, même si le pays l'exige.
        assertThat(SalaryAdvanceService.signedContractRequired(oneMonth, required)).isFalse();
        assertThat(SalaryAdvanceService.signedContractRequired(threeMonths, required)).isTrue();
        assertThat(SalaryAdvanceService.signedContractRequired(threeMonths, null)).isTrue();
        assertThat(SalaryAdvanceService.signedContractRequired(threeMonths, optional)).isFalse();
    }

    // ── Input lock (steps 2-3 §1.3) ──────────────────────────────────────────

    @org.junit.jupiter.api.AfterEach
    void clearSecurity() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    private SalaryAdvanceInstallment line(long id, int seq, YearMonth period) {
        SalaryAdvanceInstallment l = new SalaryAdvanceInstallment();
        l.setId(id);
        l.setSalaryAdvanceId(7L);
        l.setSeq(seq);
        l.setPeriod(period);
        l.setAmount(new BigDecimal("300.000"));
        l.setStatus(InstallmentStatus.PLANNED);
        return l;
    }

    @Test
    void approve_firstMonthLocked_isRefusedWithoutBuildingASchedule() {
        when(advanceRepo.findById(7L)).thenReturn(Optional.of(advance(SalaryAdvanceStatus.PENDING_FINANCE)));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policy()));
        when(inputLock.isLocked(PAYS, YearMonth.now())).thenReturn(true);

        assertThatThrownBy(() -> service.approve(7L, grant("600", 2), PAYROLL_USER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Choisissez un premier mois de retenue dont la saisie est ouverte.");
        verify(installmentRepo, never()).saveAll(any());
    }

    @Test
    void disburse_shiftsTheScheduleToTheFirstUnlockedMonth() {
        YearMonth now = YearMonth.now();
        SalaryAdvance approved = advance(SalaryAdvanceStatus.APPROVED);
        approved.setContractStatus(ContractStatus.SIGNED);
        List<SalaryAdvanceInstallment> schedule = List.of(line(1, 1, now), line(2, 2, now.plusMonths(1)), line(3, 3, now.plusMonths(2)));
        when(advanceRepo.findById(7L)).thenReturn(Optional.of(approved));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policy()));
        when(installmentRepo.findBySalaryAdvanceIdOrderBySeqAsc(7L)).thenReturn(schedule);
        when(inputLock.isLocked(PAYS, now)).thenReturn(true);
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));

        service.disburse(7L, new DisburseRequest("VIREMENT", null, LocalDate.now(), null), PAYROLL_USER);

        assertThat(schedule.get(0).period()).isEqualTo(now.plusMonths(1));
        assertThat(schedule.get(2).period()).isEqualTo(now.plusMonths(3));
        assertThat(approved.getFirstDeductionMonth()).isEqualTo(now.plusMonths(1).atDay(1));
    }

    @Test
    void disburse_withAnOpenCurrentMonth_leavesTheScheduleAlone() {
        YearMonth now = YearMonth.now();
        SalaryAdvance approved = advance(SalaryAdvanceStatus.APPROVED);
        approved.setContractStatus(ContractStatus.SIGNED);
        List<SalaryAdvanceInstallment> schedule = List.of(line(1, 1, now));
        when(advanceRepo.findById(7L)).thenReturn(Optional.of(approved));
        when(policyRepo.findByPaysId(PAYS)).thenReturn(Optional.of(policy()));
        when(installmentRepo.findBySalaryAdvanceIdOrderBySeqAsc(7L)).thenReturn(schedule);
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));

        service.disburse(7L, new DisburseRequest("VIREMENT", null, LocalDate.now(), null), PAYROLL_USER);

        assertThat(schedule.get(0).period()).isEqualTo(now);
        verify(installmentRepo, never()).saveAll(any());
    }

    @Test
    void markDeducted_onALockedMonth_isRefusedAndNothingChanges() {
        YearMonth now = YearMonth.now();
        SalaryAdvanceInstallment l = line(33, 1, now);
        when(installmentRepo.findAllById(any())).thenReturn(List.of(l));
        when(advanceRepo.findAllById(any())).thenReturn(List.of(advance(SalaryAdvanceStatus.REPAYING)));
        doThrow(new IllegalStateException("clôturé")).when(inputLock).requireNotClosed(PAYS, now);

        assertThatThrownBy(() -> service.markDeducted(new InstallmentActionRequest(List.of(33L), null), PAYROLL_USER))
                .isInstanceOf(IllegalStateException.class);
        assertThat(l.getStatus()).isEqualTo(InstallmentStatus.PLANNED);
        verify(installmentRepo, never()).saveAll(any());
    }

    @Test
    void markDeducted_afterTheDeadline_isAllowed_onlyTheClosedGuardIsAsked() {
        YearMonth now = YearMonth.now();
        SalaryAdvance repaying = advance(SalaryAdvanceStatus.REPAYING);
        repaying.setOutstandingAmount(new BigDecimal("900.000"));
        when(installmentRepo.findAllById(any())).thenReturn(List.of(line(33, 1, now)));
        when(advanceRepo.findAllById(any())).thenReturn(List.of(repaying));
        when(installmentRepo.existsBySalaryAdvanceIdAndStatus(7L, InstallmentStatus.PLANNED)).thenReturn(true);
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));

        int n = service.markDeducted(new InstallmentActionRequest(List.of(33L), null), PAYROLL_USER);

        assertThat(n).isEqualTo(1);
        verify(inputLock).requireNotClosed(PAYS, now);
        verify(inputLock, never()).requireInputsOpen(any(), any(), anyBoolean());
    }

    @Test
    void skip_keepsTheFullGuard_deadlineIncluded() {
        YearMonth now = YearMonth.now();
        when(installmentRepo.findAllById(any())).thenReturn(List.of(line(33, 1, now)));
        when(advanceRepo.findAllById(any())).thenReturn(List.of(advance(SalaryAdvanceStatus.REPAYING)));
        doThrow(new IllegalStateException("délai dépassé")).when(inputLock).requireInputsOpen(PAYS, now, false);

        assertThatThrownBy(() -> service.skip(new InstallmentActionRequest(List.of(33L), "Pas ce mois"), PAYROLL_USER))
                .isInstanceOf(IllegalStateException.class);
        verify(inputLock, never()).requireNotClosed(any(), any());
    }

    @Test
    void waive_asSuperAdmin_passesBypassTrue() {
        YearMonth now = YearMonth.now();
        SalaryAdvance repaying = advance(SalaryAdvanceStatus.REPAYING);
        repaying.setOutstandingAmount(new BigDecimal("900.000"));
        when(installmentRepo.findAllById(any())).thenReturn(List.of(line(33, 1, now)));
        when(advanceRepo.findAllById(any())).thenReturn(List.of(repaying));
        when(installmentRepo.existsBySalaryAdvanceIdAndStatus(7L, InstallmentStatus.PLANNED)).thenReturn(true);
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.TestingAuthenticationToken(
                        "u", "p", "PAYROLL_SUPER_ADMIN"));

        service.waive(new InstallmentActionRequest(List.of(33L), "Règlement solde"), PAYROLL_USER);

        verify(inputLock).requireInputsOpen(PAYS, now, true);
    }

    @Test
    void waive_withTheBypassPermission_passesBypassTrue() {
        YearMonth now = YearMonth.now();
        SalaryAdvance repaying = advance(SalaryAdvanceStatus.REPAYING);
        repaying.setOutstandingAmount(new BigDecimal("900.000"));
        when(installmentRepo.findAllById(any())).thenReturn(List.of(line(33, 1, now)));
        when(advanceRepo.findAllById(any())).thenReturn(List.of(repaying));
        when(installmentRepo.existsBySalaryAdvanceIdAndStatus(7L, InstallmentStatus.PLANNED)).thenReturn(true);
        when(advanceRepo.save(any(SalaryAdvance.class))).thenAnswer(inv -> inv.getArgument(0));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.TestingAuthenticationToken(
                        "u", "p", "PAYROLL_BYPASS_INPUT_DEADLINE"));

        service.waive(new InstallmentActionRequest(List.of(33L), "Règlement solde"), PAYROLL_USER);

        verify(inputLock).requireInputsOpen(PAYS, now, true);
    }

    @Test
    void skip_appendsTheNewLineAtTheFirstUnlockedMonthAfterTheLastOne() {
        YearMonth now = YearMonth.now();
        SalaryAdvanceInstallment first = line(33, 1, now);
        SalaryAdvanceInstallment last = line(34, 2, now.plusMonths(1));
        when(installmentRepo.findAllById(any())).thenReturn(List.of(first));
        when(advanceRepo.findAllById(any())).thenReturn(List.of(advance(SalaryAdvanceStatus.REPAYING)));
        when(installmentRepo.findBySalaryAdvanceIdOrderBySeqAsc(7L)).thenReturn(List.of(first, last));
        when(inputLock.isLocked(PAYS, now.plusMonths(2))).thenReturn(true);

        service.skip(new InstallmentActionRequest(List.of(33L), "Pas ce mois"), PAYROLL_USER);

        verify(installmentRepo).save(argThat((SalaryAdvanceInstallment l) ->
                l.getStatus() == InstallmentStatus.PLANNED && l.period().equals(now.plusMonths(3)) && l.getSeq() == 3));
        verify(inputLock).requireInputsOpen(PAYS, now, false);
    }
}

package com.daf360.payroll.modules.payslip.service;

import com.daf360.payroll.modules.payslip.dto.PayslipBatchDtos.*;
import com.daf360.payroll.modules.payslip.entity.PayslipBatch;
import com.daf360.payroll.modules.payslip.entity.PayslipLine;
import com.daf360.payroll.modules.payslip.repository.PayslipBatchRepository;
import com.daf360.payroll.modules.payslip.repository.PayslipLineRepository;
import com.daf360.payroll.modules.ref.entity.PaysRef;
import com.daf360.payroll.modules.ref.repository.PaysRefRepository;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeContext;
import com.daf360.payroll.security.PaysScopeGuard;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Enregistre et relit les lots de fiches de paie (tables payslip_batches / payslip_lines).
 *
 * <p>Le traitement lui-même (lecture du PDF, matricule, montants, dépôt SharePoint) reste dans
 * daf360-rh-service : ce service garde seulement son résultat, page par page, et les totaux
 * des 3 cartes (brut, cotisations, net — doublons exclus).
 */
@Service
public class PayslipBatchRecordService {

    /** Lots renvoyés par la liste, du plus récent au plus ancien. */
    static final int LIST_MAX = 500;
    private static final String DUPLICATE = "DUPLICATE";

    private final PayslipBatchRepository batches;
    private final PayslipLineRepository lines;
    private final PaysRefRepository paysRefs;
    private final UserContextService userContext;
    private final PaysScopeGuard scopeGuard;

    public PayslipBatchRecordService(PayslipBatchRepository batches, PayslipLineRepository lines,
                                     PaysRefRepository paysRefs, UserContextService userContext,
                                     PaysScopeGuard scopeGuard) {
        this.batches = batches;
        this.lines = lines;
        this.paysRefs = paysRefs;
        this.userContext = userContext;
        this.scopeGuard = scopeGuard;
    }

    /**
     * Enregistre un lot. Un lot déjà enregistré avec la même {@code activityRef} (reprise
     * relancée) n'est pas dupliqué : on renvoie celui en base.
     */
    @Transactional
    public BatchDto save(SaveBatchRequest req) {
        scopeGuard.requireInScope(req.paysId());
        String ref = blankToNull(req.activityRef());
        if (ref != null) {
            Optional<PayslipBatch> already = batches.findFirstByActivityRef(ref);
            if (already.isPresent()) return toDto(already.get());
        }

        BatchResult r = req.result();
        PayslipBatch b = new PayslipBatch();
        b.setPaysId(req.paysId());
        b.setPeriodYear(req.periodYear());
        b.setPeriodMonth(req.periodMonth());
        b.setFileName(req.fileName().trim());
        b.setActivityRef(ref);
        b.setTotalPages(r.totalPages());
        b.setSuccessCount(r.successCount());
        b.setErrorCount(r.errorCount());
        b.setUnidentifiedCount(r.unidentifiedCount());
        b.setDuplicateCount(r.duplicateCount());
        b.setToVerifyCount(r.toVerifyCount() == null ? 0 : r.toVerifyCount());
        b.setGrossTotal(total(r.details(), PageResult::grossSalary));
        b.setContributionsTotal(total(r.details(), PageResult::totalContributions));
        b.setNetTotal(total(r.details(), PageResult::netPay));
        b.setCreatedBy(userContext.currentUserId());
        b.setCreatedAt(req.processedAt() != null ? req.processedAt() : OffsetDateTime.now());
        PayslipBatch saved = batches.save(b);

        List<PayslipLine> rows = new ArrayList<>();
        int i = 0;
        for (PageResult p : r.details()) {
            i++;
            PayslipLine l = new PayslipLine();
            l.setBatchId(saved.getId());
            l.setPageNumber(p.pageNumber() != null ? p.pageNumber() : i);
            l.setMatricule(cut(p.matricule(), 50));
            l.setEmployeeFullName(cut(p.employeeFullName(), 255));
            l.setStatus(cut(p.status(), 20));
            l.setReadBy(cut(p.readBy(), 10));
            l.setSharePointUrl(cut(p.sharePointUrl(), 2000));
            l.setErrorMessage(cut(p.errorMessage(), 1000));
            l.setGrossSalary(p.grossSalary());
            l.setTotalContributions(p.totalContributions());
            l.setNetPay(p.netPay());
            rows.add(l);
        }
        lines.saveAll(rows);
        return toDto(saved, rows, paysRefs.findById(saved.getPaysId()).orElse(null));
    }

    /** Lots visibles par l'appelant (pays de son périmètre), du plus récent au plus ancien. */
    @Transactional(readOnly = true)
    public List<BatchDto> list() {
        PageRequest page = PageRequest.of(0, LIST_MAX);
        List<PayslipBatch> found;
        if (PaysScopeGuard.isSuperAdmin()) {
            found = batches.findAllByOrderByCreatedAtDescIdDesc(page);
        } else {
            PaysScopeContext.PaysScope scope = userContext.getCurrentUserPaysScope();
            if (scope == null) return List.of();
            found = scope.all()
                    ? batches.findAllByOrderByCreatedAtDescIdDesc(page)
                    : scope.paysIds().isEmpty() ? List.of()
                    : batches.findByPaysIdInOrderByCreatedAtDescIdDesc(scope.paysIds(), page);
        }
        return toDtos(found);
    }

    @Transactional(readOnly = true)
    public BatchDto get(Long id) {
        PayslipBatch b = batches.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Lot de fiches de paie introuvable : " + id));
        scopeGuard.requireInScope(b.getPaysId());
        return toDto(b);
    }

    // ── Lecture ──────────────────────────────────────────────────────────────

    private BatchDto toDto(PayslipBatch b) {
        return toDtos(List.of(b)).get(0);
    }

    private List<BatchDto> toDtos(List<PayslipBatch> found) {
        if (found.isEmpty()) return List.of();
        List<Long> ids = found.stream().map(PayslipBatch::getId).toList();
        Map<Long, List<PayslipLine>> byBatch = lines.findByBatchIdInOrderByBatchIdAscPageNumberAsc(ids).stream()
                .collect(Collectors.groupingBy(PayslipLine::getBatchId));
        Map<Long, PaysRef> pays = paysRefs.findAllById(found.stream().map(PayslipBatch::getPaysId).distinct().toList())
                .stream().collect(Collectors.toMap(PaysRef::getId, Function.identity()));
        return found.stream()
                .map(b -> toDto(b, byBatch.getOrDefault(b.getId(), List.of()), pays.get(b.getPaysId())))
                .toList();
    }

    private static BatchDto toDto(PayslipBatch b, List<PayslipLine> rows, PaysRef pays) {
        List<PageResult> details = rows.stream()
                .sorted(Comparator.comparing(PayslipLine::getPageNumber))
                .map(l -> new PageResult(l.getPageNumber(), l.getMatricule(), l.getReadBy(), l.getEmployeeFullName(),
                        l.getStatus(), l.getSharePointUrl(), l.getErrorMessage(),
                        l.getGrossSalary(), l.getTotalContributions(), l.getNetPay()))
                .toList();
        BatchResult result = new BatchResult(b.getTotalPages(), b.getSuccessCount(), b.getErrorCount(),
                b.getUnidentifiedCount(), b.getDuplicateCount(), b.getToVerifyCount(), details);
        return new BatchDto(b.getId(), b.getCreatedAt(), b.getPaysId(),
                pays != null ? pays.getFrenchLabel() : null, pays != null ? pays.getIsoCode() : null,
                b.getPeriodYear(), b.getPeriodMonth(), b.getFileName(), b.getActivityRef(),
                b.getGrossTotal(), b.getContributionsTotal(), b.getNetTotal(), b.getCreatedBy(), result);
    }

    // ── Outils ───────────────────────────────────────────────────────────────

    /** Somme d'un montant sur les pages hors doublons ; null si aucune page ne l'a. */
    static BigDecimal total(List<PageResult> details, Function<PageResult, BigDecimal> pick) {
        BigDecimal sum = null;
        for (PageResult p : details) {
            if (DUPLICATE.equals(p.status())) continue;
            BigDecimal v = pick.apply(p);
            if (v != null) sum = sum == null ? v : sum.add(v);
        }
        return sum;
    }

    private static String cut(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}

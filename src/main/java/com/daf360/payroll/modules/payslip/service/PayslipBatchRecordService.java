package com.daf360.payroll.modules.payslip.service;

import com.daf360.payroll.modules.payslip.dto.PayslipBatchDtos.*;
import com.daf360.payroll.modules.payslip.entity.*;
import com.daf360.payroll.modules.payslip.repository.PayslipBatchAuditRepository;
import com.daf360.payroll.modules.payslip.repository.PayslipBatchRepository;
import com.daf360.payroll.modules.payslip.repository.PayslipLineRepository;
import com.daf360.payroll.modules.ref.entity.PaysRef;
import com.daf360.payroll.modules.ref.repository.PaysRefRepository;
import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.security.PaysScopeContext;
import com.daf360.payroll.security.PaysScopeGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Enregistre et relit les lots de fiches de paie.
 *
 * <p>Un seul lot par pays et par mois dans payslip_batches / payslip_lines (le lot en cours).
 * Chaque action est écrite dans payslip_batch_audit (V34) ; le lot qui sort de
 * payslip_batches y est gardé en JSON, ce qui permet de le restaurer :
 * <ul>
 *   <li>CREATE — 1er lot du mois ;</li>
 *   <li>REPLACE — « Changer » : le nouveau lot remplace le lot en cours ;</li>
 *   <li>RESTORE — « Restaurer » : un lot remplacé redevient le lot en cours ;</li>
 *   <li>ARCHIVE — lot plus ancien que le lot en cours (repris du navigateur), gardé remplacé d'emblée ;</li>
 *   <li>DELETE — suppression logique d'un lot (en cours ou remplacé), restaurable (V35) ;</li>
 *   <li>UNDELETE — « Restaurer » un lot supprimé : il revient là où il était.</li>
 * </ul>
 *
 * <p>Le traitement lui-même (lecture du PDF, matricule, montants, dépôt SharePoint) reste dans
 * daf360-rh-service : ce service garde seulement son résultat, page par page, et les totaux
 * des 3 cartes (brut, cotisations, net — doublons exclus).
 */
@Service
public class PayslipBatchRecordService {

    /** Lots renvoyés par la liste (en cours + remplacés), du plus récent au plus ancien. */
    static final int LIST_MAX = 500;
    private static final String DUPLICATE = "DUPLICATE";
    private static final String SUCCESS = "SUCCESS";
    /** {@code SaveBatchRequest.mode} de « Compléter ». */
    static final String APPEND = "APPEND";

    private final PayslipBatchRepository batches;
    private final PayslipLineRepository lines;
    private final PayslipBatchAuditRepository audits;
    private final PaysRefRepository paysRefs;
    private final UserContextService userContext;
    private final PaysScopeGuard scopeGuard;
    private final ObjectMapper json;

    public PayslipBatchRecordService(PayslipBatchRepository batches, PayslipLineRepository lines,
                                     PayslipBatchAuditRepository audits, PaysRefRepository paysRefs,
                                     UserContextService userContext, PaysScopeGuard scopeGuard, ObjectMapper json) {
        this.batches = batches;
        this.lines = lines;
        this.audits = audits;
        this.paysRefs = paysRefs;
        this.userContext = userContext;
        this.scopeGuard = scopeGuard;
        this.json = json;
    }

    /**
     * Enregistre un lot. Le plus récent du mois devient le lot en cours et l'autre est gardé
     * dans l'audit — un lot plus ancien repris du navigateur y va donc directement. Un lot
     * déjà enregistré avec la même {@code activityRef} (reprise relancée) n'est pas dupliqué.
     */
    @Transactional
    public BatchDto save(SaveBatchRequest req) {
        scopeGuard.requireInScope(req.paysId());
        String ref = blankToNull(req.activityRef());
        if (ref != null) {
            Optional<Long> already = batches.findFirstByActivityRef(ref).map(PayslipBatchFields::getId)
                    .or(() -> audits.findReplacedByActivityRef(ref).stream().findFirst().map(PayslipBatchAudit::getReplacedBatchId));
            if (already.isPresent()) return get(already.get());
        }

        Long userId = userContext.currentUserId();
        OffsetDateTime createdAt = req.processedAt() != null ? req.processedAt() : OffsetDateTime.now();
        Optional<PayslipBatch> current = batches.findByPaysIdAndPeriodYearAndPeriodMonth(
                req.paysId(), req.periodYear(), req.periodMonth());
        // « Compléter » : le lot enregistré = fiches du lot en cours + nouvelles fiches. Il
        // remplace le lot en cours comme « Changer » : l'ancien reste restaurable.
        if (APPEND.equals(req.mode()) && current.isPresent() && !createdAt.isBefore(current.get().getCreatedAt())) {
            req = merged(req, current.get());
        }
        long id = batches.nextId();
        PayslipBatch b = new PayslipBatch();
        fill(b, id, req, ref, createdAt, userId);
        List<PayslipLine> rows = toLines(req.result().details(), id);

        if (current.isPresent() && createdAt.isBefore(current.get().getCreatedAt())) {
            // Plus ancien que le lot en cours : gardé remplacé d'emblée, le lot en cours ne bouge pas.
            audit(current.get().getId(), PayslipBatchAudit.ARCHIVE, PayslipBatchSnapshot.of(b, rows), userId);
            return get(id);
        }
        String action = current.isPresent() ? PayslipBatchAudit.REPLACE : PayslipBatchAudit.CREATE;
        PayslipBatchSnapshot out = current.map(this::takeOut).orElse(null);
        batches.saveAndFlush(b);
        lines.saveAllAndFlush(rows);
        audit(id, b, action, out, userId);
        return get(id);
    }

    /**
     * Suppression logique : le lot sort de payslip_batches (s'il était le lot en cours, le mois
     * n'a plus de lot en cours) et une ligne DELETE garde son contenu complet dans l'audit.
     * Un lot remplacé peut aussi être supprimé. Les fiches déposées dans SharePoint ne bougent pas.
     */
    @Transactional
    public BatchDto delete(Long id) {
        Long userId = userContext.currentUserId();
        Optional<PayslipBatch> cur = batches.findById(id);
        if (cur.isPresent()) {
            scopeGuard.requireInScope(cur.get().getPaysId());
            audit(null, PayslipBatchAudit.DELETE, takeOut(cur.get()), userId);
            return get(id);
        }
        PayslipBatchAudit last = audits.findReplaced(id)
                .orElseThrow(() -> new NoSuchElementException("Lot de fiches de paie introuvable : " + id));
        scopeGuard.requireInScope(last.getPaysId());
        if (PayslipBatchAudit.DELETE.equals(last.getAction())) throw new IllegalStateException("Ce lot est déjà supprimé.");
        audit(null, PayslipBatchAudit.DELETE, read(last), userId);
        return get(id);
    }

    /**
     * Remet un lot remplacé en cours pour son pays et son mois ; le lot en cours est gardé dans
     * l'audit, remplacé par lui. Ne touche qu'à la base : les fiches déposées dans SharePoint
     * restent celles du dernier envoi (le PDF d'origine n'est pas conservé).
     */
    @Transactional
    public BatchDto restore(Long id) {
        if (batches.existsById(id)) throw new IllegalStateException("Ce lot est déjà le lot en cours de son mois.");
        PayslipBatchAudit last = audits.findReplaced(id)
                .orElseThrow(() -> new NoSuchElementException("Lot de fiches de paie introuvable : " + id));
        scopeGuard.requireInScope(last.getPaysId());
        Long userId = userContext.currentUserId();
        PayslipBatchSnapshot target = read(last);
        Optional<PayslipBatch> current = batches.findByPaysIdAndPeriodYearAndPeriodMonth(
                target.paysId(), target.periodYear(), target.periodMonth());

        // Lot supprimé : il revient là où il était — parmi les lots remplacés si le mois a
        // un lot en cours, sinon comme lot en cours.
        boolean wasDeleted = PayslipBatchAudit.DELETE.equals(last.getAction());
        if (wasDeleted && current.isPresent()) {
            audit(current.get().getId(), PayslipBatchAudit.UNDELETE, target, userId);
            return get(id);
        }
        PayslipBatchSnapshot out = current.map(this::takeOut).orElse(null);
        PayslipBatch b = new PayslipBatch();
        target.copyTo(b);
        batches.saveAndFlush(b);
        lines.saveAllAndFlush(target.lines().stream().map(l -> {
            PayslipLine row = new PayslipLine();
            row.setBatchId(id);
            l.copyTo(row);
            return row;
        }).toList());
        audit(id, b, wasDeleted ? PayslipBatchAudit.UNDELETE : PayslipBatchAudit.RESTORE, out, userId);
        return get(id);
    }

    /** Lots visibles par l'appelant (pays de son périmètre), en cours puis sortis (remplacés ou supprimés), du plus récent au plus ancien. */
    @Transactional(readOnly = true)
    public List<BatchDto> list() {
        PageRequest page = PageRequest.of(0, LIST_MAX);
        List<PayslipBatch> cur;
        List<PayslipBatchAudit> replaced;
        PaysScopeContext.PaysScope scope = PaysScopeGuard.isSuperAdmin() ? null : userContext.getCurrentUserPaysScope();
        if (PaysScopeGuard.isSuperAdmin() || (scope != null && scope.all())) {
            cur = batches.findAllByOrderByCreatedAtDescIdDesc(page);
            replaced = audits.findReplaced();
        } else if (scope == null || scope.paysIds().isEmpty()) {
            return List.of();
        } else {
            cur = batches.findByPaysIdInOrderByCreatedAtDescIdDesc(scope.paysIds(), page);
            replaced = audits.findReplacedByPays(scope.paysIds());
        }
        return Stream.concat(currentDtos(cur).stream(), replacedDtos(replaced).stream())
                .sorted(Comparator.comparing(BatchDto::processedAt).thenComparing(BatchDto::id).reversed())
                .limit(LIST_MAX)
                .toList();
    }

    /** Un lot, en cours, remplacé ou supprimé. */
    @Transactional(readOnly = true)
    public BatchDto get(Long id) {
        Optional<PayslipBatch> cur = batches.findById(id);
        if (cur.isPresent()) {
            scopeGuard.requireInScope(cur.get().getPaysId());
            return currentDtos(List.of(cur.get())).get(0);
        }
        PayslipBatchAudit last = audits.findReplaced(id)
                .orElseThrow(() -> new NoSuchElementException("Lot de fiches de paie introuvable : " + id));
        scopeGuard.requireInScope(last.getPaysId());
        return replacedDtos(List.of(last)).get(0);
    }

    // ── Écriture ─────────────────────────────────────────────────────────────

    /** Retire le lot en cours (et ses fiches) de payslip_batches ; renvoie son contenu pour l'audit. */
    private PayslipBatchSnapshot takeOut(PayslipBatch current) {
        List<PayslipLine> rows = lines.findByBatchIdInOrderByBatchIdAscPageNumberAsc(List.of(current.getId()));
        PayslipBatchSnapshot snap = PayslipBatchSnapshot.of(current, rows);
        lines.deleteAllInBatch(rows);
        batches.delete(current);
        batches.flush();   // la place du mois (index unique) doit être libre avant l'insertion suivante
        return snap;
    }

    /** Ligne d'audit d'un lot qui devient le lot en cours ({@code b}) ; {@code out} = le lot qui sort, s'il y en a un. */
    private void audit(long batchId, PayslipBatchFields b, String action, PayslipBatchSnapshot out, Long userId) {
        write(batchId, b.getPaysId(), b.getPeriodYear(), b.getPeriodMonth(), action, out, userId);
    }

    /** Ligne d'audit qui ne concerne que le lot {@code out} (ARCHIVE, DELETE, UNDELETE parmi les remplacés). */
    private void audit(Long batchId, String action, PayslipBatchSnapshot out, Long userId) {
        write(batchId, out.paysId(), out.periodYear(), out.periodMonth(), action, out, userId);
    }

    private void write(Long batchId, Long paysId, Integer year, Integer month, String action,
                       PayslipBatchSnapshot out, Long userId) {
        PayslipBatchAudit a = new PayslipBatchAudit();
        a.setBatchId(batchId);
        a.setPaysId(paysId);
        a.setPeriodYear(year);
        a.setPeriodMonth(month);
        a.setAction(action);
        if (out != null) {
            a.setReplacedBatchId(out.id());
            a.setSnapshot(toJson(out));
        }
        a.setDoneBy(userId);
        a.setDoneAt(OffsetDateTime.now());
        audits.saveAndFlush(a);
    }

    private static void fill(PayslipBatchFields b, long id, SaveBatchRequest req, String ref,
                             OffsetDateTime createdAt, Long userId) {
        BatchResult r = req.result();
        b.setId(id);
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
        b.setCreatedBy(userId);
        b.setCreatedAt(createdAt);
    }

    /**
     * « Compléter » : les fiches du lot en cours puis celles du nouveau fichier, numérotées à la
     * suite. Une fiche du lot en cours dont le matricule a une fiche déposée dans le nouveau
     * fichier est retirée (SharePoint l'a remplacée). Compteurs et nom de fichier recalculés.
     */
    private SaveBatchRequest merged(SaveBatchRequest req, PayslipBatch current) {
        List<PageResult> added = req.result().details();
        Set<String> refiled = added.stream()
                .filter(p -> SUCCESS.equals(p.status()))
                .map(p -> matriculeKey(p.matricule()))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<PageResult> all = new ArrayList<>();
        for (PayslipLine l : lines.findByBatchIdInOrderByBatchIdAscPageNumberAsc(List.of(current.getId()))) {
            String key = matriculeKey(l.getMatricule());
            if (key != null && refiled.contains(key)) continue;
            all.add(new PageResult(all.size() + 1, l.getMatricule(), l.getReadBy(), l.getEmployeeFullName(),
                    l.getStatus(), l.getSharePointUrl(), l.getErrorMessage(),
                    l.getGrossSalary(), l.getTotalContributions(), l.getNetPay()));
        }
        for (PageResult p : added) {
            all.add(new PageResult(all.size() + 1, p.matricule(), p.readBy(), p.employeeFullName(), p.status(),
                    p.sharePointUrl(), p.errorMessage(), p.grossSalary(), p.totalContributions(), p.netPay()));
        }
        BatchResult result = new BatchResult(all.size(), count(all, SUCCESS), count(all, "ERROR"),
                count(all, "UNIDENTIFIED"), count(all, DUPLICATE), count(all, "TO_VERIFY"), all);
        String fileName = cut(current.getFileName() + " + " + req.fileName().trim(), 255);
        return new SaveBatchRequest(req.paysId(), req.periodYear(), req.periodMonth(), fileName,
                req.activityRef(), req.processedAt(), result, req.mode());
    }

    private static int count(List<PageResult> details, String status) {
        return (int) details.stream().filter(p -> status.equals(p.status())).count();
    }

    private static String matriculeKey(String matricule) {
        return matricule == null || matricule.isBlank() ? null : matricule.trim().toUpperCase(Locale.ROOT);
    }

    private static List<PayslipLine> toLines(List<PageResult> details, long batchId) {
        List<PayslipLine> rows = new ArrayList<>();
        int i = 0;
        for (PageResult p : details) {
            i++;
            PayslipLine l = new PayslipLine();
            l.setBatchId(batchId);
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
        return rows;
    }

    // ── Lecture ──────────────────────────────────────────────────────────────

    private List<BatchDto> currentDtos(List<PayslipBatch> found) {
        if (found.isEmpty()) return List.of();
        List<Long> ids = found.stream().map(PayslipBatchFields::getId).toList();
        Map<Long, List<PayslipLine>> byBatch = lines.findByBatchIdInOrderByBatchIdAscPageNumberAsc(ids).stream()
                .collect(Collectors.groupingBy(PayslipLineFields::getBatchId));
        Map<Long, PaysRef> pays = pays(found.stream().map(PayslipBatchFields::getPaysId));
        return found.stream()
                .map(b -> toDto(PayslipBatchSnapshot.of(b, byBatch.getOrDefault(b.getId(), List.of())),
                        pays.get(b.getPaysId()), null))
                .toList();
    }

    private List<BatchDto> replacedDtos(List<PayslipBatchAudit> found) {
        if (found.isEmpty()) return List.of();
        Map<Long, PaysRef> pays = pays(found.stream().map(PayslipBatchAudit::getPaysId));
        return found.stream().map(a -> toDto(read(a), pays.get(a.getPaysId()), a)).toList();
    }

    private Map<Long, PaysRef> pays(Stream<Long> ids) {
        return paysRefs.findAllById(ids.distinct().toList()).stream()
                .collect(Collectors.toMap(PaysRef::getId, Function.identity()));
    }

    /** {@code last} : la dernière ligne d'audit d'un lot sorti (remplacé ou supprimé), null pour le lot en cours. */
    private static BatchDto toDto(PayslipBatchSnapshot s, PaysRef pays, PayslipBatchAudit last) {
        boolean deleted = last != null && PayslipBatchAudit.DELETE.equals(last.getAction());
        PayslipBatchAudit replacedBy = deleted ? null : last;
        List<PageResult> details = s.lines().stream()
                .sorted(Comparator.comparing(PayslipBatchSnapshot.Line::pageNumber))
                .map(l -> new PageResult(l.pageNumber(), l.matricule(), l.readBy(), l.employeeFullName(),
                        l.status(), l.sharePointUrl(), l.errorMessage(),
                        l.grossSalary(), l.totalContributions(), l.netPay()))
                .toList();
        BatchResult result = new BatchResult(s.totalPages(), s.successCount(), s.errorCount(),
                s.unidentifiedCount(), s.duplicateCount(), s.toVerifyCount(), details);
        return new BatchDto(s.id(), s.createdAt(), s.paysId(),
                pays != null ? pays.getFrenchLabel() : null, pays != null ? pays.getIsoCode() : null,
                s.periodYear(), s.periodMonth(), s.fileName(), s.activityRef(),
                s.grossTotal(), s.contributionsTotal(), s.netTotal(), s.createdBy(),
                replacedBy != null ? replacedBy.getBatchId() : null,
                replacedBy != null ? replacedBy.getDoneAt() : null,
                deleted ? last.getDoneAt() : null, result);
    }

    // ── Outils ───────────────────────────────────────────────────────────────

    private PayslipBatchSnapshot read(PayslipBatchAudit a) {
        try {
            return json.readValue(a.getSnapshot(), PayslipBatchSnapshot.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new IllegalStateException("Contenu illisible pour le lot " + a.getReplacedBatchId()
                    + " (audit " + a.getId() + ")", e);
        }
    }

    private String toJson(PayslipBatchSnapshot s) {
        try {
            return json.writeValueAsString(s);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Lot " + s.id() + " impossible à garder dans l'audit", e);
        }
    }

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

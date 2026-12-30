package com.daf360.payroll.modules.simulation.service;

import com.daf360.payroll.modules.ref.service.UserContextService;
import com.daf360.payroll.modules.simulation.entity.CohortSavedSimulation;
import com.daf360.payroll.modules.simulation.repository.CohortSavedSimulationRepository;
import com.daf360.payroll.security.PaysScopeContext;
import com.daf360.payroll.security.PaysScopeGuard;
import com.daf360.payroll.security.PermissionCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Historique des simulations cohorte enregistrées (V36), partagé entre les utilisateurs du
 * même périmètre pays — comme les simulations individuelles. Une simulation « Par employé »
 * porte les chiffres d'un vrai salarié : elle n'est lue, enregistrée ou supprimée qu'avec la
 * vue individuelle (A2), comme son calcul.
 */
@Service
@Transactional(readOnly = true)
public class CohortSavedSimulationService {

    public record Item(Long id, Long paysId, String scopeKey, String scopeMode,
                       OffsetDateTime createdAt, Long createdBy, JsonNode payload) {}

    public record SaveRequest(Long paysId, String scopeKey, String scopeMode, JsonNode payload) {}

    private final CohortSavedSimulationRepository repo;
    private final UserContextService userContext;
    private final ObjectMapper objectMapper;

    public CohortSavedSimulationService(CohortSavedSimulationRepository repo,
                                        UserContextService userContext,
                                        ObjectMapper objectMapper) {
        this.repo = repo;
        this.userContext = userContext;
        this.objectMapper = objectMapper;
    }

    public List<Item> list() {
        boolean individual = individualView();
        PaysScopeContext.PaysScope scope = PaysScopeGuard.isSuperAdmin() ? null : userContext.getCurrentUserPaysScope();
        return repo.findAllByOrderByCreatedAtDesc().stream()
                .filter(e -> scope == null || scope.allows(e.getPaysId()))
                .filter(e -> individual || !"EMPLOYEE".equals(e.getScopeMode()))
                .map(this::toItem)
                .toList();
    }

    @Transactional
    public Item save(SaveRequest req) {
        if (req == null || req.paysId() == null || req.payload() == null || !req.payload().isObject()) {
            throw new IllegalArgumentException("Simulation cohorte incomplète (pays, contenu).");
        }
        String mode = "EMPLOYEE".equals(req.scopeMode()) ? "EMPLOYEE" : "GROUP";
        String key = req.scopeKey() == null ? "" : req.scopeKey().trim();
        if (key.isEmpty() || key.length() > 400) throw new IllegalArgumentException("Périmètre de simulation invalide.");
        checkPays(req.paysId());
        checkMode(mode);

        CohortSavedSimulation e = new CohortSavedSimulation();
        e.setPaysId(req.paysId());
        e.setScopeKey(key);
        e.setScopeMode(mode);
        e.setPayload(write(stripIdentity((ObjectNode) req.payload().deepCopy())));
        e.setCreatedBy(userContext.currentUserId());
        e.setCreatedAt(OffsetDateTime.now());
        return toItem(repo.save(e));
    }

    /** « Afficher quand même » sur une simulation à couverture faible : la pop-up ne revient plus. */
    @Transactional
    public Item acknowledgeCoverage(Long id) {
        CohortSavedSimulation e = findInScope(id);
        JsonNode node = read(e.getPayload());
        if (node instanceof ObjectNode o) {
            o.put("coverageAck", true);
            e.setPayload(write(o));
        }
        return toItem(repo.save(e));
    }

    /** `wholeSimulation` : toutes les versions du même périmètre ; sinon cette version seule. */
    @Transactional
    public void delete(Long id, boolean wholeSimulation) {
        CohortSavedSimulation e = findInScope(id);
        if (wholeSimulation) repo.deleteAll(repo.findByPaysIdAndScopeKey(e.getPaysId(), e.getScopeKey()));
        else repo.delete(e);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private CohortSavedSimulation findInScope(Long id) {
        CohortSavedSimulation e = repo.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Simulation cohorte introuvable : " + id));
        checkPays(e.getPaysId());
        checkMode(e.getScopeMode());
        return e;
    }

    private void checkPays(Long paysId) {
        if (PaysScopeGuard.isSuperAdmin()) return;
        PaysScopeContext.PaysScope scope = userContext.getCurrentUserPaysScope();
        if (paysId == null || scope == null || !scope.allows(paysId)) {
            throw new AccessDeniedException("Simulation hors de votre périmètre pays");
        }
    }

    private void checkMode(String mode) {
        if ("EMPLOYEE".equals(mode) && !individualView()) {
            throw new AccessDeniedException("Simulation par employé : vue individuelle requise.");
        }
    }

    private static boolean individualView() {
        return PaysScopeGuard.isSuperAdmin() || PaysScopeGuard.hasAuthority(PermissionCatalog.VIEW_INDIVIDUAL);
    }

    /** L'id et la date sont ceux du serveur, jamais ceux envoyés dans le contenu. */
    private static ObjectNode stripIdentity(ObjectNode o) {
        o.remove("id");
        o.remove("createdAt");
        o.remove("draft");
        return o;
    }

    private Item toItem(CohortSavedSimulation e) {
        return new Item(e.getId(), e.getPaysId(), e.getScopeKey(), e.getScopeMode(),
                e.getCreatedAt(), e.getCreatedBy(), read(e.getPayload()));
    }

    private JsonNode read(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            return objectMapper.createObjectNode();
        }
    }

    private String write(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Contenu de simulation illisible.");
        }
    }
}

package com.daf360.payroll.web;

import com.daf360.payroll.engine.ConvergenceException;
import com.daf360.payroll.engine.CyclicDependencyException;
import com.daf360.payroll.modules.ref.service.FxEntryConversionException;
import com.daf360.payroll.modules.simulation.service.PdfGenerationException;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.NoSuchElementException;
import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(com.daf360.payroll.engine.formula.AssemblyFormulaException.class)
    public ProblemDetail handleAssemblyFormula(com.daf360.payroll.engine.formula.AssemblyFormulaException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(422);
        pd.setDetail(ex.getMessage());
        return pd;
    }

    @ExceptionHandler(CyclicDependencyException.class)
    public ProblemDetail handleCyclicDependency(CyclicDependencyException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(422);
        pd.setDetail(ex.getMessage());
        pd.setProperty("cycleCodes", ex.getCycleCodes());
        return pd;
    }

    @ExceptionHandler(ConvergenceException.class)
    public ProblemDetail handleConvergence(ConvergenceException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(422);
        pd.setDetail("Le calcul n'a pas convergé après " + ex.getIterations()
                + " itérations. Vérifiez les paramètres de paie ou augmentez le nombre d'itérations.");
        return pd;
    }

    @ExceptionHandler(FxEntryConversionException.class)
    public ProblemDetail handleFxEntryConversion(FxEntryConversionException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(422);
        pd.setDetail(ex.getMessage());
        return pd;
    }

    /** pdf-service injoignable ou réponse vide — message lisible plutôt qu'un 500 générique. */
    @ExceptionHandler(PdfGenerationException.class)
    public ProblemDetail handlePdfGeneration(PdfGenerationException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.SERVICE_UNAVAILABLE);
        pd.setDetail(ex.getMessage());
        return pd;
    }

    /** The HR service could not be read: a cohort built on an empty workforce would be a
     *  false "0" — say so instead (A3). */
    @ExceptionHandler(com.daf360.payroll.modules.simulation.client.HrServiceUnavailableException.class)
    public ProblemDetail handleHrUnavailable(com.daf360.payroll.modules.simulation.client.HrServiceUnavailableException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.SERVICE_UNAVAILABLE);
        pd.setTitle("Service RH indisponible");
        pd.setDetail(ex.getMessage());
        return pd;
    }

    /** Unreadable body — malformed JSON, or a value of the wrong type ("abc" for a number).
     *  Was a 500 through the catch-all below (A4). The message names the field when Jackson
     *  knows it, never the raw value. */
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadable(org.springframework.http.converter.HttpMessageNotReadableException ex) {
        String field = null;
        if (ex.getCause() instanceof com.fasterxml.jackson.databind.JsonMappingException jme
                && !jme.getPath().isEmpty()) {
            field = jme.getPath().stream()
                    .map(r -> r.getFieldName() != null ? r.getFieldName() : "[" + r.getIndex() + "]")
                    .collect(Collectors.joining("."));
        }
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        pd.setDetail(field != null
                ? "Valeur invalide pour le champ « " + field + " »."
                : "Corps de requête illisible (JSON invalide).");
        if (field != null) pd.setProperty("field", field);
        return pd;
    }

    /** Bean-validation failure (@NotNull, @Positive…) — a 400 with the offending fields,
     *  instead of the generic 500 it fell into before (A4). */
    @ExceptionHandler(org.springframework.web.bind.MethodArgumentNotValidException.class)
    public ProblemDetail handleInvalid(org.springframework.web.bind.MethodArgumentNotValidException ex) {
        String fields = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + " " + fe.getDefaultMessage())
                .collect(Collectors.joining(" ; "));
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        pd.setDetail("Requête invalide : " + (fields.isEmpty() ? "données incorrectes" : fields) + ".");
        return pd;
    }

    /** A path or query value of the wrong type (`/cohort/abc`) — 400, not the generic 500. */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        pd.setDetail("Valeur invalide pour le paramètre « " + ex.getName() + " ».");
        return pd;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleBadRequest(IllegalArgumentException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        pd.setDetail(ex.getMessage());
        return pd;
    }

    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail handleConflict(IllegalStateException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.CONFLICT);
        pd.setDetail(ex.getMessage());
        return pd;
    }

    /** A "not found" thrown as a bare NoSuchElementException (ParameterSetService,
     * EmployeePayrollConfigService) previously fell through to the generic 500 handler below —
     * this restores the 404 both callers' own comments already claimed they'd get. */
    @ExceptionHandler(NoSuchElementException.class)
    public ProblemDetail handleNotFound(NoSuchElementException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        pd.setDetail(ex.getMessage());
        return pd;
    }

    /** Même 404 pour un `findById(...).orElseThrow(EntityNotFoundException)` — p. ex. une
     *  simulation ouverte par son URL (`/payroll/simulator/:id`) qui n'existe plus. */
    @ExceptionHandler(EntityNotFoundException.class)
    public ProblemDetail handleEntityNotFound(EntityNotFoundException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
        pd.setDetail(ex.getMessage());
        return pd;
    }

    /** A CHECK/UNIQUE constraint rejecting an otherwise well-formed request (e.g. an
     * unrecognized contract_type code) is a client input problem, not a server fault — surface
     * it as 400 instead of the opaque generic 500 below. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        pd.setDetail("La requête viole une contrainte de données (valeur invalide ou doublon).");
        return pd;
    }

    /**
     * 403.
     *
     * Le log dit QUI a été refusé et avec QUELLES autorités : un « Access Denied » nu ne
     * permet pas de distinguer les deux causes réelles, qui appellent des correctifs
     * opposés — jeton rejeté (mauvais `JWT_SECRET`, principal anonyme) contre jeton
     * valide dont la revendication `permissions` ne porte aucun code `PAYROLL_*` (droit
     * non accordé en base, ou accordé APRÈS l'ouverture de session : les permissions sont
     * figées dans le jeton à la connexion).
     *
     * Les codes sont journalisés tels quels : ce sont des noms de droits, pas des données
     * personnelles, et c'est précisément la liste qu'il faut comparer à `@PreAuthorize`.
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleForbidden(AccessDeniedException ex) {
        // A refusal our own services raise on purpose (own advance, country out of scope…)
        // carries a message meant for the user: pass it through instead of the generic
        // "no rights" text, which sent people off re-granting permissions they already had.
        // @PreAuthorize denials are a subclass (AuthorizationDeniedException) or, on older
        // Spring Security, the literal "Access Denied" — those stay generic below.
        if (ex.getClass() == AccessDeniedException.class && ex.getMessage() != null
                && !"Access Denied".equals(ex.getMessage())) {
            log.info("403 — règle métier : {}", ex.getMessage());
            ProblemDetail rule = ProblemDetail.forStatus(HttpStatus.FORBIDDEN);
            rule.setDetail(ex.getMessage());
            return rule;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();

        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            log.warn("403 — aucun principal authentifié : le jeton est absent, expiré ou "
                   + "rejeté (vérifier que app.jwt-secret est identique à celui du portail).");
        } else {
            String held = auth.getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority)
                    .filter(a -> a.startsWith("PAYROLL_"))
                    .sorted()
                    .collect(Collectors.joining(", "));
            // Total 0 = the token that won carries no `permissions` claim at all: that is the
            // daf360_access cookie, i.e. the Bearer rhToken was missing or rejected (secret
            // mismatch). Total > 0 with no PAYROLL_* = the role really lacks the grants.
            int total = auth.getAuthorities().size();
            log.warn("403 — utilisateur {} authentifié mais sans droit suffisant. "
                   + "Codes PAYROLL_* portés par le jeton : [{}] (droits au total : {}). "
                   + "Total 0 : jeton Bearer absent ou rejeté, vérifier app.jwt-secret. "
                   + "Sinon : accorder les droits (RolePermissions) PUIS se reconnecter, "
                   + "la revendication est figée à la connexion.",
                    auth.getName(), held.isEmpty() ? "aucun" : held, total);
        }

        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.FORBIDDEN);
        pd.setDetail("Accès refusé. Vous n'avez pas les droits nécessaires pour effectuer cette action.");
        return pd;
    }

    /** A URL that maps to nothing — typically the browser's own `/favicon.ico` when
     *  localhost:8893 is opened in a tab. It fell into the catch-all below and was logged
     *  as a 500 with a full stack trace; it is a plain 404, not a server fault. */
    @ExceptionHandler(NoResourceFoundException.class)
    public ProblemDetail handleNoResource(NoResourceFoundException ex) {
        log.debug("404 : {}", ex.getMessage());
        return ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
    }

    /** An upload over spring.servlet.multipart.max-file-size (10 MB) — a user error, not a 500. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ProblemDetail handleUploadTooLarge(MaxUploadSizeExceededException ex) {
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.PAYLOAD_TOO_LARGE);
        pd.setDetail("Fichier trop volumineux (10 Mo maximum).");
        return pd;
    }

    /** A multipart body the server could not read (no file part, broken upload). */
    @ExceptionHandler({ MultipartException.class, MissingServletRequestPartException.class })
    public ProblemDetail handleBadUpload(Exception ex) {
        log.warn("Upload refusé : {}", ex.toString());
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        pd.setDetail("Le fichier n'a pas pu être lu. Choisissez-le à nouveau puis réessayez.");
        return pd;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleGeneric(Exception ex) {
        // Sans ce log, un 500 générique ne laisse aucune trace nulle part : ni ici, ni côté
        // JDBC/Hibernate (silencieux pour toute exception levée hors de la couche SQL elle-même).
        log.error("500 non classifié : {}", ex.getMessage(), ex);
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        pd.setDetail("Une erreur interne s'est produite. Veuillez réessayer ou contacter le support.");
        return pd;
    }
}

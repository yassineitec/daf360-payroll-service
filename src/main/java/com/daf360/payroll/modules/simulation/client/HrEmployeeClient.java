package com.daf360.payroll.modules.simulation.client;

import com.daf360.payroll.config.AppProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * Calls the HR service's internal endpoints (rh-service's InternalPayrollSyncController) to
 * fetch employee salary/profile data, authenticated by the {@code X-Internal-Key} shared
 * secret ({@code app.hr-internal-api-key}, the same value as rh's INTERNAL_API_KEY) — the
 * same pattern HrAdvanceClient uses for salary advances.
 */
@Slf4j
@Component
public class HrEmployeeClient {

    private final AppProperties appProperties;
    private final ObjectMapper  objectMapper;
    private final RestClient    restClient;

    public HrEmployeeClient(AppProperties appProperties, ObjectMapper objectMapper) {
        this.appProperties = appProperties;
        this.objectMapper  = objectMapper;

        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(5_000);
        f.setReadTimeout(15_000);
        this.restClient = RestClient.builder().requestFactory(f).build();
    }

    /**
     * Returns the country's active workforce (ACTIVE/ON_LEAVE/ON_MISSION) with salary/profile
     * data, for CohortAggregateService's budget projections. Each element has: userId, paysId,
     * contractType, grade, discipline, salaireNetRh.
     *
     * Fails soft to an empty list on any error, matching {@link #findEmployeeByUserId}'s own
     * convention — but note an empty list here reads as a valid "no employees in this cohort"
     * to the caller, not a failure signal. That's fine once this call actually succeeds; it
     * was NOT fine while this endpoint didn't exist on the RH side (a permanent, unnoticed 401
     * masquerading as an always-empty cohort) — fixed alongside {@link #findEmployeeByUserId}.
     */
    public List<HrEmployeeDto> fetchActiveEmployees(Long paysId) {
        String url = appProperties.getHrApiBaseUrl()
                + "/api/hr/internal/payroll-sync/employees?paysId=" + paysId;
        try {
            byte[] body = restClient.get()
                    .uri(url)
                    .header("X-Internal-Key", appProperties.getHrInternalApiKey())
                    .retrieve()
                    .body(byte[].class);

            if (body == null || body.length == 0) return List.of();
            return objectMapper.readValue(body, new TypeReference<>() {});
        } catch (RestClientException ex) {
            log.warn("HR employee sync failed for paysId={}: {}", paysId, ex.getMessage());
            return List.of();
        } catch (Exception ex) {
            log.error("Unexpected error fetching HR employees for paysId={}", paysId, ex);
            return List.of();
        }
    }

    /**
     * Same list as {@link #fetchActiveEmployees}, but a failure is a failure: HR unreachable,
     * a 401/403 on the internal key or an unreadable body throws
     * {@link HrServiceUnavailableException} (→ 503) instead of returning an empty list that a
     * cohort would report as "0 employees, cost 0" (A3, cohort hardening).
     */
    public List<HrEmployeeDto> fetchActiveEmployeesOrThrow(Long paysId) {
        String url = appProperties.getHrApiBaseUrl()
                + "/api/hr/internal/payroll-sync/employees?paysId=" + paysId;
        byte[] body;
        try {
            body = restClient.get()
                    .uri(url)
                    .header("X-Internal-Key", appProperties.getHrInternalApiKey())
                    .retrieve()
                    .body(byte[].class);
        } catch (RestClientException ex) {
            log.warn("HR employee sync failed for paysId={}: {}", paysId, ex.getClass().getSimpleName());
            throw new HrServiceUnavailableException(
                    "Le service RH est injoignable ou a refusé l'accès : la liste des employés n'a pas pu être lue. "
                    + "Aucun chiffre n'est calculé. Réessayez plus tard ou contactez l'administrateur.", ex);
        }
        if (body == null || body.length == 0) return List.of();
        try {
            return objectMapper.readValue(body, new TypeReference<>() {});
        } catch (Exception ex) {
            throw new HrServiceUnavailableException(
                    "Le service RH a renvoyé une réponse illisible : la liste des employés n'a pas pu être lue.", ex);
        }
    }

    /**
     * Fetches a single employee's payroll-relevant profile by userId.
     * Returns empty if the employee is not found or the HR service is unavailable.
     * Used by IndividualSimulationService to hydrate simulation context (C4), and by
     * EmployeePayrollConfigService.getOrDefault() to default a never-configured employee's
     * country/contract type (Rémunération tab, "Calculer le net").
     */
    public Optional<HrEmployeeDto> findEmployeeByUserId(Long userId) {
        String url = appProperties.getHrApiBaseUrl()
                + "/api/hr/internal/payroll-sync/employees/" + userId;
        try {
            byte[] body = restClient.get()
                    .uri(url)
                    .header("X-Internal-Key", appProperties.getHrInternalApiKey())
                    .retrieve()
                    .body(byte[].class);

            if (body == null || body.length == 0) return Optional.empty();
            return Optional.of(objectMapper.readValue(body, HrEmployeeDto.class));
        } catch (RestClientException ex) {
            log.warn("HR profile lookup failed for userId={}: {}", userId, ex.getMessage());
            return Optional.empty();
        } catch (Exception ex) {
            log.error("Unexpected error fetching HR profile for userId={}", userId, ex);
            return Optional.empty();
        }
    }

    /**
     * Mirrors the employee's current net salary (employee_payroll_config.current_net_salary,
     * in the country's working currency) into RH's employee_profiles.salaire_net_rh, which the
     * salary certificate, the offboarding settlement and Cohort projections read. RH owns no
     * salary editor any more — this push is the only thing keeping that column current.
     *
     * Fails soft (returns false, logs a warning): a configuration save must not be undone
     * because RH is momentarily unreachable; the next save pushes again.
     */
    public boolean pushCurrentNetSalary(Long userId, BigDecimal netSalary) {
        String url = appProperties.getHrApiBaseUrl()
                + "/api/hr/internal/payroll-sync/employees/" + userId + "/current-net-salary";
        try {
            restClient.put()
                    .uri(url)
                    .header("X-Internal-Key", appProperties.getHrInternalApiKey())
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .body(java.util.Map.of("netSalary", netSalary))
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (Exception ex) {
            log.warn("RH salary sync failed for userId={} (salaire_net_rh left unchanged): {}", userId, ex.getMessage());
            return false;
        }
    }

    /** Projection of PayrollEmployeeDto from the HR service. {@code married} /
     *  {@code childrenCount} feed the IRPP family deduction (RH is their source of truth);
     *  null when an older RH build doesn't send them yet. */
    public record HrEmployeeDto(
            Long       userId,
            Long       paysId,
            String     contractType,
            String     grade,
            String     discipline,
            BigDecimal salaireNetRh,
            Boolean    married,
            Integer    childrenCount,
            /** Date d'embauche RH (null pour un RH plus ancien) : période d'imposition de l'année d'embauche. */
            java.time.LocalDate hireDate
    ) {
        public HrEmployeeDto(Long userId, Long paysId, String contractType, String grade, String discipline,
                             BigDecimal salaireNetRh, Boolean married, Integer childrenCount) {
            this(userId, paysId, contractType, grade, discipline, salaireNetRh, married, childrenCount, null);
        }
    }
}

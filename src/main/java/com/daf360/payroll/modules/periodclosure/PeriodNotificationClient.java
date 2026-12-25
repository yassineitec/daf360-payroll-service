package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.config.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

/**
 * Sends the payroll-closing notifications (reminders, automatic-close notice) through RH's
 * routing engine: {@code POST {hr}/api/hr/internal/notifications}, {@code X-Internal-Key} =
 * {@code app.hr-internal-api-key}. Recipients come from RH's rules (holders of
 * PAYROLL_CLOSE_PERIOD of the country), so there is no subject user.
 * Fails soft: returns false and logs, never throws — the caller decides whether to retry.
 */
@Slf4j
@Component
public class PeriodNotificationClient {

    private final AppProperties appProperties;
    private final RestClient restClient;

    public PeriodNotificationClient(AppProperties appProperties) {
        this.appProperties = appProperties;
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(3_000);
        f.setReadTimeout(8_000);
        this.restClient = RestClient.builder().requestFactory(f).build();
    }

    /** @return true when RH accepted the notification. */
    public boolean notify(String eventCode, Long paysId, Long entityId, Map<String, String> templateVars) {
        try {
            restClient.post().uri(appProperties.getHrApiBaseUrl() + "/api/hr/internal/notifications")
                    .header("X-Internal-Key", appProperties.getHrInternalApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new Request(eventCode, paysId, null, entityId, templateVars))
                    .retrieve().toBodilessEntity();
            return true;
        } catch (Exception ex) {
            log.warn("RH notification {} for period closure {} (pays {}) not sent: {}",
                    eventCode, entityId, paysId, ex.getMessage());
            return false;
        }
    }

    record Request(String eventCode, Long paysId, Long subjectUserId, Long entityId, Map<String, String> templateVars) {}
}

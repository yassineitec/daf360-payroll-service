package com.daf360.payroll.modules.periodclosure;

import com.daf360.payroll.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class PeriodNotificationClientTest {

    private HttpServer server;

    @AfterEach void stop() { if (server != null) server.stop(0); }

    private PeriodNotificationClient client(int status, AtomicReference<String> seen) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/hr/internal/notifications", ex -> {
            seen.set(ex.getRequestMethod() + "|" + ex.getRequestHeaders().getFirst("X-Internal-Key") + "|"
                    + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(status, -1);
            ex.close();
        });
        server.start();
        AppProperties props = new AppProperties();
        props.setHrApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        props.setHrInternalApiKey("secret");
        return new PeriodNotificationClient(props);
    }

    @Test void postsEventWithKeyAndVars() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        boolean ok = client(200, seen).notify("PAYROLL_CLOSING_REMINDER", 179L, 7L, Map.of("month", "11/2026"));
        assertThat(ok).isTrue();
        assertThat(seen.get()).startsWith("POST|secret|")
                .contains("\"eventCode\":\"PAYROLL_CLOSING_REMINDER\"", "\"paysId\":179", "\"entityId\":7",
                        "\"month\":\"11/2026\"");
    }

    @Test void refusedIsFalse() throws Exception {
        assertThat(client(500, new AtomicReference<>()).notify("X", 1L, 1L, Map.of())).isFalse();
    }

    @Test void unreachableIsFalse() {
        AppProperties props = new AppProperties();
        props.setHrApiBaseUrl("http://127.0.0.1:1");
        assertThat(new PeriodNotificationClient(props).notify("X", 1L, 1L, Map.of())).isFalse();
    }
}

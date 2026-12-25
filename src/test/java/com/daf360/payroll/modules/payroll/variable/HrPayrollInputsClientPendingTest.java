package com.daf360.payroll.modules.payroll.variable;

import com.daf360.payroll.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class HrPayrollInputsClientPendingTest {

    private HttpServer server;

    @AfterEach void stop() { if (server != null) server.stop(0); }

    private HrPayrollInputsClient client(int status, String json, AtomicReference<String> seen) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/hr/internal/payroll-inputs/pending", ex -> {
            seen.set(ex.getRequestURI().getRawQuery() + "|" + ex.getRequestHeaders().getFirst("X-Internal-Key"));
            byte[] b = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
            if (b.length > 0) ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        AppProperties props = new AppProperties();
        props.setHrApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        props.setHrInternalApiKey("k");
        return new HrPayrollInputsClient(props, new ObjectMapper());
    }

    @Test void readsCountsAndSendsKeyAndQuery() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        var c = client(200, "{\"absences\":2,\"autorisations\":1,\"modifications\":3,\"extra\":1}", seen);
        var r = c.pending(179L, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 12, 25));
        assertThat(r).contains(new HrPayrollInputsClient.PendingCounts(2, 1, 3));
        assertThat(seen.get()).isEqualTo("paysId=179&from=2026-11-26&to=2026-12-25|k");
    }

    @Test void serverErrorIsEmpty() throws Exception {
        var c = client(500, "{}", new AtomicReference<>());
        assertThat(c.pending(1L, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31))).isEmpty();
    }

    @Test void unreachableIsEmpty() {
        AppProperties props = new AppProperties();
        props.setHrApiBaseUrl("http://127.0.0.1:1");
        var c = new HrPayrollInputsClient(props, new ObjectMapper());
        assertThat(c.pending(1L, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31))).isEmpty();
    }
}

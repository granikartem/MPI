package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.karavany.audit.AuditEvent;
import com.karavany.risk.RiskAssessment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultHandler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-292: доказательства для протокола 7.4.8 (TestPlan 5.2.8, шаг 8; п. 20 «Известных пробелов покрытия»).
 * <p>
 * Каждый HTTP-обмен теста перехватывается {@link MockMvcBuilderCustomizer} с {@code alwaysDo} и складывается в
 * список; журнал заглушек WireMock читается {@code EXTERNAL.getAllServeEvents()}; контрольные выборки PostgreSQL и
 * MongoDB снимаются в {@code @AfterEach}. Всё это пишется файлами в
 * {@code backend/build/integration-evidence/<класс>/<метод>/}: {@code http-exchanges.json},
 * {@code wiremock-serve-events.json}, {@code postgres-control.json}, {@code mongo-control.json}. {@code @AfterEach}
 * проверяет, что каждый файл создан и непуст, поэтому зелёный тест подтверждает наличие доказательств.
 * <p>
 * Сценарий: организация и сотрудники → заявка по шаблону с расчётом Wasteland Intel → READY → загрузка и выход →
 * КПП с пошлиной 120 CAPS (запрос NCR) → доставка → приёмка → CLOSED.
 */
class EvidenceCaptureIntegrationTest extends IntegrationGapsTestBase {

    @TestConfiguration
    static class EvidenceConfiguration {

        @Bean
        EvidenceRecorder evidenceRecorder() {
            return new EvidenceRecorder();
        }

        @Bean
        MockMvcBuilderCustomizer evidenceCustomizer(EvidenceRecorder recorder) {
            return builder -> builder.alwaysDo(recorder);
        }
    }

    /** Слушатель MockMvc alwaysDo: копит обмен запрос-ответ всех вызовов тестового класса. */
    static class EvidenceRecorder implements ResultHandler {

        private final List<Map<String, Object>> exchanges =
                Collections.synchronizedList(new ArrayList<>());

        @Override
        public void handle(MvcResult result) throws Exception {
            MockHttpServletRequest request = result.getRequest();
            MockHttpServletResponse response = result.getResponse();
            Map<String, Object> exchange = new LinkedHashMap<>();
            exchange.put("method", request.getMethod());
            exchange.put("uri", request.getRequestURI());
            if (request.getQueryString() != null) {
                exchange.put("query", request.getQueryString());
            }
            exchange.put("session", request.getSession(false) != null);
            if (request.getContentType() != null) {
                exchange.put("requestContentType", request.getContentType());
            }
            byte[] requestBytes = request.getContentAsByteArray();
            String requestBody = requestBytes == null ? "" : new String(requestBytes, StandardCharsets.UTF_8);
            if (!requestBody.isEmpty()) {
                exchange.put("requestBody", requestBody);
            }
            exchange.put("status", response.getStatus());
            exchange.put("responseContentType", response.getContentType());
            exchange.put("responseBody", response.getContentAsString(StandardCharsets.UTF_8));
            synchronized (exchanges) {
                exchanges.add(exchange);
            }
        }

        List<Map<String, Object>> snapshot() {
            synchronized (exchanges) {
                return new ArrayList<>(exchanges);
            }
        }

        void clear() {
            exchanges.clear();
        }
    }

    @Autowired
    private EvidenceRecorder recorder;

    private TestOrg evidenceOrg;
    private UUID evidenceRequestId;

    @BeforeEach
    void resetEvidence() {
        recorder.clear();
        evidenceOrg = null;
        evidenceRequestId = null;
    }

    @Test
    @DisplayName("INT-292 / TestPlan 7.4.8, UC-7, UC-14, UC-15, UC-16, UC-18, FR-6, FR-15, FR-18, FR-22 — доказательства: "
            + "обмен запрос-ответ (MockMvc alwaysDo), журнал заглушек WireMock (getAllServeEvents в @AfterEach) и "
            + "контрольные выборки PostgreSQL/MongoDB сохраняются файлами в build/integration-evidence; сценарий: "
            + "заявка с риском Intel → READY → выход → КПП с пошлиной 120 CAPS (NCR) → доставка → приёмка → CLOSED")
    void evidenceForExchangeStubJournalAndControlSamples() throws Exception {
        TestOrg org = newOrganization();
        evidenceOrg = org;
        UUID requestId = newRequest(org, 1000);
        evidenceRequestId = requestId;
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/" + requestId).andExpect(status().isOk()))
                .get("request").get("riskScore").asInt()).isEqualTo(52);

        makeReady(org, requestId);
        depart(org, requestId);
        UUID gateId = UUID.randomUUID();
        JsonNode gate = sendEvent(master(org, requestId), requestId, gateWithAmountBody(gateId, now(), 120));
        assertThat(gate.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(gate.get("gate").get("tariffAsOf").isNull()).isFalse();
        deliver(org, requestId, DEFAULT_SEAL);
        receive(org, requestId, DEFAULT_SEAL);
        closeTrip(org, requestId);

        assertThat(statusOf(org, requestId)).isEqualTo("CLOSED");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELIVERED", "CLOSED");
        assertThat(gateAmount(gateId)).isEqualByComparingTo("120");
        assertThat(EXTERNAL.findAll(getRequestedFor(urlPathEqualTo("/threats")))).hasSize(1);
        assertThat(EXTERNAL.findAll(getRequestedFor(urlPathEqualTo("/ncr/tolls/" + ROUTE_GATE)))).hasSize(1);

        // Обмен запрос-ответ уже накоплен alwaysDo: есть вход в систему, заявка, события и доставка.
        List<Map<String, Object>> exchanges = recorder.snapshot();
        assertThat(exchanges).isNotEmpty();
        assertThat(exchanges).anySatisfy(exchange -> {
            assertThat(exchange.get("method")).isEqualTo("POST");
            assertThat(exchange.get("uri")).isEqualTo("/api/requests");
            assertThat((String) exchange.get("responseBody")).contains("\"riskScore\":52");
        });
        assertThat(exchanges).anySatisfy(exchange -> {
            assertThat(exchange.get("uri")).isEqualTo("/api/requests/" + requestId + "/delivery");
            assertThat(exchange.get("status")).isEqualTo(200);
        });
        assertThat(exchanges).anySatisfy(exchange -> {
            assertThat(exchange.get("uri")).isEqualTo("/api/requests/" + requestId + "/status");
            assertThat((String) exchange.get("requestBody")).contains("CLOSED");
        });
    }

    /**
     * Сохраняет доказательства 7.4.8 после каждого теста: обмен запрос-ответ из alwaysDo, журнал заглушек WireMock,
     * контрольные выборки PostgreSQL и MongoDB. Файлы пишутся в build/integration-evidence/<класс>/<метод>/.
     */
    @AfterEach
    void saveEvidence(TestInfo testInfo) throws Exception {
        String method = testInfo.getTestMethod().orElseThrow().getName();
        Path dir = Path.of("build", "integration-evidence", getClass().getSimpleName(), method);
        Files.createDirectories(dir);

        Path exchangesFile = dir.resolve("http-exchanges.json");
        writeJson(exchangesFile, recorder.snapshot());

        List<Map<String, Object>> serveEvents = new ArrayList<>();
        for (ServeEvent event : EXTERNAL.getAllServeEvents()) {
            LoggedRequest request = event.getRequest();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("method", request.getMethod().getName());
            entry.put("url", request.getUrl());
            entry.put("absoluteUrl", request.getAbsoluteUrl());
            entry.put("requestBody", request.getBodyAsString());
            entry.put("requestHeaders", request.getHeaders().toString());
            entry.put("loggedAt", request.getLoggedDate().toInstant().toString());
            entry.put("responseStatus", event.getResponse().getStatus());
            entry.put("responseBody", event.getResponse().getBodyAsString());
            entry.put("responseHeaders", event.getResponse().getHeaders().toString());
            serveEvents.add(entry);
        }
        Path stubsFile = dir.resolve("wiremock-serve-events.json");
        writeJson(stubsFile, serveEvents);

        Path postgresFile = dir.resolve("postgres-control.json");
        writeJson(postgresFile, postgresControl());
        Path mongoFile = dir.resolve("mongo-control.json");
        writeJson(mongoFile, mongoControl());

        assertThat(recorder.snapshot()).as("обмен запрос-ответ сохранён").isNotEmpty();
        assertThat(serveEvents).as("журнал заглушек WireMock сохранён").isNotEmpty();
        assertThat(Files.size(exchangesFile)).isPositive();
        assertThat(Files.size(stubsFile)).isPositive();
        assertThat(Files.size(postgresFile)).isPositive();
        assertThat(Files.size(mongoFile)).isPositive();
    }

    private void writeJson(Path file, Object value) throws Exception {
        json.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), value);
    }

    /** Контрольная выборка PostgreSQL по заявке теста (null-поля допустимы, если тест не дошёл до шага). */
    private Map<String, Object> postgresControl() {
        Map<String, Object> control = new LinkedHashMap<>();
        if (evidenceRequestId == null) {
            return control;
        }
        control.put("caravan_request", jdbc.queryForMap("""
                select id, status, cargo_value_caps, risk_score, risk_status, recommendation,
                       departure_time, eta_hours
                from caravan_request where id = ?""", evidenceRequestId));
        control.put("request_status_history", jdbc.queryForList("""
                select from_status, to_status, actor_role, reason, occurred_at
                from request_status_history where request_id = ? order by occurred_at""", evidenceRequestId));
        control.put("trip_field_event", jdbc.queryForList("""
                select event_id, kind, actor_id, occurred_at,
                       document->'gate'->>'code' as gate_code,
                       document->'gate'->>'amount' as gate_amount,
                       document->'gate'->>'currency' as gate_currency,
                       document->'gate'->>'tariffAsOf' as tariff_as_of
                from trip_field_event where request_id = ? order by sequence_no""", evidenceRequestId));
        control.put("delivery_confirmation", jdbc.queryForList("""
                select event_id, seal_code, seal_intact, seal_matches, recipient, delivered_at
                from delivery_confirmation where request_id = ?""", evidenceRequestId));
        control.put("trip_reception", jdbc.queryForList("""
                select document->>'matches' as matches, document->>'sealCode' as seal_code,
                       document->>'receivedAt' as received_at
                from trip_reception where request_id = ?""", evidenceRequestId));
        control.put("trip_crew_member", jdbc.queryForList("""
                select role, user_id, extra_guard from trip_crew_member
                where request_id = ? order by role, user_id""", evidenceRequestId));
        control.put("trip_supply_reservation", jdbc.queryForList("""
                select kind, quantity from trip_supply_reservation
                where request_id = ? order by kind""", evidenceRequestId));
        return control;
    }

    /** Контрольная выборка MongoDB: аудит организации и снимки риска заявки. */
    private Map<String, Object> mongoControl() {
        Map<String, Object> control = new LinkedHashMap<>();
        if (evidenceOrg == null || evidenceRequestId == null) {
            return control;
        }
        List<Map<String, Object>> audits = new ArrayList<>();
        for (AuditEvent event : mongo.find(Query.query(Criteria.where("organizationId").is(evidenceOrg.id())),
                AuditEvent.class)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", event.getType());
            row.put("actor", event.getActor());
            row.put("occurredAt", event.getOccurredAt() == null ? null : event.getOccurredAt().toString());
            row.put("details", event.getDetails());
            audits.add(row);
        }
        control.put("audit_event", audits);

        List<Map<String, Object>> snapshots = new ArrayList<>();
        for (RiskAssessment snapshot : mongo.find(
                Query.query(Criteria.where("requestId").is(evidenceRequestId)), RiskAssessment.class)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("status", snapshot.getStatus());
            row.put("score", snapshot.getScore());
            row.put("asOf", snapshot.getAsOf());
            row.put("computedAt", snapshot.getComputedAt() == null ? null : snapshot.getComputedAt().toString());
            row.put("threatSum", snapshot.getThreatSum());
            row.put("base", snapshot.getBase());
            row.put("cargoFactor", snapshot.getCargoFactor());
            snapshots.add(row);
        }
        control.put("risk_assessment", snapshots);
        return control;
    }
}

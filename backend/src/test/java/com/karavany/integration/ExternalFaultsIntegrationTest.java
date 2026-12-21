package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.karavany.risk.RiskAssessment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.mock.web.MockHttpSession;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-277…INT-291: внешние системы при сбоях (TestPlan 5.2.8, шаг 7; пп. 17–19 «Известных пробелов покрытия»).
 * <p>
 * Wasteland Intel: 4xx (404, 429), сетевые сбои WireMock {@code Fault.*} (CONNECTION_RESET_BY_PEER, EMPTY_RESPONSE,
 * MALFORMED_RESPONSE_CHUNK), ответ чуть меньше таймаута 2 с — принимается; пересчёт POST /risk-score при таймауте и
 * непригодном теле, переход OK → STALE; PUT /route и PUT /cargo-value при устаревших данных и неверном теле Intel.
 * <p>
 * NCR: GATE с суммой при {@code Fault.*}, таймауте, неверном теле и устаревшем тарифе — сумма молча отбрасывается
 * (событие сохраняется без пошлины, как при 503 в INT-189); PUT /events/{eventId}/toll в тех же случаях — 409
 * «Получите данные NCR и подтвердите пошлину», отметка остаётся без суммы и без аудита подтверждения.
 */
class ExternalFaultsIntegrationTest extends IntegrationGapsTestBase {

    private static final String NA_RECOMMENDATION = "risk_score требует пересчёта — Wasteland Intel недоступен";
    private static final String MEDIUM_RECOMMENDATION = "Средний риск: охрана ≥4, стандартные припасы";
    private static final String HIGH_RECOMMENDATION = "Высокий риск: охрана ≥6, усиленные припасы";
    private static final String TOLL_NOT_CONFIRMED = "Получите данные NCR и подтвердите пошлину";

    // ================================================================== п. 17: Wasteland Intel 4xx, Fault.*, граница таймаута

    @ParameterizedTest(name = "HTTP {0}")
    @ValueSource(ints = {404, 429})
    @DisplayName("INT-277 / UC-7 (2а), UC-23 (3а), FR-6 — ответ Wasteland Intel 4xx (404, 429): заявка создана (201), "
            + "risk_score «Н/Д, требует пересчёта», снимок NA в MongoDB, в реестре отметка «Требует пересчёта risk_score»")
    void intelClientErrorMakesRiskUnavailable(int httpStatus) throws Exception {
        stubThreats(aResponse().withStatus(httpStatus).withHeader("Content-Type", "application/json")
                .withBody("{\"error\":\"Wasteland Intel rejected the request\"}"));
        TestOrg org = newOrganization();

        JsonNode created = createPrimmNovac(org, 1000);

        assertRiskUnavailableAfterCreate(org, created);
        assertIntelQueried(1, "PRIMM-NIPTON,NIPTON-NOVAC");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("intelFaults")
    @DisplayName("INT-278 / UC-7 (2а), UC-23 (3а), FR-6 — сетевой сбой Wasteland Intel (Fault.*: CONNECTION_RESET_BY_PEER, "
            + "EMPTY_RESPONSE, MALFORMED_RESPONSE_CHUNK): заявка создана (201), risk_score «Н/Д», снимок NA, отметка "
            + "«Требует пересчёта risk_score» в реестре")
    void intelNetworkFaultMakesRiskUnavailable(String faultName, Fault fault) throws Exception {
        stubThreats(aResponse().withFault(fault));
        TestOrg org = newOrganization();

        JsonNode created = createPrimmNovac(org, 1000);

        assertRiskUnavailableAfterCreate(org, created);
        // JDK HttpURLConnection сам повторяет идемпотентный GET после обрыва/пустого ответа (1–2 обращения);
        // важно, что все обращения — к участкам маршрута, а результат один: risk_score «Н/Д».
        assertIntelQueriedAtLeastOnce("PRIMM-NIPTON,NIPTON-NOVAC");
    }

    static Stream<Arguments> intelFaults() {
        return Stream.of(
                Arguments.of("CONNECTION_RESET_BY_PEER", Fault.CONNECTION_RESET_BY_PEER),
                Arguments.of("EMPTY_RESPONSE", Fault.EMPTY_RESPONSE),
                Arguments.of("MALFORMED_RESPONSE_CHUNK", Fault.MALFORMED_RESPONSE_CHUNK));
    }

    @Test
    @DisplayName("INT-279 / UC-7, UC-23, FR-6 — граница таймаута Wasteland Intel (2 с): ответ с задержкой 1,2 с "
            + "принимается, заявка создана со status OK и risk_score 52, снимок OK, Intel опрошен один раз")
    void intelResponseWithinTimeoutIsAccepted() throws Exception {
        stubThreats(aResponse().withFixedDelay(1200).withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody(threatReport(isoHoursAgo(1), 4, 3)));
        TestOrg org = newOrganization();

        long started = System.nanoTime();
        JsonNode created = createPrimmNovac(org, 1000);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(elapsedMs).as("ответ действительно задержан на 1,2 с").isGreaterThanOrEqualTo(1000);
        UUID id = UUID.fromString(created.get("id").asText());
        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(created.get("riskScore").asInt()).isEqualTo(52);
        assertThat(created.get("recommendation").asText()).isEqualTo(MEDIUM_RECOMMENDATION);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("OK");
        assertThat(riskRow(id).get("risk_score")).isEqualTo(52);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("OK");
        assertThat(attentionCodes(org, id)).isEmpty();
        assertIntelQueried(1, "PRIMM-NIPTON,NIPTON-NOVAC");
    }

    // ================================================================== п. 18: пересчёт, смена маршрута и ценности

    @Test
    @DisplayName("INT-280 / UC-7 (2а), FR-7 — пересчёт POST /risk-score при таймауте Wasteland Intel (3 с при таймауте "
            + "2 с): 200, risk_score «Н/Д, требует пересчёта», новый снимок NA, прежний снимок OK сохранён, в реестре "
            + "отметка «Требует пересчёта risk_score»")
    void riskRecalculationOnIntelTimeoutMarksUnavailable() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("OK");
        assertThat(riskSnapshots(id)).isEqualTo(1);

        stubThreats(aResponse().withFixedDelay(3000).withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody(threatReport(isoHoursAgo(1), 4, 3)));
        JsonNode recalculated = body(postJson(org.as("DISPATCHER"),
                "/api/requests/" + id + "/risk-score", Map.of()).andExpect(status().isOk()));

        assertRecalculationUnavailable(org, id, recalculated);
        assertThat(mongo.count(Query.query(Criteria.where("requestId").is(id).and("status").is("OK")),
                RiskAssessment.class)).as("прежний снимок OK сохранён в истории").isEqualTo(1);
        assertIntelQueried(2, "PRIMM-NIPTON,NIPTON-NOVAC");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidIntelBodies")
    @DisplayName("INT-281 / UC-7 (2а), UC-23 (4а), FR-7 — пересчёт POST /risk-score при непригодном ответе Wasteland "
            + "Intel (HTML, обрезанный JSON, неполный набор участков, пустое тело): 200, risk_score «Н/Д», новый снимок "
            + "NA, прежний снимок OK остаётся, отметка пересчёта в реестре")
    void riskRecalculationOnInvalidIntelBodyMarksUnavailable(String caseName, String contentType, String responseBody)
            throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("OK");
        assertThat(riskSnapshots(id)).isEqualTo(1);

        stubThreats(aResponse().withStatus(200).withHeader("Content-Type", contentType).withBody(responseBody));
        JsonNode recalculated = body(postJson(org.as("DISPATCHER"),
                "/api/requests/" + id + "/risk-score", Map.of()).andExpect(status().isOk()));

        assertRecalculationUnavailable(org, id, recalculated);
        assertThat(mongo.count(Query.query(Criteria.where("requestId").is(id).and("status").is("OK")),
                RiskAssessment.class)).isEqualTo(1);
        assertIntelQueried(2, "PRIMM-NIPTON,NIPTON-NOVAC");
    }

    static Stream<Arguments> invalidIntelBodies() {
        String fresh = isoHoursAgo(1);
        return Stream.of(
                Arguments.of("HTML вместо JSON", "application/json",
                        "<html><body>Wasteland Intel maintenance</body></html>"),
                Arguments.of("обрезанный JSON", "application/json",
                        "{\"asOf\":\"" + fresh + "\",\"segments\":[{\"segment\":\"PRIMM-NIPTON\","),
                Arguments.of("неполный набор участков", "application/json",
                        rawReport(fresh, "{\"segment\":\"PRIMM-NIPTON\",\"threatLevel\":4,\"threats\":[\"LEGION\"]}")),
                Arguments.of("пустое тело", "application/json", ""));
    }

    @Test
    @DisplayName("INT-282 / UC-7 (2б), FR-7 — пересчёт POST /risk-score переводит оценку OK в STALE, когда Wasteland "
            + "Intel вернул данные старше 24 ч: 200, risk_score 52, статус STALE, рекомендация и снимок STALE, в реестре "
            + "отметка «risk_score по устаревшим данным»")
    void riskRecalculationFreshToStale() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("OK");
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("OK");

        stubThreats(okJson(threatReport(isoHoursAgo(25), 4, 3)));
        JsonNode recalculated = body(postJson(org.as("DISPATCHER"),
                "/api/requests/" + id + "/risk-score", Map.of()).andExpect(status().isOk()));

        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("STALE");
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(52);
        assertThat(recalculated.get("recommendation").asText()).isEqualTo(MEDIUM_RECOMMENDATION);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("STALE");
        assertThat(riskRow(id).get("risk_score")).isEqualTo(52);
        assertThat(riskSnapshots(id)).isEqualTo(2);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("STALE");
        assertThat(latestSnapshot(id).getScore()).isEqualTo(52);
        assertThat(mongo.count(Query.query(Criteria.where("requestId").is(id).and("status").is("OK")),
                RiskAssessment.class)).as("прежний снимок OK остаётся в истории").isEqualTo(1);
        assertThat(attentionCodes(org, id)).containsExactly("RISK_DATA_STALE");
        assertIntelQueried(2, "PRIMM-NIPTON,NIPTON-NOVAC");
    }

    @Test
    @DisplayName("INT-283 / UC-5, UC-7 (2б), FR-5, FR-7 — PUT /route при данных Wasteland Intel старше 24 ч: 200, "
            + "маршрут и время выхода сохранены, risk_score 52 со статусом STALE и рекомендацией, снимок STALE, в "
            + "реестре отметка «risk_score по устаревшим данным»")
    void routeChangeWithStaleIntelMarksRiskStale() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("OK");
        assertThat(riskSnapshots(id)).isEqualTo(1);

        stubThreats(okJson(threatReport(isoHoursAgo(25), 4, 3)));
        JsonNode rerouted = body(putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/route",
                Map.of("routeId", TEMPLATE_PRIMM_NOVAC.toString(), "departureTime", "09:30"))
                .andExpect(status().isOk()));

        assertThat(rerouted.get("riskStatus").asText()).isEqualTo("STALE");
        assertThat(rerouted.get("riskScore").asInt()).isEqualTo(52);
        assertThat(rerouted.get("recommendation").asText()).isEqualTo(MEDIUM_RECOMMENDATION);
        assertThat(rerouted.get("departureTime").asText()).startsWith("09:30");
        assertThat(riskRow(id).get("risk_status")).isEqualTo("STALE");
        assertThat(riskRow(id).get("risk_score")).isEqualTo(52);
        assertThat(riskSnapshots(id)).isEqualTo(2);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("STALE");
        assertThat(latestSnapshot(id).getScore()).isEqualTo(52);
        assertThat(attentionCodes(org, id)).containsExactly("RISK_DATA_STALE");
    }

    @Test
    @DisplayName("INT-284 / UC-12, UC-7 (2б), FR-7 — PUT /cargo-value при данных Wasteland Intel старше 24 ч: 200, "
            + "ценность 5000 сохранена, risk_score 62 со статусом STALE и рекомендацией, снимок STALE, в реестре отметка "
            + "«risk_score по устаревшим данным»")
    void cargoValueChangeWithStaleIntelMarksRiskStale() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("OK");
        assertThat(riskSnapshots(id)).isEqualTo(1);

        stubThreats(okJson(threatReport(isoHoursAgo(25), 4, 3)));
        JsonNode updated = body(putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/cargo-value",
                Map.of("cargoValueCaps", 5000)).andExpect(status().isOk()));

        assertThat(updated.get("cargoValueCaps").asInt()).isEqualTo(5000);
        assertThat(updated.get("riskStatus").asText()).isEqualTo("STALE");
        assertThat(updated.get("riskScore").asInt()).isEqualTo(62);
        assertThat(updated.get("recommendation").asText()).isEqualTo(HIGH_RECOMMENDATION);
        assertThat(riskRow(id).get("cargo_value_caps")).isEqualTo(5000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("STALE");
        assertThat(riskRow(id).get("risk_score")).isEqualTo(62);
        assertThat(riskSnapshots(id)).isEqualTo(2);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("STALE");
        assertThat(latestSnapshot(id).getCargoFactor()).isEqualTo(20);
        assertThat(attentionCodes(org, id)).containsExactly("RISK_DATA_STALE");
    }

    @Test
    @DisplayName("INT-285 / UC-5, UC-7 (2а), FR-5, FR-7 — PUT /route при неверном теле ответа Wasteland Intel (HTML "
            + "вместо JSON): 200, маршрут и время выхода сохранены, risk_score «Н/Д», снимок NA, отметка пересчёта")
    void routeChangeWithInvalidIntelBodyMarksRiskUnavailable() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("OK");
        assertThat(riskSnapshots(id)).isEqualTo(1);

        stubThreats(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("<html>Wasteland Intel maintenance</html>"));
        JsonNode rerouted = body(putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/route",
                Map.of("routeId", TEMPLATE_PRIMM_NOVAC.toString(), "departureTime", "09:45"))
                .andExpect(status().isOk()));

        assertThat(rerouted.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(rerouted.get("riskScore").isNull()).isTrue();
        assertThat(rerouted.get("recommendation").asText()).isEqualTo(NA_RECOMMENDATION);
        assertThat(rerouted.get("departureTime").asText()).startsWith("09:45");
        assertThat(riskRow(id).get("risk_status")).isEqualTo("NA");
        assertThat(riskRow(id).get("risk_score")).isNull();
        assertThat(riskSnapshots(id)).isEqualTo(2);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("NA");
        assertThat(attentionCodes(org, id)).containsExactly("RISK_RECALCULATION_REQUIRED");
    }

    @Test
    @DisplayName("INT-286 / UC-12, UC-7 (2а), FR-7 — PUT /cargo-value при неверном теле ответа Wasteland Intel (неполный "
            + "набор участков): 200, ценность 5000 сохранена, risk_score «Н/Д», снимок NA, отметка пересчёта")
    void cargoValueChangeWithInvalidIntelBodyMarksRiskUnavailable() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("OK");
        assertThat(riskSnapshots(id)).isEqualTo(1);

        stubThreats(okJson(rawReport(isoHoursAgo(1),
                "{\"segment\":\"PRIMM-NIPTON\",\"threatLevel\":4,\"threats\":[\"LEGION\"]}")));
        JsonNode updated = body(putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/cargo-value",
                Map.of("cargoValueCaps", 5000)).andExpect(status().isOk()));

        assertThat(updated.get("cargoValueCaps").asInt()).isEqualTo(5000);
        assertThat(updated.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(updated.get("riskScore").isNull()).isTrue();
        assertThat(updated.get("recommendation").asText()).isEqualTo(NA_RECOMMENDATION);
        assertThat(riskRow(id).get("cargo_value_caps")).isEqualTo(5000);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("NA");
        assertThat(riskRow(id).get("risk_score")).isNull();
        assertThat(riskSnapshots(id)).isEqualTo(2);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("NA");
        assertThat(attentionCodes(org, id)).containsExactly("RISK_RECALCULATION_REQUIRED");
    }

    // ================================================================== п. 19: NCR — GATE с суммой и подтверждение пошлины

    @ParameterizedTest(name = "{0}")
    @MethodSource("ncrFaults")
    @DisplayName("INT-287 / UC-18, UC-24, FR-22 — отметка КПП с суммой 120 CAPS при сетевом сбое NCR (Fault.*: "
            + "CONNECTION_RESET_BY_PEER, EMPTY_RESPONSE, MALFORMED_RESPONSE_CHUNK): 200, событие сохранено без суммы, "
            + "валюты и даты тарифа (сумма молча отброшена), статус EN_ROUTE, один аудит TRIP_GATE")
    void gateWithAmountUnderNcrFaultIsSavedWithoutToll(String faultName, Fault fault) throws Exception {
        stubToll(aResponse().withFault(fault));
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);

        assertGateWithAmountSavedWithoutToll(org, id);
    }

    @Test
    @DisplayName("INT-288 / UC-18, UC-24, FR-22 — отметка КПП с суммой 120 CAPS при таймауте NCR (3 с при таймауте "
            + "2 с): 200, событие сохранено без суммы, валюты и даты тарифа (сумма молча отброшена), статус EN_ROUTE, "
            + "один аудит TRIP_GATE")
    void gateWithAmountUnderNcrTimeoutIsSavedWithoutToll() throws Exception {
        stubToll(aResponse().withFixedDelay(3000).withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody(rawToll(ROUTE_GATE, "Camp Searchlight", "120", "\"CAPS\"", isoHoursAgo(1))));
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);

        assertGateWithAmountSavedWithoutToll(org, id);
    }

    @Test
    @DisplayName("INT-289 / UC-18, UC-24, FR-22 — отметка КПП с суммой 120 CAPS при неверном теле ответа NCR (HTML "
            + "вместо JSON): 200, событие сохранено без суммы, валюты и даты тарифа (сумма молча отброшена), статус "
            + "EN_ROUTE, один аудит TRIP_GATE")
    void gateWithAmountUnderNcrInvalidBodyIsSavedWithoutToll() throws Exception {
        stubToll(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("<html>NCR terminal offline</html>"));
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);

        assertGateWithAmountSavedWithoutToll(org, id);
    }

    @Test
    @DisplayName("INT-290 / UC-18, UC-24, FR-22 — отметка КПП с суммой 120 CAPS при устаревшем тарифе NCR (25 ч): "
            + "200, событие сохранено без суммы, валюты и даты тарифа (сумма молча отброшена), статус EN_ROUTE, один "
            + "аудит TRIP_GATE")
    void gateWithAmountUnderStaleNcrTariffIsSavedWithoutToll() throws Exception {
        stubToll(okJson(rawToll(ROUTE_GATE, "Camp Searchlight", "120", "\"CAPS\"", isoHoursAgo(25))));
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);

        assertGateWithAmountSavedWithoutToll(org, id);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ncrUnavailableResponses")
    @DisplayName("INT-291 / UC-18, UC-24, FR-22 — подтверждение пошлины PUT /events/{eventId}/toll при недоступном NCR "
            + "(таймаут, неверное тело, устаревший тариф, Fault.*): 409 «Получите данные NCR и подтвердите пошлину», "
            + "отметка КПП остаётся без суммы, аудита TRIP_TOLL_CONFIRMED нет")
    void tollConfirmationWithUnavailableNcrIsRejected(String caseName, ResponseDefinitionBuilder ncrResponse)
            throws Exception {
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);
        MockHttpSession master = master(org, id);
        UUID gateId = UUID.randomUUID();
        // КПП отмечен, пока NCR недоступен: событие сохраняется без суммы.
        stubToll(aResponse().withStatus(503));
        JsonNode gate = sendEvent(master, id, gateWithAmountBody(gateId, now(), 120));
        assertThat(gate.get("gate").get("amount").isNull()).isTrue();
        assertThat(gateAmount(gateId)).isNull();

        stubToll(ncrResponse);
        Map<String, Object> confirmation = Map.of("code", ROUTE_GATE, "amount", 120, "currency", "CAPS", "receipt", "");
        putJson(master, confirmTollUrl(id, gateId), confirmation)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TOLL_NOT_CONFIRMED));

        assertThat(gateAmount(gateId)).isNull();
        assertThat(gateTariffAsOf(gateId)).isNull();
        assertThat(eventCount(id, "GATE")).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_GATE")).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_TOLL_CONFIRMED")).isZero();
        assertThat(statusOf(org, id)).isEqualTo("EN_ROUTE");
    }

    static Stream<Arguments> ncrFaults() {
        return Stream.of(
                Arguments.of("CONNECTION_RESET_BY_PEER", Fault.CONNECTION_RESET_BY_PEER),
                Arguments.of("EMPTY_RESPONSE", Fault.EMPTY_RESPONSE),
                Arguments.of("MALFORMED_RESPONSE_CHUNK", Fault.MALFORMED_RESPONSE_CHUNK));
    }

    static Stream<Arguments> ncrUnavailableResponses() {
        return Stream.of(
                Arguments.of("таймаут 3 с", aResponse().withFixedDelay(3000).withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(rawToll(ROUTE_GATE, "Camp Searchlight", "120", "\"CAPS\"", isoHoursAgo(1)))),
                Arguments.of("неверное тело (HTML)", aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("<html>NCR terminal offline</html>")),
                Arguments.of("устаревший тариф (25 ч)", okJson(rawToll(ROUTE_GATE, "Camp Searchlight", "120",
                        "\"CAPS\"", isoHoursAgo(25)))),
                Arguments.of("Fault.CONNECTION_RESET_BY_PEER", aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)),
                Arguments.of("Fault.EMPTY_RESPONSE", aResponse().withFault(Fault.EMPTY_RESPONSE)),
                Arguments.of("Fault.MALFORMED_RESPONSE_CHUNK", aResponse().withFault(Fault.MALFORMED_RESPONSE_CHUNK)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ncrFaults")
    @DisplayName("INT-293 / UC-24 (3а), UC-18, FR-22 — запрос пошлины GET /ncr/tolls/{code} при сетевом сбое NCR "
            + "(Fault.*: CONNECTION_RESET_BY_PEER, EMPTY_RESPONSE, MALFORMED_RESPONSE_CHUNK): 409 «Данные NCR о пошлине "
            + "недоступны», событий рейса не создано")
    void tollQuoteUnderNcrFaultIsRejected(String faultName, Fault fault) throws Exception {
        stubToll(aResponse().withFault(fault));
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);

        getJson(master(org, id), "/api/requests/" + id + "/ncr/tolls/" + ROUTE_GATE)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NCR_UNAVAILABLE));

        assertThat(eventCount(id, "GATE")).isZero();
        assertThat(eventCount(id, "INCIDENT")).isZero();
    }

    // ------------------------------------------------------------------ помощники

    /** Стаб Wasteland Intel с приоритетом 1 перекрывает штатный стаб из mock-integrations на время теста. */
    private static void stubThreats(ResponseDefinitionBuilder response) {
        EXTERNAL.stubFor(get(urlPathEqualTo("/threats")).atPriority(1).willReturn(response));
    }

    private static void stubToll(ResponseDefinitionBuilder response) {
        EXTERNAL.stubFor(get(urlPathEqualTo("/ncr/tolls/" + ROUTE_GATE)).atPriority(1).willReturn(response));
    }

    private static ResponseDefinitionBuilder okJson(String responseBody) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(responseBody);
    }

    /** Свежий (или устаревший — по asOf) отчёт Wasteland Intel по двум участкам «Primm → Novac». */
    private String threatReport(String asOf, int firstLevel, int secondLevel) throws Exception {
        return json.writeValueAsString(Map.of(
                "asOf", asOf,
                "segments", List.of(
                        Map.of("segment", "PRIMM-NIPTON", "threatLevel", firstLevel,
                                "threats", List.of("LEGION")),
                        Map.of("segment", "NIPTON-NOVAC", "threatLevel", secondLevel,
                                "threats", List.of("RADIATION")))));
    }

    private static String rawReport(String asOf, String... segments) {
        return "{\"asOf\":\"" + asOf + "\",\"segments\":[" + String.join(",", segments) + "]}";
    }

    /** Тело ответа NCR; amount и currency передаются JSON-литералами (число, строка в кавычках или null). */
    private static String rawToll(String gateCode, String name, String amount, String currency, String asOf) {
        return "{\"gateCode\":\"" + gateCode + "\",\"name\":\"" + name + "\",\"amount\":" + amount
                + ",\"currency\":" + currency + ",\"asOf\":" + (asOf == null ? "null" : "\"" + asOf + "\"") + "}";
    }

    /** Заявка «Primm → Novac» под диспетчером; возвращает тело ответа 201. */
    private JsonNode createPrimmNovac(TestOrg org, int cargoValueCaps) throws Exception {
        return body(postJson(org.as("DISPATCHER"), "/api/requests", Map.of(
                "origin", "Primm", "destination", "Novac",
                "departureDate", LocalDate.now().plusDays(3).toString(),
                "cargoDescription", "Ящики", "cargoValueCaps", cargoValueCaps,
                "routeId", TEMPLATE_PRIMM_NOVAC.toString(), "departureTime", "08:00"))
                .andExpect(status().isCreated()));
    }

    private static void assertIntelQueried(int times, String segments) {
        var calls = EXTERNAL.findAll(getRequestedFor(urlPathEqualTo("/threats")));
        assertThat(calls).hasSize(times);
        assertThat(calls).allSatisfy(call ->
                assertThat(call.queryParameter("segments").firstValue()).isEqualTo(segments));
    }

    private static void assertIntelQueriedAtLeastOnce(String segments) {
        var calls = EXTERNAL.findAll(getRequestedFor(urlPathEqualTo("/threats")));
        assertThat(calls).isNotEmpty();
        assertThat(calls).allSatisfy(call ->
                assertThat(call.queryParameter("segments").firstValue()).isEqualTo(segments));
    }

    /** Создание заявки при неисправном Intel: DRAFT, risk «Н/Д», снимок NA, отметка пересчёта в реестре. */
    private void assertRiskUnavailableAfterCreate(TestOrg org, JsonNode created) throws Exception {
        UUID id = UUID.fromString(created.get("id").asText());
        assertThat(created.get("status").asText()).isEqualTo("DRAFT");
        assertThat(created.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(created.get("riskScore").isNull()).isTrue();
        assertThat(created.get("recommendation").asText()).isEqualTo(NA_RECOMMENDATION);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("NA");
        assertThat(riskRow(id).get("risk_score")).isNull();
        assertThat(riskSnapshots(id)).isEqualTo(1);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("NA");
        assertThat(attentionCodes(org, id)).containsExactly("RISK_RECALCULATION_REQUIRED");
    }

    /** Пересчёт при неисправном Intel: 200, «Н/Д», новый снимок NA, прежний OK остаётся, отметка пересчёта. */
    private void assertRecalculationUnavailable(TestOrg org, UUID id, JsonNode recalculated) throws Exception {
        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(recalculated.get("riskScore").isNull()).isTrue();
        assertThat(recalculated.get("recommendation").asText()).isEqualTo(NA_RECOMMENDATION);
        assertThat(riskRow(id).get("risk_status")).isEqualTo("NA");
        assertThat(riskRow(id).get("risk_score")).isNull();
        assertThat(riskSnapshots(id)).isEqualTo(2);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("NA");
        assertThat(attentionCodes(org, id)).containsExactly("RISK_RECALCULATION_REQUIRED");
    }

    /** GATE с суммой при недоступном NCR: 200, событие без суммы/валюты/даты тарифа, один аудит, статус EN_ROUTE. */
    private void assertGateWithAmountSavedWithoutToll(TestOrg org, UUID id) throws Exception {
        MockHttpSession master = master(org, id);
        UUID gateId = UUID.randomUUID();
        JsonNode event = sendEvent(master, id, gateWithAmountBody(gateId, now(), 120));

        assertThat(event.get("kind").asText()).isEqualTo("GATE");
        JsonNode gate = event.get("gate");
        assertThat(gate.get("code").asText()).isEqualTo(ROUTE_GATE);
        assertThat(gate.get("name").asText()).isEqualTo("Camp Searchlight");
        assertThat(gate.get("amount").isNull()).as("сумма молча отброшена").isTrue();
        assertThat(gate.get("currency").isNull()).isTrue();
        assertThat(gate.get("tariffAsOf").isNull()).isTrue();
        assertThat(gate.get("receipt").asText()).isEmpty();

        assertThat(gateAmount(gateId)).isNull();
        assertThat(gateTariffAsOf(gateId)).isNull();
        assertThat(eventCount(id, "GATE")).isEqualTo(1);
        assertThat(statusOf(org, id)).isEqualTo("EN_ROUTE");
        assertThat(historyCount(id, "DELAYED")).isZero();
        assertThat(auditCount(org, "TRIP_GATE")).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_TOLL_CONFIRMED")).isZero();
    }

    /** Коды отметок внимания строки реестра для заявки (по ответу GET /api/requests/registry). */
    private List<String> attentionCodes(TestOrg org, UUID requestId) throws Exception {
        JsonNode registry = body(getJson(org.as("DISPATCHER"), "/api/requests/registry")
                .andExpect(status().isOk()));
        for (JsonNode row : registry.get("rows")) {
            if (row.get("id").asText().equals(requestId.toString())) {
                List<String> codes = new ArrayList<>();
                row.get("attention").forEach(flag -> codes.add(flag.get("code").asText()));
                return codes;
            }
        }
        throw new AssertionError("Заявка " + requestId + " не найдена в реестре");
    }
}

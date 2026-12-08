package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.karavany.audit.AuditEvent;
import com.karavany.risk.RiskAssessment;
import com.karavany.risk.RiskAssessmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-170…INT-189: адаптеры внешних систем (TestPlan 5.2.8, шаг 7).
 * Wasteland Intel (UC-7, UC-23, FR-6, FR-7): штатный ответ, таймаут, 5xx, неверный формат тела, неполный ответ,
 * данные старше 24 ч; основная операция завершается, оценка помечена «Н/Д, требует пересчёта» или «устарела»,
 * пересчёт после восстановления даёт OK. NCR Checkpoint &amp; Tax Terminal (UC-18, UC-24): штатный ответ, таймаут,
 * 5xx, непригодный ответ, устаревший тариф, чужой КПП; отметка КПП сохраняется без суммы и подтверждается позже
 * (пошлины КПП поставляются в финансовый отчёт — FR-22).
 */
class ExternalSystemsIntegrationTest extends TripIntegrationTestBase {

    /** Участки шаблона «Primm → Novac» в порядке маршрута — так их должен запросить адаптер Wasteland Intel. */
    private static final String PRIMM_NOVAC_SEGMENTS = "PRIMM-NIPTON,NIPTON-NOVAC";
    private static final String NA_RECOMMENDATION = "risk_score требует пересчёта — Wasteland Intel недоступен";
    private static final String MEDIUM_RECOMMENDATION = "Средний риск: охрана ≥4, стандартные припасы";
    private static final String HIGH_RECOMMENDATION = "Высокий риск: охрана ≥6, усиленные припасы";
    /** КПП NCR на маршруте «Primm → Novac» (контрольная точка NOVAC); пошлина в стабе по умолчанию — 120 CAPS. */
    private static final String GATE = "CAMP_SEARCHLIGHT";
    private static final String NCR_UNAVAILABLE = "Данные NCR о пошлине недоступны";

    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private RiskAssessmentRepository riskAssessments;

    // ================================================================== Wasteland Intel

    @Test
    @DisplayName("INT-170 / UC-7, UC-23, FR-6, FR-7 — штатный ответ Wasteland Intel: заявка создана (201), risk_score 52 со статусом OK "
            + "и рекомендацией, запрошены ровно участки маршрута, снимок оценки в MongoDB, реестр без отметок внимания")
    void intelRegularResponse() throws Exception {
        String asOf = isoHoursAgo(1);
        stubThreats(okJsonResponse(threatReport(asOf,
                threat("PRIMM-NIPTON", 4, "POWDER_GANGERS", "LEGION"),
                threat("NIPTON-NOVAC", 3, "RADIATION"))));
        TestOrg org = newOrganization();

        JsonNode created = createPrimmNovac(org, 1000);
        UUID id = UUID.fromString(created.get("id").asText());
        assertThat(created.get("status").asText()).isEqualTo("DRAFT");
        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");
        // threatSum = 4 + 3 = 7, base = 7 * 6 = 42, cargoFactor(1000) = 10 → 52 (средний риск).
        assertThat(created.get("riskScore").asInt()).isEqualTo(52);
        assertThat(created.get("recommendation").asText()).isEqualTo(MEDIUM_RECOMMENDATION);

        assertIntelQueried(1, PRIMM_NOVAC_SEGMENTS);
        assertStoredRisk(id, "OK", 52);

        RiskAssessment snapshot = latestSnapshot(id);
        assertThat(snapshot.getStatus()).isEqualTo("OK");
        assertThat(snapshot.getScore()).isEqualTo(52);
        assertThat(snapshot.getAsOf()).isEqualTo(asOf);
        assertThat(snapshot.getThreatSum()).isEqualTo(7);
        assertThat(snapshot.getBase()).isEqualTo(42);
        assertThat(snapshot.getCargoFactor()).isEqualTo(10);
        assertThat(snapshot.getSegments()).extracting(RiskAssessment.Segment::segment)
                .containsExactly("PRIMM-NIPTON", "NIPTON-NOVAC");
        assertThat(snapshot.getSegments().get(0).threats()).containsExactly("POWDER_GANGERS", "LEGION");
        assertThat(snapshotCount(id)).isEqualTo(1);

        getJson(org.as("DISPATCHER"), "/api/requests/" + id + "/risk").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OK")).andExpect(jsonPath("$.score").value(52))
                .andExpect(jsonPath("$.asOf").value(asOf)).andExpect(jsonPath("$.segments.length()").value(2));

        JsonNode overview = preparation(org, id);
        assertThat(overview.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(overview.get("recommendation").get("minimumGuards").asInt()).isEqualTo(4);

        JsonNode row = registryRow(org, id);
        assertThat(row.get("riskLevel").asText()).isEqualTo("MEDIUM");
        assertThat(attentionCodes(row)).isEmpty();
        assertThat(registry(org).get("summary").get("attentionTotal").asInt()).isZero();
    }

    @Test
    @DisplayName("INT-171 / UC-23, FR-6 — лишние поля ответа Wasteland Intel и угрозы по участкам вне маршрута игнорируются: "
            + "оценка OK считается только по участкам маршрута")
    void intelExtraFieldsAreIgnored() throws Exception {
        String asOf = isoHoursAgo(2);
        stubThreats(okJsonResponse("""
                {"asOf":"%s","source":"Wasteland Intel v2","confidence":0.9,"segments":[
                  {"segment":"GOODSPRINGS-PRIMM","threatLevel":9,"threats":["DEATHCLAW"],"reporter":"NCR scout"},
                  {"segment":"PRIMM-NIPTON","threatLevel":4,"threats":["LEGION"],"reporter":"NCR scout"},
                  {"segment":"NIPTON-NOVAC","threatLevel":3,"threats":["RADIATION"],"reporter":"Followers"}]}
                """.formatted(asOf)));
        TestOrg org = newOrganization();

        JsonNode created = createPrimmNovac(org, 1000);
        UUID id = UUID.fromString(created.get("id").asText());

        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(created.get("riskScore").asInt()).isEqualTo(52);
        assertStoredRisk(id, "OK", 52);
        RiskAssessment snapshot = latestSnapshot(id);
        assertThat(snapshot.getThreatSum()).isEqualTo(7);
        assertThat(snapshot.getSegments()).extracting(RiskAssessment.Segment::segment)
                .containsExactly("PRIMM-NIPTON", "NIPTON-NOVAC");
        assertIntelQueried(1, PRIMM_NOVAC_SEGMENTS);
    }

    @Test
    @DisplayName("INT-172 / UC-7 (2а), UC-23 (3а), FR-6 — таймаут Wasteland Intel (ответ через 3 с при таймауте 2 с): заявка создана (201), "
            + "risk_score «Н/Д, требует пересчёта», рекомендации нет, в реестре отметка «Требует пересчёта risk_score»")
    void intelTimeout() throws Exception {
        stubThreats(aResponse().withFixedDelay(3000).withStatus(200).withHeader("Content-Type", "application/json")
                .withBody(threatReport(isoHoursAgo(1), threat("PRIMM-NIPTON", 4, "LEGION"),
                        threat("NIPTON-NOVAC", 3, "RADIATION"))));
        TestOrg org = newOrganization();

        JsonNode created = createPrimmNovac(org, 1000);

        assertUnavailable(org, created);
        // Фильтр «только требующие внимания» показывает заявку.
        JsonNode attentionOnly = body(getJson(org.as("DISPATCHER"), "/api/requests/registry?attentionOnly=true")
                .andExpect(status().isOk()));
        List<String> ids = new ArrayList<>();
        attentionOnly.get("rows").forEach(row -> ids.add(row.get("id").asText()));
        assertThat(ids).containsExactly(created.get("id").asText());
    }

    @ParameterizedTest(name = "HTTP {0}")
    @ValueSource(ints = {500, 502, 503})
    @DisplayName("INT-173 / UC-7 (2а), UC-23 (3а), FR-6 — ответ Wasteland Intel 5xx: заявка создана (201), risk_score «Н/Д», "
            + "снимок оценки NA в MongoDB, отметка «Требует пересчёта risk_score» в реестре")
    void intelServerError(int httpStatus) throws Exception {
        stubThreats(aResponse().withStatus(httpStatus).withHeader("Content-Type", "application/json")
                .withBody("{\"error\":\"Wasteland Intel is down\"}"));
        TestOrg org = newOrganization();

        assertUnavailable(org, createPrimmNovac(org, 1000));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nonJsonThreatReports")
    @DisplayName("INT-174 / UC-7 (2а), UC-23 (4а), FR-6 — тело ответа Wasteland Intel не JSON (HTML, text/plain, обрезанный JSON, пустое тело): "
            + "заявка создана (201), risk_score «Н/Д», отметка «Требует пересчёта risk_score»")
    void intelNonJsonBody(String description, String contentType, String responseBody) throws Exception {
        stubThreats(aResponse().withStatus(200).withHeader("Content-Type", contentType).withBody(responseBody));
        TestOrg org = newOrganization();

        assertUnavailable(org, createPrimmNovac(org, 1000));
    }

    static Stream<Arguments> nonJsonThreatReports() {
        return Stream.of(
                Arguments.of("HTML с типом application/json", "application/json", "<html><body>Bad Gateway</body></html>"),
                Arguments.of("text/plain вместо JSON", "text/plain", "PRIMM-NIPTON=4;NIPTON-NOVAC=3"),
                Arguments.of("обрезанный JSON", "application/json", "{\"asOf\":\"" + isoHoursAgo(1) + "\",\"segments\":["),
                Arguments.of("пустое тело", "application/json", ""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedThreatReports")
    @DisplayName("INT-175 / UC-7 (2а), UC-23 (4а), FR-6 — JSON-ответ Wasteland Intel без обязательных полей или с недопустимыми значениями: "
            + "заявка создана (201), risk_score «Н/Д», отметка «Требует пересчёта risk_score»")
    void intelMalformedReport(String description, String responseBody) throws Exception {
        stubThreats(okJsonResponse(responseBody));
        TestOrg org = newOrganization();

        assertUnavailable(org, createPrimmNovac(org, 1000));
    }

    static Stream<Arguments> malformedThreatReports() {
        String fresh = isoHoursAgo(1);
        String primm = "{\"segment\":\"PRIMM-NIPTON\",\"threatLevel\":4,\"threats\":[\"LEGION\"]}";
        String nipton = "{\"segment\":\"NIPTON-NOVAC\",\"threatLevel\":3,\"threats\":[\"RADIATION\"]}";
        return Stream.of(
                Arguments.of("нет даты актуальности asOf", "{\"segments\":[" + primm + "," + nipton + "]}"),
                Arguments.of("asOf не является датой", rawReport("yesterday evening", primm, nipton)),
                Arguments.of("нет списка участков", "{\"asOf\":\"" + fresh + "\"}"),
                Arguments.of("участок без кода", rawReport(fresh, "{\"threatLevel\":4,\"threats\":[\"LEGION\"]}", nipton)),
                Arguments.of("отрицательный уровень угрозы",
                        rawReport(fresh, "{\"segment\":\"PRIMM-NIPTON\",\"threatLevel\":-1,\"threats\":[\"LEGION\"]}", nipton)),
                Arguments.of("уровень угрозы не число",
                        rawReport(fresh, "{\"segment\":\"PRIMM-NIPTON\",\"threatLevel\":\"high\",\"threats\":[\"LEGION\"]}", nipton)),
                Arguments.of("нет уровня угрозы",
                        rawReport(fresh, "{\"segment\":\"PRIMM-NIPTON\",\"threats\":[\"LEGION\"]}", nipton)),
                Arguments.of("нет списка угроз участка", rawReport(fresh, "{\"segment\":\"PRIMM-NIPTON\",\"threatLevel\":4}", nipton)),
                Arguments.of("пустая метка угрозы",
                        rawReport(fresh, "{\"segment\":\"PRIMM-NIPTON\",\"threatLevel\":4,\"threats\":[\" \"]}", nipton)),
                Arguments.of("участок повторяется", rawReport(fresh, primm, primm, nipton)),
                Arguments.of("пустой объект", "{}"),
                Arguments.of("массив вместо объекта", "[" + primm + "," + nipton + "]"));
    }

    @Test
    @DisplayName("INT-176 / UC-7 (2а), UC-23 (4а), FR-6 — частичный ответ Wasteland Intel (нет участка NIPTON-NOVAC): заявка создана (201), "
            + "risk_score «Н/Д», оценка по неполным данным не сохраняется")
    void intelPartialReport() throws Exception {
        stubThreats(okJsonResponse(threatReport(isoHoursAgo(1), threat("PRIMM-NIPTON", 4, "LEGION"))));
        TestOrg org = newOrganization();

        JsonNode created = createPrimmNovac(org, 1000);

        assertUnavailable(org, created);
        assertThat(latestSnapshot(UUID.fromString(created.get("id").asText())).getThreatSum()).isZero();
    }

    @Test
    @DisplayName("INT-177 / UC-7 (2б), UC-23 (4б), UC-3 (5б), FR-7 — данные Wasteland Intel старше 24 ч: заявка создана (201), risk_score "
            + "рассчитан со статусом STALE и рекомендацией, в реестре отметка «risk_score по устаревшим данным»")
    void intelStaleData() throws Exception {
        String asOf = isoHoursAgo(25);
        stubThreats(okJsonResponse(threatReport(asOf, threat("PRIMM-NIPTON", 4, "LEGION"),
                threat("NIPTON-NOVAC", 3, "RADIATION"))));
        TestOrg org = newOrganization();

        JsonNode created = createPrimmNovac(org, 1000);
        UUID id = UUID.fromString(created.get("id").asText());

        assertThat(created.get("riskStatus").asText()).isEqualTo("STALE");
        assertThat(created.get("riskScore").asInt()).isEqualTo(52);
        assertThat(created.get("recommendation").asText()).isEqualTo(MEDIUM_RECOMMENDATION);
        assertStoredRisk(id, "STALE", 52);
        RiskAssessment snapshot = latestSnapshot(id);
        assertThat(snapshot.getStatus()).isEqualTo("STALE");
        assertThat(snapshot.getAsOf()).isEqualTo(asOf);
        assertThat(snapshot.getScore()).isEqualTo(52);

        JsonNode overview = preparation(org, id);
        assertThat(overview.get("riskStatus").asText()).isEqualTo("STALE");
        assertThat(overview.get("recommendation").get("minimumGuards").asInt()).isEqualTo(4);

        JsonNode row = registryRow(org, id);
        assertThat(row.get("riskLevel").asText()).isEqualTo("MEDIUM");
        assertThat(attentionCodes(row)).containsExactly("RISK_DATA_STALE");
        assertThat(row.get("attention").get(0).get("label").asText()).isEqualTo("risk_score по устаревшим данным");
        assertThat(registry(org).get("summary").get("byAttention").get("RISK_DATA_STALE").asInt()).isEqualTo(1);
        assertIntelQueried(1, PRIMM_NOVAC_SEGMENTS);
    }

    @Test
    @DisplayName("INT-178 / UC-7, UC-23 (4б), FR-7 — граница порога свежести: данные Wasteland Intel давностью 23 ч считаются актуальными "
            + "(OK, без отметки устаревания)")
    void intelDataWithinThreshold() throws Exception {
        stubThreats(okJsonResponse(threatReport(isoHoursAgo(23), threat("PRIMM-NIPTON", 4, "LEGION"),
                threat("NIPTON-NOVAC", 3, "RADIATION"))));
        TestOrg org = newOrganization();

        JsonNode created = createPrimmNovac(org, 1000);
        UUID id = UUID.fromString(created.get("id").asText());

        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");
        assertStoredRisk(id, "OK", 52);
        assertThat(attentionCodes(registryRow(org, id))).isEmpty();
    }

    @Test
    @DisplayName("INT-179 / UC-7 (2а), UC-3 (5а), FR-7 — после восстановления Wasteland Intel POST /risk-score пересчитывает «Н/Д» в OK (200): "
            + "заявка и снимок в MongoDB обновлены, отметка «Требует пересчёта» снята")
    void intelRecoveryRecalculatesUnavailableRisk() throws Exception {
        StubMapping outage = stubThreats(aResponse().withStatus(503));
        TestOrg org = newOrganization();
        JsonNode created = createPrimmNovac(org, 1000);
        UUID id = UUID.fromString(created.get("id").asText());
        assertThat(created.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(attentionCodes(registryRow(org, id))).containsExactly("RISK_RECALCULATION_REQUIRED");

        // Действует стаб из mock-integrations/mappings/threats.json: PRIMM-NIPTON = 4, NIPTON-NOVAC = 3.
        EXTERNAL.removeStub(outage);
        JsonNode recalculated = body(recalculate(org, id).andExpect(status().isOk()));

        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(52);
        assertThat(recalculated.get("recommendation").asText()).isEqualTo(MEDIUM_RECOMMENDATION);
        assertStoredRisk(id, "OK", 52);
        assertThat(snapshotCount(id)).isEqualTo(2);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("OK");
        getJson(org.as("DISPATCHER"), "/api/requests/" + id + "/risk").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OK")).andExpect(jsonPath("$.score").value(52));

        assertThat(attentionCodes(registryRow(org, id))).isEmpty();
        JsonNode summary = registry(org).get("summary");
        assertThat(summary.get("byAttention").get("RISK_RECALCULATION_REQUIRED").asInt()).isZero();
        assertThat(summary.get("attentionTotal").asInt()).isZero();
        assertIntelQueried(2, PRIMM_NOVAC_SEGMENTS);
    }

    @Test
    @DisplayName("INT-180 / UC-7 (2б), FR-7 — после появления свежих данных Wasteland Intel POST /risk-score переводит оценку STALE в OK (200), "
            + "отметка «risk_score по устаревшим данным» снята")
    void intelRecoveryRefreshesStaleRisk() throws Exception {
        StubMapping stale = stubThreats(okJsonResponse(threatReport(isoHoursAgo(30), threat("PRIMM-NIPTON", 4, "LEGION"),
                threat("NIPTON-NOVAC", 3, "RADIATION"))));
        TestOrg org = newOrganization();
        JsonNode created = createPrimmNovac(org, 1000);
        UUID id = UUID.fromString(created.get("id").asText());
        assertThat(created.get("riskStatus").asText()).isEqualTo("STALE");
        assertThat(attentionCodes(registryRow(org, id))).containsExactly("RISK_DATA_STALE");

        EXTERNAL.removeStub(stale);
        String freshAsOf = isoHoursAgo(1);
        stubThreats(okJsonResponse(threatReport(freshAsOf, threat("PRIMM-NIPTON", 4, "LEGION"),
                threat("NIPTON-NOVAC", 3, "RADIATION"))));
        JsonNode recalculated = body(recalculate(org, id).andExpect(status().isOk()));

        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(52);
        assertStoredRisk(id, "OK", 52);
        assertThat(latestSnapshot(id).getAsOf()).isEqualTo(freshAsOf);
        assertThat(snapshotCount(id)).isEqualTo(2);
        assertThat(attentionCodes(registryRow(org, id))).isEmpty();
    }

    @Test
    @DisplayName("INT-181 / UC-7 (2а), FR-7 — пересчёт POST /risk-score при отказе Wasteland Intel (500) отвечает 200 и переводит прежнюю "
            + "оценку OK в «Н/Д, требует пересчёта»; прежний снимок в MongoDB сохраняется в истории")
    void intelOutageOnRecalculationMarksRiskUnavailable() throws Exception {
        TestOrg org = newOrganization();
        JsonNode created = createPrimmNovac(org, 1000);
        UUID id = UUID.fromString(created.get("id").asText());
        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");

        stubThreats(aResponse().withStatus(500).withBody("Internal Server Error"));
        JsonNode recalculated = body(recalculate(org, id).andExpect(status().isOk()));

        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(recalculated.get("riskScore").isNull()).isTrue();
        assertThat(recalculated.get("recommendation").asText()).isEqualTo(NA_RECOMMENDATION);
        assertStoredRisk(id, "NA", null);
        assertThat(snapshotCount(id)).isEqualTo(2);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("NA");
        assertThat(mongo.count(Query.query(Criteria.where("requestId").is(id).and("status").is("OK")), RiskAssessment.class))
                .isEqualTo(1);
        assertThat(attentionCodes(registryRow(org, id))).containsExactly("RISK_RECALCULATION_REQUIRED");
        assertIntelQueried(2, PRIMM_NOVAC_SEGMENTS);
    }

    @Test
    @DisplayName("INT-182 / UC-5, UC-12, UC-7 (2а), FR-7 — смена маршрута PUT /route и ценности груза PUT /cargo-value при недоступном "
            + "Wasteland Intel: оба 200, изменения сохранены, risk_score «Н/Д»; после восстановления пересчёт учитывает новую "
            + "ценность (62, высокий риск)")
    void requestChangesDuringIntelOutage() throws Exception {
        TestOrg org = newOrganization();
        UUID id = UUID.fromString(createPrimmNovac(org, 1000).get("id").asText());

        StubMapping outage = stubThreats(aResponse().withStatus(503));
        // Повторный выбор шаблона с новым временем отправки: маршрут сохраняется, risk_score пересчитывается в «Н/Д».
        JsonNode rerouted = body(putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/route",
                Map.of("routeId", TEMPLATE_PRIMM_NOVAC.toString(), "departureTime", "09:30")).andExpect(status().isOk()));
        assertThat(rerouted.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(rerouted.get("riskScore").isNull()).isTrue();
        assertThat(rerouted.get("recommendation").asText()).isEqualTo(NA_RECOMMENDATION);
        assertThat(LocalTime.parse(rerouted.get("departureTime").asText())).isEqualTo(LocalTime.of(9, 30));
        assertThat(jdbc.queryForObject("select departure_time from caravan_request where id = ?", LocalTime.class, id))
                .isEqualTo(LocalTime.of(9, 30));
        assertThat(jdbc.queryForObject("select route_id from caravan_request where id = ?", UUID.class, id))
                .isEqualTo(TEMPLATE_PRIMM_NOVAC);
        assertStoredRisk(id, "NA", null);
        assertThat(latestSnapshot(id).getStatus()).isEqualTo("NA");

        JsonNode updated = body(putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/cargo-value",
                Map.of("cargoValueCaps", 5000)).andExpect(status().isOk()));

        assertThat(updated.get("cargoValueCaps").asInt()).isEqualTo(5000);
        assertThat(updated.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(jdbc.queryForObject("select cargo_value_caps from caravan_request where id = ?", Integer.class, id))
                .isEqualTo(5000);
        assertStoredRisk(id, "NA", null);
        assertThat(attentionCodes(registryRow(org, id))).containsExactly("RISK_RECALCULATION_REQUIRED");

        EXTERNAL.removeStub(outage);
        JsonNode recalculated = body(recalculate(org, id).andExpect(status().isOk()));
        // base 42 + cargoFactor(5000) 20 = 62.
        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(62);
        assertThat(recalculated.get("recommendation").asText()).isEqualTo(HIGH_RECOMMENDATION);
        assertStoredRisk(id, "OK", 62);
        assertThat(latestSnapshot(id).getCargoFactor()).isEqualTo(20);
        // Снимки: создание, смена маршрута, смена ценности, пересчёт.
        assertThat(snapshotCount(id)).isEqualTo(4);
        assertIntelQueried(4, PRIMM_NOVAC_SEGMENTS);
        JsonNode row = registryRow(org, id);
        assertThat(row.get("riskLevel").asText()).isEqualTo("HIGH");
        assertThat(attentionCodes(row)).isEmpty();
    }

    @Test
    @DisplayName("INT-183 / UC-7, UC-23, FR-6, FR-7 — для маршрута из четырёх участков Wasteland Intel запрашивается параметр segments "
            + "со всеми участками в порядке маршрута; оценка по стабу из mock-integrations (60, высокий риск)")
    void intelRequestedWithAllRouteSegments() throws Exception {
        TestOrg org = newOrganization();
        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", Map.of("origin", "Goodsprings",
                "destination", "New Vegas", "departureDate", LocalDate.now().plusDays(3).toString(),
                "cargoDescription", "Медикаменты", "cargoValueCaps", 0, "routeId", TEMPLATE_GOODSPRINGS_NEW_VEGAS,
                "departureTime", "08:00")).andExpect(status().isCreated()));
        UUID id = UUID.fromString(created.get("id").asText());

        assertIntelQueried(1, "GOODSPRINGS-PRIMM,PRIMM-NIPTON,NIPTON-NOVAC,NOVAC-NEW_VEGAS");
        // Стаб по умолчанию: 2 + 4 + 3 + 1 = 10, base = 60, cargoFactor(0) = 0.
        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(created.get("riskScore").asInt()).isEqualTo(60);
        assertThat(created.get("recommendation").asText()).isEqualTo(HIGH_RECOMMENDATION);
        assertStoredRisk(id, "OK", 60);
        RiskAssessment snapshot = latestSnapshot(id);
        assertThat(snapshot.getSegments()).extracting(RiskAssessment.Segment::segment)
                .containsExactly("GOODSPRINGS-PRIMM", "PRIMM-NIPTON", "NIPTON-NOVAC", "NOVAC-NEW_VEGAS");
        assertThat(snapshot.getSegments()).extracting(RiskAssessment.Segment::threatLevel).containsExactly(2, 4, 3, 1);
        assertThat(snapshot.getCargoFactor()).isZero();
    }

    // ================================================================== NCR Checkpoint & Tax Terminal

    @Test
    @DisplayName("INT-184 / UC-18, UC-24, FR-22 — штатный ответ NCR: GET /ncr/tolls/{code} отдаёт КПП, пошлину 120 CAPS и дату тарифа (200); "
            + "отметка КПП с этой пошлиной сохраняется с суммой и датой тарифа")
    void ncrRegularResponse() throws Exception {
        TestOrg org = newOrganization();
        UUID id = enRouteRequest(org);

        JsonNode toll = body(getJson(master(org, id), tollUrl(id, GATE)).andExpect(status().isOk()));
        assertThat(toll.get("gateCode").asText()).isEqualTo(GATE);
        assertThat(toll.get("name").asText()).isEqualTo("Camp Searchlight");
        assertThat(toll.get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(toll.get("currency").asText()).isEqualTo("CAPS");
        assertThat(toll.get("asOf").asText()).isNotBlank();

        UUID eventId = UUID.randomUUID();
        JsonNode event = body(postJson(master(org, id), "/api/requests/" + id + "/events",
                gateEvent(eventId, 120)).andExpect(status().isOk()));
        assertThat(event.get("kind").asText()).isEqualTo("GATE");
        assertThat(event.get("gate").get("code").asText()).isEqualTo(GATE);
        assertThat(event.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(event.get("gate").get("currency").asText()).isEqualTo("CAPS");
        assertThat(event.get("gate").get("tariffAsOf").isNull()).isFalse();

        assertThat(storedGateAmount(eventId)).isEqualByComparingTo("120");
        assertThat(jdbc.queryForObject("select document->'gate'->>'currency' from trip_field_event where event_id = ?",
                String.class, eventId)).isEqualTo("CAPS");
        // Терминал опрошен при запросе пошлины и повторно при сохранении отметки с суммой.
        assertThat(ncrCalls(GATE)).hasSize(2);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ncrOutages")
    @DisplayName("INT-185 / UC-24 (3а), UC-18 (2а), FR-22 — NCR недоступен (таймаут 3 с при таймауте 2 с, 4xx, 5xx): GET /ncr/tolls/{code} → 409 "
            + "«Данные NCR о пошлине недоступны», событий рейса не создано")
    void ncrUnavailable(String description, ResponseDefinitionBuilder response) throws Exception {
        stubToll(GATE, response);
        TestOrg org = newOrganization();
        UUID id = teamRequest(org);

        getJson(master(org, id), tollUrl(id, GATE)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NCR_UNAVAILABLE));

        assertThat(ncrCalls(GATE)).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from trip_field_event where request_id = ?", Integer.class, id))
                .isZero();
    }

    static Stream<Arguments> ncrOutages() {
        return Stream.of(
                Arguments.of("таймаут", aResponse().withFixedDelay(3000).withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(rawToll(GATE, "Camp Searchlight", "120", "\"CAPS\"", isoHoursAgo(1)))),
                Arguments.of("HTTP 404", aResponse().withStatus(404).withBody("Unknown gate")),
                Arguments.of("HTTP 500", aResponse().withStatus(500).withBody("Internal Server Error")),
                Arguments.of("HTTP 503", aResponse().withStatus(503)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidTolls")
    @DisplayName("INT-186 / UC-24 (4а), UC-18 (2а), FR-22 — ответ NCR непригоден (не JSON, пустое тело, отрицательная/нечисловая/дробная "
            + "сумма, неверная или пустая валюта, нет названия или даты, сведения о чужом КПП): GET /ncr/tolls/{code} → 409, сведения не приняты")
    void ncrInvalidResponse(String description, String contentType, String responseBody) throws Exception {
        stubToll(GATE, aResponse().withStatus(200).withHeader("Content-Type", contentType).withBody(responseBody));
        TestOrg org = newOrganization();
        UUID id = teamRequest(org);

        getJson(master(org, id), tollUrl(id, GATE)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NCR_UNAVAILABLE));

        assertThat(ncrCalls(GATE)).hasSize(1);
    }

    static Stream<Arguments> invalidTolls() {
        String fresh = isoHoursAgo(1);
        String json = "application/json";
        return Stream.of(
                Arguments.of("HTML вместо JSON", json, "<html>NCR terminal offline</html>"),
                Arguments.of("text/plain вместо JSON", "text/plain", "CAMP_SEARCHLIGHT 120 CAPS"),
                Arguments.of("обрезанный JSON", json, "{\"gateCode\":\"CAMP_SEARCHLIGHT\",\"amount\":12"),
                Arguments.of("пустое тело", json, ""),
                Arguments.of("отрицательная сумма", json, rawToll(GATE, "Camp Searchlight", "-120", "\"CAPS\"", fresh)),
                Arguments.of("нечисловая сумма", json, rawToll(GATE, "Camp Searchlight", "\"one hundred\"", "\"CAPS\"", fresh)),
                Arguments.of("сумма с тремя знаками после запятой", json,
                        rawToll(GATE, "Camp Searchlight", "120.005", "\"CAPS\"", fresh)),
                Arguments.of("нет суммы", json, rawToll(GATE, "Camp Searchlight", "null", "\"CAPS\"", fresh)),
                Arguments.of("валюта в нижнем регистре", json, rawToll(GATE, "Camp Searchlight", "120", "\"caps\"", fresh)),
                Arguments.of("валюта с недопустимыми символами", json, rawToll(GATE, "Camp Searchlight", "120", "\"C$\"", fresh)),
                Arguments.of("нет валюты", json, rawToll(GATE, "Camp Searchlight", "120", "null", fresh)),
                Arguments.of("пустое название КПП", json, rawToll(GATE, " ", "120", "\"CAPS\"", fresh)),
                Arguments.of("сведения о чужом КПП", json, rawToll("HOOVER_DAM", "Hoover Dam", "240", "\"CAPS\"", fresh)),
                Arguments.of("нет даты актуальности тарифа", json, rawToll(GATE, "Camp Searchlight", "120", "\"CAPS\"", null)));
    }

    @Test
    @DisplayName("INT-187 / UC-24 (4а), UC-18, FR-22 — тариф NCR старше 24 ч не принимается (409); тариф давностью 23 ч принимается (200)")
    void ncrStaleTariff() throws Exception {
        TestOrg org = newOrganization();
        UUID id = teamRequest(org);

        StubMapping stale = stubToll(GATE, okJsonResponse(rawToll(GATE, "Camp Searchlight", "120", "\"CAPS\"",
                isoHoursAgo(25))));
        getJson(master(org, id), tollUrl(id, GATE)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NCR_UNAVAILABLE));

        EXTERNAL.removeStub(stale);
        String asOf = isoHoursAgo(23);
        stubToll(GATE, okJsonResponse(rawToll(GATE, "Camp Searchlight", "120", "\"CAPS\"", asOf)));
        JsonNode toll = body(getJson(master(org, id), tollUrl(id, GATE)).andExpect(status().isOk()));
        assertThat(toll.get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(OffsetDateTime.parse(toll.get("asOf").asText()).toInstant())
                .isEqualTo(OffsetDateTime.parse(asOf).toInstant());
        assertThat(ncrCalls(GATE)).hasSize(2);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"HOOVER_DAM", "UNKNOWN_GATE"})
    @DisplayName("INT-188 / UC-24 (4а), UC-18, FR-22 — запрос пошлины по КПП, которого нет на маршруте рейса: 400 «КПП не принадлежит маршруту "
            + "рейса», терминал NCR не опрашивается")
    void ncrGateOutsideRoute(String gateCode) throws Exception {
        TestOrg org = newOrganization();
        UUID id = teamRequest(org);

        getJson(master(org, id), tollUrl(id, gateCode)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("КПП не принадлежит маршруту рейса"));

        assertThat(EXTERNAL.findAll(getRequestedFor(urlPathMatching("/ncr/tolls/.*")))).isEmpty();
    }

    @Test
    @DisplayName("INT-189 / UC-18 (2а), UC-24 (3а), FR-22 — при недоступном NCR отметка КПП сохраняется без суммы (200), подтверждение пошлины "
            + "до восстановления → 409; после восстановления PUT /events/{eventId}/toll фиксирует 120 CAPS, повтор не меняет запись")
    void gatePassageSavedWithoutTollAndConfirmedAfterRecovery() throws Exception {
        TestOrg org = newOrganization();
        UUID id = enRouteRequest(org);
        StubMapping outage = stubToll(GATE, aResponse().withStatus(503));

        getJson(master(org, id), tollUrl(id, GATE)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NCR_UNAVAILABLE));

        // Мастер вводит сумму, но без данных NCR она не учитывается как установленная пошлина.
        UUID eventId = UUID.randomUUID();
        JsonNode event = body(postJson(master(org, id), "/api/requests/" + id + "/events", gateEvent(eventId, 120))
                .andExpect(status().isOk()));
        JsonNode gate = event.get("gate");
        assertThat(gate.get("code").asText()).isEqualTo(GATE);
        assertThat(gate.get("name").asText()).isEqualTo("Camp Searchlight");
        assertThat(gate.get("amount").isNull()).isTrue();
        assertThat(gate.get("currency").isNull()).isTrue();
        assertThat(gate.get("tariffAsOf").isNull()).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from trip_field_event where request_id = ? and kind = 'GATE'",
                Integer.class, id)).isEqualTo(1);
        assertThat(storedGateAmount(eventId)).isNull();
        assertThat(statusOf(org, id)).isEqualTo("EN_ROUTE");

        String confirmUrl = "/api/requests/" + id + "/events/" + eventId + "/toll";
        Map<String, Object> confirmation = Map.of("code", GATE, "amount", 120, "currency", "CAPS", "receipt", "");
        putJson(master(org, id), confirmUrl, confirmation).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Получите данные NCR и подтвердите пошлину"));
        assertThat(storedGateAmount(eventId)).isNull();

        EXTERNAL.removeStub(outage);
        JsonNode confirmed = body(putJson(master(org, id), confirmUrl, confirmation).andExpect(status().isOk()));
        assertThat(confirmed.get("eventId").asText()).isEqualTo(eventId.toString());
        assertThat(confirmed.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(confirmed.get("gate").get("currency").asText()).isEqualTo("CAPS");
        assertThat(confirmed.get("gate").get("tariffAsOf").isNull()).isFalse();
        assertThat(storedGateAmount(eventId)).isEqualByComparingTo("120");
        int callsAfterConfirmation = ncrCalls(GATE).size();

        // Повторное подтверждение возвращает ту же запись и не обращается к NCR.
        JsonNode repeated = body(putJson(master(org, id), confirmUrl, confirmation).andExpect(status().isOk()));
        assertThat(repeated.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(ncrCalls(GATE)).hasSize(callsAfterConfirmation);
        assertThat(jdbc.queryForObject("select count(*) from trip_field_event where request_id = ? and kind = 'GATE'",
                Integer.class, id)).isEqualTo(1);
        assertThat(mongo.count(Query.query(Criteria.where("organizationId").is(org.id())
                .and("type").is("TRIP_TOLL_CONFIRMED")), AuditEvent.class)).isEqualTo(1);
        assertThat(mongo.count(Query.query(Criteria.where("organizationId").is(org.id())
                .and("type").is("TRIP_GATE")), AuditEvent.class)).isEqualTo(1);
    }

    // ================================================================== помощники

    private static String isoHoursAgo(long hours) {
        return OffsetDateTime.now(ZoneOffset.UTC).minusHours(hours).truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private static StubMapping stubThreats(ResponseDefinitionBuilder response) {
        return EXTERNAL.stubFor(get(urlPathEqualTo("/threats")).atPriority(1).willReturn(response));
    }

    private static StubMapping stubToll(String gateCode, ResponseDefinitionBuilder response) {
        return EXTERNAL.stubFor(get(urlPathEqualTo("/ncr/tolls/" + gateCode)).atPriority(1).willReturn(response));
    }

    private static ResponseDefinitionBuilder okJsonResponse(String responseBody) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(responseBody);
    }

    private static Map<String, Object> threat(String segment, int level, String... threats) {
        return Map.of("segment", segment, "threatLevel", level, "threats", List.of(threats));
    }

    @SafeVarargs
    private String threatReport(String asOf, Map<String, Object>... segments) throws Exception {
        return json.writeValueAsString(Map.of("asOf", asOf, "segments", List.of(segments)));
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
        return body(postJson(org.as("DISPATCHER"), "/api/requests", Map.of("origin", "Primm", "destination", "Novac",
                "departureDate", LocalDate.now().plusDays(3).toString(), "cargoDescription", "Ящики",
                "cargoValueCaps", cargoValueCaps, "routeId", TEMPLATE_PRIMM_NOVAC, "departureTime", "08:00"))
                .andExpect(status().isCreated()));
    }

    private ResultActions recalculate(TestOrg org, UUID requestId) throws Exception {
        return mvc.perform(post("/api/requests/" + requestId + "/risk-score").session(org.as("DISPATCHER")));
    }

    /** Заявка «Primm → Novac» с назначенной командой: караван-мастер вправе запрашивать данные NCR. */
    private UUID teamRequest(TestOrg org) throws Exception {
        UUID id = newRequest(org, 1000);
        prepareTeam(org, id);
        return id;
    }

    /** Заявка «Primm → Novac» в статусе EN_ROUTE. */
    private UUID enRouteRequest(TestOrg org) throws Exception {
        UUID id = readyRequest(org);
        depart(org, id);
        return id;
    }

    private static String tollUrl(UUID requestId, String gateCode) {
        return "/api/requests/" + requestId + "/ncr/tolls/" + gateCode;
    }

    private static Map<String, Object> gateEvent(UUID eventId, int amount) {
        return eventBody(eventId, "GATE", now(), Map.of("gate",
                Map.of("code", GATE, "amount", amount, "currency", "CAPS", "receipt", "")));
    }

    private BigDecimal storedGateAmount(UUID eventId) {
        return jdbc.queryForObject("select cast(document->'gate'->>'amount' as numeric) from trip_field_event "
                + "where event_id = ?", BigDecimal.class, eventId);
    }

    private static List<LoggedRequest> ncrCalls(String gateCode) {
        return EXTERNAL.findAll(getRequestedFor(urlPathEqualTo("/ncr/tolls/" + gateCode)));
    }

    private static void assertIntelQueried(int times, String segments) {
        List<LoggedRequest> calls = EXTERNAL.findAll(getRequestedFor(urlPathEqualTo("/threats")));
        assertThat(calls).hasSize(times);
        assertThat(calls).allSatisfy(call ->
                assertThat(call.queryParameter("segments").firstValue()).isEqualTo(segments));
    }

    private void assertStoredRisk(UUID requestId, String riskStatus, Integer riskScore) {
        Map<String, Object> stored = jdbc.queryForMap(
                "select risk_status, risk_score from caravan_request where id = ?", requestId);
        assertThat(stored.get("risk_status")).isEqualTo(riskStatus);
        assertThat(stored.get("risk_score")).isEqualTo(riskScore);
    }

    private RiskAssessment latestSnapshot(UUID requestId) {
        return riskAssessments.findFirstByRequestIdOrderByComputedAtDesc(requestId)
                .orElseThrow(() -> new AssertionError("Нет снимка оценки риска для заявки " + requestId));
    }

    private long snapshotCount(UUID requestId) {
        return mongo.count(Query.query(Criteria.where("requestId").is(requestId)), RiskAssessment.class);
    }

    private JsonNode registry(TestOrg org) throws Exception {
        return body(getJson(org.as("DISPATCHER"), "/api/requests/registry").andExpect(status().isOk()));
    }

    private JsonNode registryRow(TestOrg org, UUID requestId) throws Exception {
        for (JsonNode row : registry(org).get("rows")) {
            if (row.get("id").asText().equals(requestId.toString())) {
                return row;
            }
        }
        throw new AssertionError("Заявка " + requestId + " не найдена в реестре");
    }

    private static List<String> attentionCodes(JsonNode row) {
        List<String> codes = new ArrayList<>();
        row.get("attention").forEach(flag -> codes.add(flag.get("code").asText()));
        return codes;
    }

    /**
     * Ожидания UC-7 (2а): заявка создана в DRAFT, risk_score «Н/Д, требует пересчёта» в ответе, PostgreSQL и снимке MongoDB,
     * достоверной рекомендации нет, в реестре — отметка «Требует пересчёта risk_score»; Intel опрошен один раз по участкам маршрута.
     */
    private void assertUnavailable(TestOrg org, JsonNode created) throws Exception {
        UUID id = UUID.fromString(created.get("id").asText());
        assertThat(created.get("status").asText()).isEqualTo("DRAFT");
        assertThat(created.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(created.get("riskScore").isNull()).isTrue();
        assertThat(created.get("recommendation").asText()).isEqualTo(NA_RECOMMENDATION);
        assertThat(created.get("etaHours").isNull()).as("ETA рассчитывается независимо от Wasteland Intel").isFalse();

        assertStoredRisk(id, "NA", null);
        RiskAssessment snapshot = latestSnapshot(id);
        assertThat(snapshot.getStatus()).isEqualTo("NA");
        assertThat(snapshot.getScore()).isNull();
        assertThat(snapshot.getAsOf()).isNull();
        assertThat(snapshot.getSegments()).isNullOrEmpty();
        assertThat(snapshotCount(id)).isEqualTo(1);

        JsonNode overview = preparation(org, id);
        assertThat(overview.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(overview.get("recommendation").isNull()).as("достоверная рекомендация не формируется").isTrue();

        JsonNode row = registryRow(org, id);
        assertThat(row.get("riskLevel").asText()).isEqualTo("UNKNOWN");
        assertThat(attentionCodes(row)).containsExactly("RISK_RECALCULATION_REQUIRED");
        assertThat(row.get("attention").get(0).get("label").asText()).isEqualTo("Требует пересчёта risk_score");
        assertThat(registry(org).get("summary").get("byAttention").get("RISK_RECALCULATION_REQUIRED").asInt())
                .isEqualTo(1);

        assertIntelQueried(1, PRIMM_NOVAC_SEGMENTS);
    }
}

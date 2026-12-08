package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.karavany.audit.AuditEvent;
import com.karavany.risk.RiskAssessment;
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
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-60…INT-99: жизненный цикл заявки (UC-1…UC-7, FR-1…FR-9) — создание по шаблону и ручному маршруту,
 * карточка, смена маршрута и ценности груза, расчёт и сброс risk_score (Wasteland Intel — WireMock),
 * статусная модель и история, реестр рейсов, справочники маршрутов и контрольных точек.
 * Каждый тест создаёт свою организацию; состояние проверяется в PostgreSQL (jdbc) и MongoDB (MongoTemplate).
 */
class RequestLifecycleIntegrationTest extends IntegrationTestBase {

    private static final String CARGO_ERROR = "Ценность груза должна быть целым числом от 0 до 2 147 483 647 крышек";
    private static final String MEDIUM_ADVICE = "Средний риск: охрана ≥4, стандартные припасы";
    private static final String HIGH_ADVICE = "Высокий риск: охрана ≥6, усиленные припасы";
    private static final String CRITICAL_ADVICE = "Критический риск: охрана ≥8, медик обязателен, удвоенные припасы";
    private static final String NA_ADVICE = "risk_score требует пересчёта — Wasteland Intel недоступен";
    private static final String NOT_PREPARATION = "Рейс больше не находится на этапе подготовки";
    private static final String SUPERUSER_NEEDS_ORG = "Суперпользователь должен указать организацию";
    private static final String FOREIGN_ORG = "Нет доступа к данным чужой организации";
    private static final String ENDPOINTS_MISMATCH = "Первая и последняя контрольные точки должны совпадать с пунктами заявки";
    private static final String SEARCH_ONLY_IN_ARCHIVE = "Поисковый запрос до 200 символов доступен в архиве рейсов";

    /** asOf стандартной заглушки mock-integrations/mappings/threats.json (в будущем — данные актуальны). */
    private static final String FRESH_AS_OF = "2287-10-21T08:00:00+00:00";
    /** Дата актуальности заведомо старше 24 часов. */
    private static final String STALE_AS_OF = "2020-01-01T00:00:00+00:00";
    private static final String SEG_PRIMM_NIPTON =
            "{\"segment\":\"PRIMM-NIPTON\",\"threatLevel\":4,\"threats\":[\"POWDER_GANGERS\",\"LEGION\"]}";
    private static final String SEG_NIPTON_NOVAC =
            "{\"segment\":\"NIPTON-NOVAC\",\"threatLevel\":3,\"threats\":[\"RADIATION\",\"DEATHCLAW\"]}";

    @Autowired
    private MongoTemplate mongo;

    // ================================================================== справочники (UC-5)

    @Test
    @DisplayName("INT-60 / UC-5, FR-1 — справочники контрольных точек и шаблонов маршрутов: сид V2 на месте, ручные маршруты не попадают, без сессии — 401")
    void dictionariesMatchSeedMigration() throws Exception {
        TestOrg org = newOrganization();
        // Ручной маршрут своей организации — в справочник шаблонов он попасть не должен.
        postJson(org.as("DISPATCHER"), "/api/requests", manualBody(List.of(seg("PRIMM", "NOVAC", 95.0)),
                unique("Ручной"), 0)).andExpect(status().isCreated());
        UUID manualRouteId = jdbc.queryForObject("select id from route where organization_id = ?", UUID.class, org.id());

        // Справочники общие: сверяем с сидом V2 и с самой таблицей, а не с жёстким количеством строк.
        JsonNode checkpoints = body(getJson(org.as("GUARD"), "/api/checkpoints").andExpect(status().isOk()));
        Map<String, String> byCode = new LinkedHashMap<>();
        checkpoints.forEach(c -> byCode.put(c.get("code").asText(), c.get("name").asText()));
        assertThat(byCode).containsAllEntriesOf(Map.of("GOODSPRINGS", "Goodsprings", "PRIMM", "Primm",
                "NIPTON", "Nipton", "NOVAC", "Novac", "NEW_VEGAS", "New Vegas"));
        assertThat(byCode).as("отдаются все контрольные точки справочника")
                .hasSize(jdbc.queryForObject("select count(*) from checkpoint", Integer.class));

        JsonNode routes = body(getJson(org.as("DISPATCHER"), "/api/routes").andExpect(status().isOk()));
        assertThat(ids(routes)).as("в справочнике только шаблоны, ручные маршруты не попадают")
                .containsExactlyInAnyOrderElementsOf(
                        jdbc.queryForList("select id::text from route where is_template", String.class))
                .contains(TEMPLATE_PRIMM_NOVAC.toString(), TEMPLATE_GOODSPRINGS_NEW_VEGAS.toString())
                .doesNotContain(manualRouteId.toString());
        JsonNode primmNovac = routeById(routes, TEMPLATE_PRIMM_NOVAC);
        assertThat(primmNovac.get("name").asText()).isEqualTo("Primm -> Novac");
        assertThat(primmNovac.get("code").asText()).isEqualTo(routeCode(TEMPLATE_PRIMM_NOVAC));
        assertThat(segmentChain(primmNovac.get("segments"))).containsExactly("PRIMM-NIPTON:40.0", "NIPTON-NOVAC:55.0");
        assertThat(primmNovac.get("segments").get(0).get("fromName").asText()).isEqualTo("Primm");
        assertThat(primmNovac.get("segments").get(0).get("toName").asText()).isEqualTo("Nipton");
        JsonNode goodsprings = routeById(routes, TEMPLATE_GOODSPRINGS_NEW_VEGAS);
        assertThat(goodsprings.get("name").asText()).isEqualTo("Goodsprings -> New Vegas (через I-15)");
        assertThat(goodsprings.get("code").asText()).isEqualTo(routeCode(TEMPLATE_GOODSPRINGS_NEW_VEGAS));
        assertThat(segmentChain(goodsprings.get("segments"))).containsExactly("GOODSPRINGS-PRIMM:35.0",
                "PRIMM-NIPTON:40.0", "NIPTON-NOVAC:55.0", "NOVAC-NEW_VEGAS:60.0");

        getJson(null, "/api/checkpoints").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        getJson(null, "/api/routes").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    // ================================================================== создание заявки (UC-1, UC-5, UC-6, UC-7)

    @Test
    @DisplayName("INT-61 / UC-1, UC-6, UC-7, FR-1, FR-3, FR-5, FR-7, FR-8 — заявка по шаблону: 201, ETA и risk_score в caravan_request, первая запись истории, снимок риска в MongoDB, событие аудита")
    void createsRequestFromTemplate() throws Exception {
        TestOrg org = newOrganization();
        LocalDate departure = LocalDate.now().plusDays(3);
        String code = routeCode(TEMPLATE_PRIMM_NOVAC);

        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests",
                templateBody(1000, departure, "Ящики с консервами")).andExpect(status().isCreated()));
        UUID id = UUID.fromString(created.get("id").asText());

        // Ответ: Primm → Nipton → Novac = 95 км / 4 км/ч = 23.75 ч; угрозы 4 + 3 = 7 → база 42, груз 1000 → +10.
        assertThat(created.get("organizationId").asText()).isEqualTo(org.id().toString());
        assertThat(created.get("origin").asText()).isEqualTo("Primm");
        assertThat(created.get("destination").asText()).isEqualTo("Novac");
        assertThat(LocalDate.parse(created.get("departureDate").asText())).isEqualTo(departure);
        assertThat(created.get("cargoDescription").asText()).isEqualTo("Ящики с консервами");
        assertThat(created.get("cargoValueCaps").asInt()).isEqualTo(1000);
        assertThat(created.get("routeCode").asText()).isEqualTo(code);
        assertThat(created.get("routeName").asText()).isEqualTo("Primm -> Novac");
        assertThat(created.get("etaHours").asDouble()).isEqualTo(23.75);
        assertThat(created.get("riskScore").asInt()).isEqualTo(52);
        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(created.get("recommendation").asText()).isEqualTo(MEDIUM_ADVICE);
        assertThat(created.get("status").asText()).isEqualTo("DRAFT");
        assertThat(created.get("statusLabel").asText()).isEqualTo("Черновик");
        assertThat(LocalTime.parse(created.get("departureTime").asText())).isEqualTo(LocalTime.of(8, 0));
        assertThat(LocalDateTime.parse(created.get("etaArrival").asText()))
                .isEqualTo(departure.plusDays(1).atTime(7, 45));
        assertThat(created.get("legacyInProgress").asBoolean()).isFalse();

        // PostgreSQL: строка заявки.
        Map<String, Object> row = jdbc.queryForMap("select organization_id, route_id, eta_hours, risk_score, risk_status,"
                + " recommendation, status, cargo_value_caps from caravan_request where id = ?", id);
        assertThat(row.get("organization_id")).isEqualTo(org.id());
        assertThat(row.get("route_id")).isEqualTo(TEMPLATE_PRIMM_NOVAC);
        assertThat(row.get("eta_hours")).isEqualTo(23.75);
        assertThat(row.get("risk_score")).isEqualTo(52);
        assertThat(row.get("risk_status")).isEqualTo("OK");
        assertThat(row.get("recommendation")).isEqualTo(MEDIUM_ADVICE);
        assertThat(row.get("status")).isEqualTo("DRAFT");
        assertThat(row.get("cargo_value_caps")).isEqualTo(1000);
        assertThat(routesOf(org)).as("шаблон используется как есть, копия маршрута не создаётся").isZero();

        // PostgreSQL: первая запись истории статусов.
        List<Map<String, Object>> history = historyRows(id);
        assertThat(history).hasSize(1);
        assertThat(history.get(0).get("from_status")).isNull();
        assertThat(history.get(0).get("to_status")).isEqualTo("DRAFT");
        assertThat(history.get(0).get("actor_role")).isEqualTo("DISPATCHER");
        assertThat(history.get(0).get("reason")).isEqualTo("Заявка создана");

        // MongoDB: снимок оценки риска с разбором слагаемых.
        List<RiskAssessment> snapshots = assessments(id);
        assertThat(snapshots).hasSize(1);
        RiskAssessment snapshot = snapshots.get(0);
        assertThat(snapshot.getScore()).isEqualTo(52);
        assertThat(snapshot.getStatus()).isEqualTo("OK");
        assertThat(snapshot.getAsOf()).isEqualTo(FRESH_AS_OF);
        assertThat(snapshot.getThreatSum()).isEqualTo(7);
        assertThat(snapshot.getBase()).isEqualTo(42);
        assertThat(snapshot.getCargoFactor()).isEqualTo(10);
        assertThat(snapshot.getSegments()).extracting(RiskAssessment.Segment::segment)
                .containsExactly("PRIMM-NIPTON", "NIPTON-NOVAC");

        // MongoDB: событие аудита создания.
        List<AuditEvent> events = auditEvents(org, "REQUEST_CREATED");
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getActor()).isEqualTo("DISPATCHER");
        assertThat(events.get(0).getUserId()).isEqualTo(org.userId("DISPATCHER"));
        assertThat(events.get(0).getDetails()).containsEntry("routeCode", code);
        assertThat(String.valueOf(events.get(0).getDetails().get("cargoValueCaps"))).isEqualTo("1000");
    }

    @Test
    @DisplayName("INT-62 / UC-1 (4а), UC-5 (3а), UC-6, FR-1, FR-5 — заявка по ручному маршруту: маршрут организации и участки по порядку в БД, ETA по длинам участков")
    void createsRequestWithManualRoute() throws Exception {
        TestOrg org = newOrganization();
        String routeName = unique("Обход через Nipton");

        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests",
                manualBody(List.of(seg("PRIMM", "NIPTON", 50.0), seg("NIPTON", "NOVAC", 70.0)), routeName, 0))
                .andExpect(status().isCreated()));
        UUID id = UUID.fromString(created.get("id").asText());

        UUID routeId = jdbc.queryForObject("select id from route where organization_id = ? and name = ?",
                UUID.class, org.id(), routeName);
        Map<String, Object> route = jdbc.queryForMap("select code, is_template from route where id = ?", routeId);
        assertThat(route.get("is_template")).isEqualTo(false);
        assertThat(created.get("routeCode").asText()).isEqualTo(route.get("code")).startsWith("RT-");
        assertThat(created.get("routeName").asText()).isEqualTo(routeName);
        assertThat(created.get("etaHours").asDouble()).as("(50 + 70) км / 4 км/ч").isEqualTo(30.0);
        assertThat(created.get("riskScore").asInt()).isEqualTo(42);
        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");

        List<String> segments = new ArrayList<>();
        jdbc.queryForList("select s.ord, f.code as from_code, t.code as to_code, s.distance_km from route_segment s"
                        + " join checkpoint f on f.id = s.from_checkpoint_id join checkpoint t on t.id = s.to_checkpoint_id"
                        + " where s.route_id = ? order by s.ord", routeId)
                .forEach(r -> segments.add(r.get("ord") + ":" + r.get("from_code") + "-" + r.get("to_code") + ":"
                        + r.get("distance_km")));
        assertThat(segments).containsExactly("1:PRIMM-NIPTON:50.0", "2:NIPTON-NOVAC:70.0");
        assertThat(jdbc.queryForObject("select route_id from caravan_request where id = ?", UUID.class, id))
                .isEqualTo(routeId);

        JsonNode detail = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id).andExpect(status().isOk()));
        assertThat(detail.get("routeId").asText()).isEqualTo(routeId.toString());
        assertThat(detail.get("template").asBoolean()).isFalse();
        assertThat(segmentChain(detail.get("segments"))).containsExactly("PRIMM-NIPTON:50.0", "NIPTON-NOVAC:70.0");

        // Без названия маршрут получает имя по пунктам заявки.
        JsonNode unnamed = body(postJson(org.as("DISPATCHER"), "/api/requests",
                manualBody(List.of(seg("PRIMM", "NOVAC", 100.0)), null, 0)).andExpect(status().isCreated()));
        assertThat(unnamed.get("routeName").asText()).isEqualTo("Ручной маршрут: Primm → Novac");
        assertThat(routesOf(org)).isEqualTo(2);
    }

    static Stream<Arguments> acceptedCargoValues() {
        return Stream.of(
                Arguments.of("не указана — по умолчанию 0", null, 0, 0, 42),
                Arguments.of("ноль", 0, 0, 0, 42),
                Arguments.of("максимум int", 2147483647, 2147483647, 30, 72));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("acceptedCargoValues")
    @DisplayName("INT-63 / UC-1, UC-12, FR-7 — допустимая ценность груза при создании: 0 по умолчанию, граница int; коэффициент риска по ней")
    void acceptsCargoValueBoundsOnCreate(String label, Object value, int expectedCaps, int expectedFactor,
                                         int expectedScore) throws Exception {
        TestOrg org = newOrganization();
        Map<String, Object> payload = templateBody(0, LocalDate.now().plusDays(3), "Груз");
        if (value == null) {
            payload.remove("cargoValueCaps");
        } else {
            payload.put("cargoValueCaps", value);
        }

        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", payload).andExpect(status().isCreated()));
        UUID id = UUID.fromString(created.get("id").asText());

        assertThat(created.get("cargoValueCaps").asInt()).isEqualTo(expectedCaps);
        assertThat(created.get("riskScore").asInt()).isEqualTo(expectedScore);
        assertThat(jdbc.queryForObject("select cargo_value_caps from caravan_request where id = ?", Integer.class, id))
                .isEqualTo(expectedCaps);
        assertThat(assessments(id)).singleElement().extracting(RiskAssessment::getCargoFactor).isEqualTo(expectedFactor);
    }

    static Stream<Arguments> rejectedCargoValuesOnCreate() {
        return Stream.of(
                Arguments.of("строка", "1000"),
                Arguments.of("дробь", 10.5),
                Arguments.of("дробь с нулевой частью", 1000.0),
                Arguments.of("отрицательная", -1),
                Arguments.of("больше int", 2147483648L));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("rejectedCargoValuesOnCreate")
    @DisplayName("INT-64 / UC-1 (8б), UC-12 — недопустимая ценность груза при создании: 400 с пояснением, заявка не сохранена")
    void rejectsInvalidCargoValueOnCreate(String label, Object value) throws Exception {
        TestOrg org = newOrganization();
        Map<String, Object> payload = templateBody(0, LocalDate.now().plusDays(3), "Груз");
        payload.put("cargoValueCaps", value);

        postJson(org.as("DISPATCHER"), "/api/requests", payload).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(CARGO_ERROR));

        assertThat(requestsOf(org)).isZero();
        assertThat(auditEvents(org, "REQUEST_CREATED")).isEmpty();
    }

    static Stream<Arguments> invalidDepartureDates() {
        return Stream.of(
                Arguments.of("не указана", null, "Укажите дату отправки"),
                Arguments.of("несуществующая дата", "2026-13-45", null),
                Arguments.of("не дата", "послезавтра", null));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("invalidDepartureDates")
    @DisplayName("INT-65 / UC-1 (8б), FR-1 — дата отправки отсутствует или неверна: 400, заявка не сохранена")
    void rejectsMissingOrInvalidDepartureDate(String label, String value, String message) throws Exception {
        TestOrg org = newOrganization();
        Map<String, Object> payload = templateBody(1000, LocalDate.now().plusDays(3), "Груз");
        if (value == null) {
            payload.remove("departureDate");
        } else {
            payload.put("departureDate", value);
        }

        ResultActions result = postJson(org.as("DISPATCHER"), "/api/requests", payload).andExpect(status().isBadRequest());
        if (message != null) {
            result.andExpect(jsonPath("$.message").value(message));
        }
        assertThat(requestsOf(org)).isZero();
    }

    static Stream<Arguments> invalidTemplateSelections() {
        return Stream.of(
                Arguments.of("неизвестный шаблон",
                        (Consumer<Map<String, Object>>) p -> p.put("routeId", UUID.randomUUID().toString()),
                        "Шаблон маршрута не найден"),
                Arguments.of("шаблон и участки одновременно",
                        (Consumer<Map<String, Object>>) p -> p.put("segments", List.of(seg("PRIMM", "NOVAC", 95.0))),
                        "Выберите шаблон или укажите участки ручного маршрута"),
                Arguments.of("нет ни шаблона, ни участков",
                        (Consumer<Map<String, Object>>) p -> p.remove("routeId"),
                        "Укажите хотя бы один участок маршрута"),
                Arguments.of("пункт отправления не совпадает с шаблоном",
                        (Consumer<Map<String, Object>>) p -> p.put("origin", "Goodsprings"),
                        ENDPOINTS_MISMATCH),
                // Обязательные пункты заявки (UC-1, 8б): достаточно отказа 400, текст пояснения не фиксируется.
                Arguments.of("пункт отправления не указан",
                        (Consumer<Map<String, Object>>) p -> p.remove("origin"), null),
                Arguments.of("пункт назначения пустой",
                        (Consumer<Map<String, Object>>) p -> p.put("destination", "   "), null));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("invalidTemplateSelections")
    @DisplayName("INT-66 / UC-1 (8б), UC-5 (4а) — неверный выбор шаблона маршрута или не заполнены пункты заявки: 400, заявка и маршрут не сохранены")
    void rejectsInvalidTemplateSelection(String label, Consumer<Map<String, Object>> mutation, String message)
            throws Exception {
        TestOrg org = newOrganization();
        Map<String, Object> payload = templateBody(1000, LocalDate.now().plusDays(3), "Груз");
        mutation.accept(payload);

        ResultActions result = postJson(org.as("DISPATCHER"), "/api/requests", payload)
                .andExpect(status().isBadRequest());
        if (message != null) {
            result.andExpect(jsonPath("$.message").value(message));
        }

        assertThat(requestsOf(org)).isZero();
        assertThat(routesOf(org)).isZero();
    }

    static Stream<Arguments> invalidManualRoutes() {
        return Stream.of(
                Arguments.of("разрыв между участками", "Primm", "New Vegas", null,
                        List.of(seg("PRIMM", "NIPTON", 40.0), seg("NOVAC", "NEW_VEGAS", 60.0)),
                        "Участок 2 не связан с предыдущим"),
                Arguments.of("нулевая длина", "Primm", "Novac", null,
                        List.of(seg("PRIMM", "NOVAC", 0.0)),
                        "Участок 1 должен соединять разные точки и иметь положительную длину"),
                Arguments.of("отрицательная длина", "Primm", "Novac", null,
                        List.of(seg("PRIMM", "NOVAC", -5.0)),
                        "Участок 1 должен соединять разные точки и иметь положительную длину"),
                Arguments.of("участок из точки в неё же", "Primm", "Novac", null,
                        List.of(seg("PRIMM", "PRIMM", 10.0), seg("PRIMM", "NOVAC", 90.0)),
                        "Участок 1 должен соединять разные точки и иметь положительную длину"),
                Arguments.of("неизвестная контрольная точка", "Primm", "Novac", null,
                        List.of(seg("PRIMM", "ATLANTIS", 10.0), seg("ATLANTIS", "NOVAC", 10.0)),
                        "Контрольная точка не найдена: ATLANTIS"),
                Arguments.of("не указана контрольная точка", "Primm", "Novac", null,
                        List.of(seg(null, "NOVAC", 10.0)),
                        "Укажите контрольную точку"),
                Arguments.of("не указано расстояние", "Primm", "Novac", null,
                        List.of(seg("PRIMM", "NOVAC", null)),
                        "Заполните контрольные точки и расстояние каждого участка"),
                Arguments.of("конечная точка не совпадает с пунктом назначения", "Primm", "Novac", null,
                        List.of(seg("PRIMM", "NIPTON", 40.0)),
                        ENDPOINTS_MISMATCH),
                Arguments.of("длина вне пределов расчёта ETA", "Primm", "Novac", null,
                        List.of(seg("PRIMM", "NOVAC", 1.0E12)),
                        "Длина маршрута выходит за пределы расчёта ETA"),
                Arguments.of("название длиннее 255 символов", "Primm", "Novac", "М".repeat(256),
                        List.of(seg("PRIMM", "NOVAC", 95.0)),
                        "Название маршрута должно содержать до 255 символов"));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("invalidManualRoutes")
    @DisplayName("INT-67 / UC-1 (4а), UC-5 (4а) — некорректный ручной маршрут: 400 с указанием участка, ни маршрут, ни заявка не сохранены")
    void rejectsInvalidManualRoute(String label, String origin, String destination, String routeName,
                                   List<Map<String, Object>> segments, String message) throws Exception {
        TestOrg org = newOrganization();
        Map<String, Object> payload = manualBody(segments, routeName, 1000);
        payload.put("origin", origin);
        payload.put("destination", destination);

        postJson(org.as("DISPATCHER"), "/api/requests", payload).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(message));

        assertThat(routesOf(org)).isZero();
        assertThat(requestsOf(org)).isZero();
    }

    @Test
    @DisplayName("INT-68 / UC-1, UC-2, FR-1, FR-2 — слишком длинные описание груза (>2000) и причина смены статуса (>1000) отклоняются с 400 до записи: ни маршрута, ни заявки, ни смены статуса")
    void rejectsOverlongTextsBeforeAnyWrite() throws Exception {
        TestOrg org = newOrganization();
        String routeName = unique("Длинное описание");
        Map<String, Object> payload = manualBody(List.of(seg("PRIMM", "NIPTON", 40.0), seg("NIPTON", "NOVAC", 55.0)),
                routeName, 1000);
        payload.put("cargoDescription", "Я".repeat(2001));

        postJson(org.as("DISPATCHER"), "/api/requests", payload).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Описание груза не должно превышать 2000 символов"));

        assertThat(requestsOf(org)).isZero();
        assertThat(routesOf(org)).as("ручной маршрут не создаётся при отклонённой заявке").isZero();
        assertThat(auditEvents(org, "REQUEST_CREATED")).isEmpty();

        UUID id = newRequest(org, 1000);
        changeStatus(org.as("DISPATCHER"), id, "CANCELLED", "Я".repeat(1001)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Причина не должна превышать 1000 символов"));

        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, id))
                .isEqualTo("DRAFT");
        assertThat(historyRows(id)).hasSize(1);
        assertThat(auditEvents(org, "REQUEST_STATUS_CHANGED")).isEmpty();
    }

    @Test
    @DisplayName("INT-69 / UC-1 (8б) — описание груза длиннее 2000 символов отклоняется с 400 и пояснением")
    void rejectsTooLongCargoDescription() throws Exception {
        TestOrg org = newOrganization();
        Map<String, Object> payload = templateBody(1000, LocalDate.now().plusDays(3), "Я".repeat(2001));

        JsonNode error = body(postJson(org.as("DISPATCHER"), "/api/requests", payload).andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).isNotBlank();
        assertThat(requestsOf(org)).isZero();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"WAREHOUSE_KEEPER", "CARAVAN_MASTER", "GUARD", "MEDIC"})
    @DisplayName("INT-70 / UC-1, UC-25, FR-1 — создавать заявку может только диспетчер: остальные роли организации получают 403")
    void onlyDispatcherCreatesRequest(String role) throws Exception {
        TestOrg org = newOrganization();

        postJson(org.as(role), "/api/requests", templateBody(1000, LocalDate.now().plusDays(3), "Груз"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        assertThat(requestsOf(org)).isZero();
    }

    @Test
    @DisplayName("INT-71 / UC-1, UC-25, FR-24, FR-26 — создание без сессии — 401, в чужую организацию — 403; ничего не сохранено")
    void creationRequiresSessionAndOwnOrganization() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();

        postJson(null, "/api/requests", templateBody(1000, LocalDate.now().plusDays(3), "Груз"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        Map<String, Object> intoForeign = templateBody(1000, LocalDate.now().plusDays(3), "Груз");
        intoForeign.put("organizationId", foreign.id().toString());
        postJson(org.as("DISPATCHER"), "/api/requests", intoForeign).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value(FOREIGN_ORG));

        assertThat(requestsOf(org)).isZero();
        assertThat(requestsOf(foreign)).isZero();
    }

    @Test
    @DisplayName("INT-72 / UC-1, FR-25 — суперпользователь создаёт заявку в выбранной организации; без организации или с несуществующей — 400")
    void superuserCreatesRequestInSelectedOrganization() throws Exception {
        TestOrg org = newOrganization();
        MockHttpSession admin = superuser();

        Map<String, Object> payload = templateBody(1000, LocalDate.now().plusDays(3), "Груз");
        payload.put("organizationId", org.id().toString());
        JsonNode created = body(postJson(admin, "/api/requests", payload).andExpect(status().isCreated()));
        assertThat(created.get("organizationId").asText()).isEqualTo(org.id().toString());
        assertThat(requestsOf(org)).isEqualTo(1);
        assertThat(auditEvents(org, "REQUEST_CREATED")).singleElement()
                .extracting(AuditEvent::getActor).isEqualTo("SUPERUSER");

        postJson(admin, "/api/requests", templateBody(1000, LocalDate.now().plusDays(3), "Груз"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(SUPERUSER_NEEDS_ORG));

        Map<String, Object> unknownOrg = templateBody(1000, LocalDate.now().plusDays(3), "Груз");
        unknownOrg.put("organizationId", UUID.randomUUID().toString());
        postJson(admin, "/api/requests", unknownOrg).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Организация не найдена"));

        assertThat(requestsOf(org)).isEqualTo(1);
    }

    // ================================================================== список и карточка

    @Test
    @DisplayName("INT-73 / UC-3, FR-1, FR-24, FR-25 — список заявок: только своя организация, новые первыми, любая роль; чужая организация — 403, суперпользователь без организации — 400, без сессии — 401")
    void listsRequestsOfOwnOrganization() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();
        UUID first = newRequest(org, 1000);
        UUID second = newRequest(org, 0);
        UUID foreignRequest = newRequest(foreign, 1000);

        JsonNode list = body(getJson(org.as("DISPATCHER"), "/api/requests").andExpect(status().isOk()));
        assertThat(ids(list)).containsExactly(second.toString(), first.toString());
        list.forEach(r -> assertThat(r.get("organizationId").asText()).isEqualTo(org.id().toString()));

        assertThat(ids(body(getJson(org.as("GUARD"), "/api/requests").andExpect(status().isOk()))))
                .containsExactly(second.toString(), first.toString());
        assertThat(ids(body(getJson(superuser(), "/api/requests?organizationId=" + foreign.id())
                .andExpect(status().isOk())))).containsExactly(foreignRequest.toString());

        getJson(org.as("DISPATCHER"), "/api/requests?organizationId=" + foreign.id())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(FOREIGN_ORG));
        getJson(superuser(), "/api/requests").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(SUPERUSER_NEEDS_ORG));
        getJson(null, "/api/requests").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("INT-74 / UC-3 (9), UC-5, FR-1 — карточка заявки с маршрутом: заявка, идентификатор шаблона и участки по порядку")
    void showsRequestCardWithRoute() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);

        JsonNode detail = body(getJson(org.as("GUARD"), "/api/requests/" + id).andExpect(status().isOk()));

        assertThat(detail.get("request").get("id").asText()).isEqualTo(id.toString());
        assertThat(detail.get("request").get("status").asText()).isEqualTo("DRAFT");
        assertThat(detail.get("routeId").asText()).isEqualTo(TEMPLATE_PRIMM_NOVAC.toString());
        assertThat(detail.get("template").asBoolean()).isTrue();
        assertThat(segmentChain(detail.get("segments"))).containsExactly("PRIMM-NIPTON:40.0", "NIPTON-NOVAC:55.0");
        JsonNode firstSegment = detail.get("segments").get(0);
        assertThat(firstSegment.get("fromName").asText()).isEqualTo("Primm");
        assertThat(firstSegment.get("toName").asText()).isEqualTo("Nipton");
    }

    @Test
    @DisplayName("INT-75 / UC-3, UC-6 (1а), UC-7 — карточка заявки без маршрута: маршрут пуст, пересчёт риска — 400, разбора риска нет — 400")
    void showsRequestCardWithoutRoute() throws Exception {
        TestOrg org = newOrganization();
        // Заявку без маршрута через API создать нельзя (маршрут обязателен) — такая строка допустима схемой
        // (route_id nullable, данные до UC-5), поэтому готовится прямой вставкой.
        UUID id = jdbc.queryForObject("insert into caravan_request (organization_id, origin, destination, departure_date,"
                + " cargo_description, cargo_value_caps) values (?, 'Primm', 'Novac', ?, 'Без маршрута', 0) returning id",
                UUID.class, org.id(), LocalDate.now().plusDays(3));

        JsonNode detail = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id).andExpect(status().isOk()));
        assertThat(detail.get("routeId").isNull()).isTrue();
        assertThat(detail.get("template").asBoolean()).isFalse();
        assertThat(detail.get("segments")).isEmpty();
        assertThat(detail.get("request").get("routeCode").isNull()).isTrue();
        assertThat(detail.get("request").get("etaHours").isNull()).isTrue();
        assertThat(detail.get("request").get("riskStatus").asText()).isEqualTo("NA");

        postJson(org.as("DISPATCHER"), "/api/requests/" + id + "/risk-score", Map.of())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Выберите маршрут для расчёта риска"));
        getJson(org.as("DISPATCHER"), "/api/requests/" + id + "/risk").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Оценка риска не найдена для заявки: " + id));
        assertThat(assessments(id)).isEmpty();
        assertThat(jdbc.queryForObject("select risk_status from caravan_request where id = ?", String.class, id))
                .isEqualTo("NA");
    }

    @Test
    @DisplayName("INT-76 / UC-3, UC-4 (5а), FR-24, FR-25 — карточка: чужая и несуществующая заявка — 404, неверный UUID — 400, чужая организация в параметре — 403, суперпользователь — по выбранной организации")
    void requestCardIsIsolatedByOrganization() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();
        UUID id = newRequest(org, 1000);

        getJson(foreign.as("DISPATCHER"), "/api/requests/" + id).andExpect(status().isNotFound())
                .andExpect(status().reason("Рейс не найден"));
        getJson(org.as("DISPATCHER"), "/api/requests/" + UUID.randomUUID()).andExpect(status().isNotFound());
        getJson(org.as("DISPATCHER"), "/api/requests/not-a-uuid").andExpect(status().isBadRequest());
        getJson(org.as("DISPATCHER"), "/api/requests/" + id + "?organizationId=" + foreign.id())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(FOREIGN_ORG));
        getJson(superuser(), "/api/requests/" + id).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(SUPERUSER_NEEDS_ORG));
        getJson(superuser(), "/api/requests/" + id + "?organizationId=" + foreign.id()).andExpect(status().isNotFound());

        JsonNode detail = body(getJson(superuser(), "/api/requests/" + id + "?organizationId=" + org.id())
                .andExpect(status().isOk()));
        assertThat(detail.get("request").get("id").asText()).isEqualTo(id.toString());
    }

    // ================================================================== смена маршрута и ценности груза

    @Test
    @DisplayName("INT-77 / UC-5, UC-6, UC-7, FR-5, FR-7 — смена маршрута на ручной и обратно на шаблон пересчитывает ETA и risk_score, пишет аудит")
    void changesRouteAndRecalculates() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        String url = "/api/requests/" + id + "/route";
        // Прямой участок PRIMM-NOVAC: уровень угрозы 9 → база 54, груз 1000 → +10 = 64 (высокий).
        stubIntel(WireMock.okJson(threats(FRESH_AS_OF,
                "{\"segment\":\"PRIMM-NOVAC\",\"threatLevel\":9,\"threats\":[\"DEATHCLAW\"]}")));
        String routeName = unique("Прямой путь");
        Map<String, Object> manual = new LinkedHashMap<>();
        manual.put("routeName", routeName);
        manual.put("segments", List.of(seg("PRIMM", "NOVAC", 100.0)));
        manual.put("departureTime", "10:30");

        JsonNode updated = body(putJson(org.as("DISPATCHER"), url, manual).andExpect(status().isOk()));

        UUID routeId = jdbc.queryForObject("select id from route where organization_id = ? and name = ?",
                UUID.class, org.id(), routeName);
        LocalDate departure = LocalDate.parse(updated.get("departureDate").asText());
        assertThat(updated.get("routeCode").asText()).isEqualTo(routeCode(routeId));
        assertThat(updated.get("routeName").asText()).isEqualTo(routeName);
        assertThat(updated.get("etaHours").asDouble()).isEqualTo(25.0);
        assertThat(LocalTime.parse(updated.get("departureTime").asText())).isEqualTo(LocalTime.of(10, 30));
        assertThat(LocalDateTime.parse(updated.get("etaArrival").asText())).isEqualTo(departure.plusDays(1).atTime(11, 30));
        assertThat(updated.get("riskScore").asInt()).isEqualTo(64);
        assertThat(updated.get("recommendation").asText()).isEqualTo(HIGH_ADVICE);
        Map<String, Object> row = jdbc.queryForMap("select route_id, eta_hours, risk_score from caravan_request where id = ?", id);
        assertThat(row.get("route_id")).isEqualTo(routeId);
        assertThat(row.get("eta_hours")).isEqualTo(25.0);
        assertThat(row.get("risk_score")).isEqualTo(64);
        assertThat(assessments(id)).hasSize(2);
        assertThat(latestAssessment(id).getBase()).isEqualTo(54);
        EXTERNAL.verify(WireMock.getRequestedFor(WireMock.urlPathEqualTo("/threats"))
                .withQueryParam("segments", WireMock.equalTo("PRIMM-NOVAC")));
        assertThat(auditEvents(org, "REQUEST_ROUTE_CHANGED")).singleElement()
                .satisfies(e -> assertThat(e.getDetails()).containsEntry("routeCode", routeCode(routeId)));

        // Возврат к шаблону со стандартными данными Intel.
        EXTERNAL.resetAll();
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("routeId", TEMPLATE_PRIMM_NOVAC.toString());
        template.put("departureTime", "08:00");
        JsonNode back = body(putJson(org.as("DISPATCHER"), url, template).andExpect(status().isOk()));
        assertThat(back.get("routeCode").asText()).isEqualTo(routeCode(TEMPLATE_PRIMM_NOVAC));
        assertThat(back.get("etaHours").asDouble()).isEqualTo(23.75);
        assertThat(back.get("riskScore").asInt()).isEqualTo(52);
        assertThat(jdbc.queryForObject("select route_id from caravan_request where id = ?", UUID.class, id))
                .isEqualTo(TEMPLATE_PRIMM_NOVAC);
        assertThat(auditEvents(org, "REQUEST_ROUTE_CHANGED")).hasSize(2);
    }

    @Test
    @DisplayName("INT-78 / UC-5 (4а), FR-1 — некорректный новый маршрут: 400, маршрут, ETA и риск заявки не изменились, новый маршрут не сохранён")
    void rejectsInvalidRouteChange() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        String url = "/api/requests/" + id + "/route";

        Map<String, Object> gap = new LinkedHashMap<>();
        gap.put("segments", List.of(seg("PRIMM", "NIPTON", 40.0), seg("GOODSPRINGS", "NOVAC", 30.0)));
        putJson(org.as("DISPATCHER"), url, gap).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Участок 2 не связан с предыдущим"));

        Map<String, Object> unknownTemplate = new LinkedHashMap<>();
        unknownTemplate.put("routeId", UUID.randomUUID().toString());
        putJson(org.as("DISPATCHER"), url, unknownTemplate).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Шаблон маршрута не найден"));

        Map<String, Object> row = jdbc.queryForMap("select route_id, eta_hours, risk_score from caravan_request where id = ?", id);
        assertThat(row.get("route_id")).isEqualTo(TEMPLATE_PRIMM_NOVAC);
        assertThat(row.get("eta_hours")).isEqualTo(23.75);
        assertThat(row.get("risk_score")).isEqualTo(52);
        assertThat(routesOf(org)).isZero();
        assertThat(assessments(id)).hasSize(1);
        assertThat(auditEvents(org, "REQUEST_ROUTE_CHANGED")).isEmpty();
    }

    @Test
    @DisplayName("INT-79 / UC-2, UC-5, UC-12, FR-1 — маршрут и ценность груза меняются только в DRAFT/READY: для отменённой заявки — 409, данные не изменены")
    void routeAndCargoAreLockedOutsidePreparation() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        changeStatus(org.as("DISPATCHER"), id, "CANCELLED", "Отмена до правок").andExpect(status().isOk());

        Map<String, Object> template = new LinkedHashMap<>();
        template.put("routeId", TEMPLATE_PRIMM_NOVAC.toString());
        putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/route", template).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NOT_PREPARATION));
        putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/cargo-value", Map.of("cargoValueCaps", 5000))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(NOT_PREPARATION));

        Map<String, Object> row = jdbc.queryForMap("select cargo_value_caps, risk_score, status from caravan_request where id = ?", id);
        assertThat(row.get("cargo_value_caps")).isEqualTo(1000);
        assertThat(row.get("risk_score")).isEqualTo(52);
        assertThat(row.get("status")).isEqualTo("CANCELLED");
        assertThat(assessments(id)).hasSize(1);
        assertThat(auditEvents(org, "REQUEST_ROUTE_CHANGED")).isEmpty();
        assertThat(auditEvents(org, "CARGO_VALUE_CHANGED")).isEmpty();
    }

    @Test
    @DisplayName("INT-80 / UC-5, UC-12, UC-25, FR-24 — маршрут и ценность груза меняет только диспетчер своей организации: другая роль — 403, чужая организация — 404, без сессии — 401")
    void routeAndCargoChangesRequireOwnDispatcher() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();
        UUID id = newRequest(org, 1000);
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("routeId", TEMPLATE_PRIMM_NOVAC.toString());
        Map<String, Object> cargo = Map.of("cargoValueCaps", 20000);

        putJson(org.as("GUARD"), "/api/requests/" + id + "/route", template).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        putJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + id + "/cargo-value", cargo)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        putJson(foreign.as("DISPATCHER"), "/api/requests/" + id + "/route", template).andExpect(status().isNotFound());
        putJson(foreign.as("DISPATCHER"), "/api/requests/" + id + "/cargo-value", cargo).andExpect(status().isNotFound());
        putJson(null, "/api/requests/" + id + "/cargo-value", cargo).andExpect(status().isUnauthorized());
        putJson(null, "/api/requests/" + id + "/route", template).andExpect(status().isUnauthorized());

        assertThat(jdbc.queryForObject("select cargo_value_caps from caravan_request where id = ?", Integer.class, id))
                .isEqualTo(1000);
        assertThat(assessments(id)).hasSize(1);
        assertThat(auditEvents(org, "REQUEST_ROUTE_CHANGED")).isEmpty();
        assertThat(auditEvents(org, "CARGO_VALUE_CHANGED")).isEmpty();
    }

    static Stream<Arguments> cargoThresholds() {
        return Stream.of(
                Arguments.of(999, 0, 42, MEDIUM_ADVICE),
                Arguments.of(1000, 10, 52, MEDIUM_ADVICE),
                Arguments.of(4999, 10, 52, MEDIUM_ADVICE),
                Arguments.of(5000, 20, 62, HIGH_ADVICE),
                Arguments.of(19999, 20, 62, HIGH_ADVICE),
                Arguments.of(20000, 30, 72, HIGH_ADVICE),
                Arguments.of(2147483647, 30, 72, HIGH_ADVICE));
    }

    @ParameterizedTest(name = "[{index}] {0} крышек → коэффициент {1}, risk_score {2}")
    @MethodSource("cargoThresholds")
    @DisplayName("INT-81 / UC-12, UC-7, UC-8, FR-7, FR-8 — смена ценности груза на границах порогов 1000/5000/20000 пересчитывает risk_score и рекомендацию")
    void cargoValueThresholdsDriveRisk(int caps, int factor, int score, String advice) throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 0);

        JsonNode updated = body(putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/cargo-value",
                Map.of("cargoValueCaps", caps)).andExpect(status().isOk()));

        assertThat(updated.get("cargoValueCaps").asInt()).isEqualTo(caps);
        assertThat(updated.get("riskScore").asInt()).isEqualTo(score);
        assertThat(updated.get("recommendation").asText()).isEqualTo(advice);
        Map<String, Object> row = jdbc.queryForMap("select cargo_value_caps, risk_score from caravan_request where id = ?", id);
        assertThat(row.get("cargo_value_caps")).isEqualTo(caps);
        assertThat(row.get("risk_score")).isEqualTo(score);
        JsonNode risk = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id + "/risk").andExpect(status().isOk()));
        assertThat(risk.get("cargoFactor").asInt()).isEqualTo(factor);
        assertThat(risk.get("base").asInt()).isEqualTo(42);
        assertThat(risk.get("score").asInt()).isEqualTo(score);
        assertThat(assessments(id)).hasSize(2);
        assertThat(auditEvents(org, "CARGO_VALUE_CHANGED")).singleElement().satisfies(e -> {
            assertThat(String.valueOf(e.getDetails().get("from"))).isEqualTo("0");
            assertThat(String.valueOf(e.getDetails().get("to"))).isEqualTo(String.valueOf(caps));
        });
    }

    @Test
    @DisplayName("INT-82 / UC-12, FR-7 — повторная передача той же ценности груза: 200 без пересчёта риска и без события аудита")
    void sameCargoValueIsNoOp() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);

        JsonNode updated = body(putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/cargo-value",
                Map.of("cargoValueCaps", 1000)).andExpect(status().isOk()));

        assertThat(updated.get("cargoValueCaps").asInt()).isEqualTo(1000);
        assertThat(updated.get("riskScore").asInt()).isEqualTo(52);
        assertThat(assessments(id)).as("новый снимок риска не создаётся").hasSize(1);
        assertThat(auditEvents(org, "CARGO_VALUE_CHANGED")).isEmpty();
    }

    static Stream<Arguments> rejectedCargoUpdates() {
        return Stream.of(
                Arguments.of("строка", Map.of("cargoValueCaps", "5000")),
                Arguments.of("дробь", Map.of("cargoValueCaps", 1.5)),
                Arguments.of("дробь с нулевой частью", Map.of("cargoValueCaps", 5000.0)),
                Arguments.of("отрицательная", Map.of("cargoValueCaps", -1)),
                Arguments.of("больше int", Map.of("cargoValueCaps", 2147483648L)),
                Arguments.of("не указана", Map.of()),
                Arguments.of("null", Collections.singletonMap("cargoValueCaps", null)));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("rejectedCargoUpdates")
    @DisplayName("INT-83 / UC-12 — недопустимая новая ценность груза: 400 с пояснением, ценность и риск заявки не изменились")
    void rejectsInvalidCargoUpdate(String label, Map<String, Object> payload) throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);

        putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/cargo-value", payload)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(CARGO_ERROR));

        Map<String, Object> row = jdbc.queryForMap("select cargo_value_caps, risk_score from caravan_request where id = ?", id);
        assertThat(row.get("cargo_value_caps")).isEqualTo(1000);
        assertThat(row.get("risk_score")).isEqualTo(52);
        assertThat(assessments(id)).hasSize(1);
    }

    // ================================================================== risk_score (UC-7, UC-23)

    @Test
    @DisplayName("INT-84 / UC-7, UC-3 (5а), FR-6, FR-7, FR-25 — пересчёт risk_score по новым данным Intel: новый снимок в MongoDB; суперпользователь — с организацией; другая роль — 403, чужая — 404")
    void recalculatesRiskOnDemand() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();
        UUID id = newRequest(org, 1000);
        String url = "/api/requests/" + id + "/risk-score";
        stubIntel(WireMock.okJson(threats(STALE_AS_OF, SEG_PRIMM_NIPTON, SEG_NIPTON_NOVAC)));

        JsonNode recalculated = body(postJson(org.as("DISPATCHER"), url, Map.of()).andExpect(status().isOk()));

        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("STALE");
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(52);
        assertThat(jdbc.queryForObject("select risk_status from caravan_request where id = ?", String.class, id))
                .isEqualTo("STALE");
        assertThat(assessments(id)).hasSize(2);
        assertThat(latestAssessment(id).getStatus()).isEqualTo("STALE");
        assertThat(latestAssessment(id).getAsOf()).isEqualTo(STALE_AS_OF);

        postJson(superuser(), url + "?organizationId=" + org.id(), Map.of()).andExpect(status().isOk());
        assertThat(assessments(id)).hasSize(3);

        postJson(superuser(), url, Map.of()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(SUPERUSER_NEEDS_ORG));
        postJson(org.as("GUARD"), url, Map.of()).andExpect(status().isForbidden());
        postJson(foreign.as("DISPATCHER"), url, Map.of()).andExpect(status().isNotFound());
        postJson(null, url, Map.of()).andExpect(status().isUnauthorized());
        assertThat(assessments(id)).hasSize(3);
    }

    @Test
    @DisplayName("INT-85 / UC-7, UC-3 (5а), FR-7, FR-25 — сброс risk_score: «Н/Д» в заявке, снимки в MongoDB удалены, разбор риска — 400, рейс требует внимания; другая роль — 403, чужая — 404, суперпользователь без организации — 400, без сессии — 401")
    void clearsRisk() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();
        UUID id = newRequest(org, 1000);
        String url = "/api/requests/" + id + "/risk";

        mvc.perform(delete(url).session(org.as("GUARD"))).andExpect(status().isForbidden());
        mvc.perform(delete(url).session(foreign.as("DISPATCHER"))).andExpect(status().isNotFound());
        assertThat(assessments(id)).hasSize(1);

        JsonNode cleared = body(mvc.perform(delete(url).session(org.as("DISPATCHER"))).andExpect(status().isOk()));

        assertThat(cleared.get("riskScore").isNull()).isTrue();
        assertThat(cleared.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(cleared.get("recommendation").isNull()).isTrue();
        Map<String, Object> row = jdbc.queryForMap("select risk_score, risk_status, recommendation from caravan_request where id = ?", id);
        assertThat(row.get("risk_score")).isNull();
        assertThat(row.get("risk_status")).isEqualTo("NA");
        assertThat(row.get("recommendation")).isNull();
        assertThat(assessments(id)).isEmpty();
        getJson(org.as("DISPATCHER"), url).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Оценка риска не найдена для заявки: " + id));

        JsonNode entry = rowById(registry(org.as("DISPATCHER"), ""), id);
        assertThat(entry.get("riskLevel").asText()).isEqualTo("UNKNOWN");
        assertThat(attentionCodes(entry)).containsExactly("RISK_RECALCULATION_REQUIRED");

        mvc.perform(delete(url).session(superuser())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(SUPERUSER_NEEDS_ORG));
        mvc.perform(delete(url)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(delete(url + "?organizationId=" + org.id()).session(superuser())).andExpect(status().isOk());
    }

    @Test
    @DisplayName("INT-86 / UC-7, UC-23, FR-6, FR-7 — разбор risk_score: участки маршрута переданы в Intel, ответ содержит угрозы по участкам, базу, коэффициент груза и дату актуальности")
    void showsRiskBreakdown() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();
        UUID id = newRequest(org, 1000);

        EXTERNAL.verify(WireMock.getRequestedFor(WireMock.urlPathEqualTo("/threats"))
                .withQueryParam("segments", WireMock.equalTo("PRIMM-NIPTON,NIPTON-NOVAC")));

        JsonNode risk = body(getJson(org.as("GUARD"), "/api/requests/" + id + "/risk").andExpect(status().isOk()));
        assertThat(risk.get("requestId").asText()).isEqualTo(id.toString());
        assertThat(risk.get("score").asInt()).isEqualTo(52);
        assertThat(risk.get("status").asText()).isEqualTo("OK");
        assertThat(risk.get("recommendation").asText()).isEqualTo(MEDIUM_ADVICE);
        assertThat(risk.get("asOf").asText()).isEqualTo(FRESH_AS_OF);
        assertThat(risk.get("computedAt").isNull()).isFalse();
        assertThat(risk.get("threatSum").asInt()).isEqualTo(7);
        assertThat(risk.get("base").asInt()).isEqualTo(42);
        assertThat(risk.get("cargoFactor").asInt()).isEqualTo(10);
        JsonNode segments = risk.get("segments");
        assertThat(segments).hasSize(2);
        assertThat(segments.get(0).get("segment").asText()).isEqualTo("PRIMM-NIPTON");
        assertThat(segments.get(0).get("threatLevel").asInt()).isEqualTo(4);
        assertThat(texts(segments.get(0).get("threats"))).containsExactly("POWDER_GANGERS", "LEGION");
        assertThat(segments.get(1).get("segment").asText()).isEqualTo("NIPTON-NOVAC");
        assertThat(segments.get(1).get("threatLevel").asInt()).isEqualTo(3);
        assertThat(texts(segments.get(1).get("threats"))).containsExactly("RADIATION", "DEATHCLAW");

        getJson(foreign.as("DISPATCHER"), "/api/requests/" + id + "/risk").andExpect(status().isNotFound());
        getJson(superuser(), "/api/requests/" + id + "/risk").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(SUPERUSER_NEEDS_ORG));
        getJson(superuser(), "/api/requests/" + id + "/risk?organizationId=" + org.id()).andExpect(status().isOk())
                .andExpect(jsonPath("$.score").value(52));
        getJson(null, "/api/requests/" + id + "/risk").andExpect(status().isUnauthorized());
    }

    static Stream<Arguments> intelFailures() {
        return Stream.of(
                Arguments.of("ответ 5xx", WireMock.serverError()),
                Arguments.of("таймаут дольше 2 с",
                        WireMock.okJson(threats(FRESH_AS_OF, SEG_PRIMM_NIPTON, SEG_NIPTON_NOVAC)).withFixedDelay(3000)),
                Arguments.of("тело не JSON", WireMock.aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json").withBody("{not-json")),
                Arguments.of("нет даты актуальности",
                        WireMock.okJson("{\"segments\":[" + SEG_PRIMM_NIPTON + "," + SEG_NIPTON_NOVAC + "]}")),
                Arguments.of("дата актуальности не разбирается",
                        WireMock.okJson(threats("yesterday", SEG_PRIMM_NIPTON, SEG_NIPTON_NOVAC))),
                Arguments.of("нет данных по участку маршрута",
                        WireMock.okJson(threats(FRESH_AS_OF, SEG_PRIMM_NIPTON))),
                Arguments.of("отрицательный уровень угрозы", WireMock.okJson(threats(FRESH_AS_OF, SEG_PRIMM_NIPTON,
                        "{\"segment\":\"NIPTON-NOVAC\",\"threatLevel\":-1,\"threats\":[\"RADIATION\"]}"))));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("intelFailures")
    @DisplayName("INT-87 / UC-1 (5а), UC-7 (2а), UC-23, FR-6 — Wasteland Intel недоступен или ответ непригоден: заявка создаётся, risk_score «Н/Д», вместо рекомендации по охране — пометка «требует пересчёта»")
    void createsRequestWhenIntelFails(String label, ResponseDefinitionBuilder response) throws Exception {
        TestOrg org = newOrganization();
        stubIntel(response);

        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests",
                templateBody(1000, LocalDate.now().plusDays(3), "Груз")).andExpect(status().isCreated()));
        UUID id = UUID.fromString(created.get("id").asText());

        assertThat(created.get("riskScore").isNull()).isTrue();
        assertThat(created.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(created.get("recommendation").asText()).isEqualTo(NA_ADVICE);
        assertThat(created.get("etaHours").asDouble()).as("ETA не зависит от Intel").isEqualTo(23.75);
        Map<String, Object> row = jdbc.queryForMap("select risk_score, risk_status, status from caravan_request where id = ?", id);
        assertThat(row.get("risk_score")).isNull();
        assertThat(row.get("risk_status")).isEqualTo("NA");
        assertThat(row.get("status")).isEqualTo("DRAFT");
        assertThat(historyRows(id)).hasSize(1);
        RiskAssessment snapshot = latestAssessment(id);
        assertThat(snapshot.getScore()).isNull();
        assertThat(snapshot.getStatus()).isEqualTo("NA");
        assertThat(snapshot.getSegments()).isEmpty();
        assertThat(auditEvents(org, "REQUEST_CREATED")).hasSize(1);
    }

    @Test
    @DisplayName("INT-88 / UC-1 (5б), UC-7 (2б), UC-3 (5б), FR-6, FR-7 — данные Intel старше 24 часов: risk_score рассчитан с признаком STALE, рекомендация сформирована, в реестре пометка об устаревании")
    void marksStaleIntelData() throws Exception {
        TestOrg org = newOrganization();
        stubIntel(WireMock.okJson(threats(STALE_AS_OF, SEG_PRIMM_NIPTON, SEG_NIPTON_NOVAC)));

        UUID id = newRequest(org, 1000);

        JsonNode request = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id).andExpect(status().isOk())).get("request");
        assertThat(request.get("riskStatus").asText()).isEqualTo("STALE");
        assertThat(request.get("riskScore").asInt()).isEqualTo(52);
        assertThat(request.get("recommendation").asText()).isEqualTo(MEDIUM_ADVICE);
        assertThat(jdbc.queryForObject("select risk_status from caravan_request where id = ?", String.class, id))
                .isEqualTo("STALE");
        assertThat(latestAssessment(id).getAsOf()).isEqualTo(STALE_AS_OF);

        JsonNode registry = registry(org.as("DISPATCHER"), "");
        JsonNode entry = rowById(registry, id);
        assertThat(entry.get("riskLevel").asText()).as("уровень риска сохраняется").isEqualTo("MEDIUM");
        assertThat(entry.get("attention")).singleElement().satisfies(flag -> {
            assertThat(flag.get("code").asText()).isEqualTo("RISK_DATA_STALE");
            assertThat(flag.get("label").asText()).isEqualTo("risk_score по устаревшим данным");
        });
        assertThat(registry.get("summary").get("byAttention").get("RISK_DATA_STALE").asInt()).isEqualTo(1);
    }

    // ================================================================== статусы (UC-2)

    @Test
    @DisplayName("INT-89 / UC-2 (2), FR-2, FR-10 — доступные переходы из DRAFT с ролями и причиной блокировки; при критическом риске требуется медик")
    void showsAvailableTransitions() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();
        UUID id = newRequest(org, 0);

        JsonNode info = body(getJson(org.as("GUARD"), "/api/requests/" + id + "/status").andExpect(status().isOk()));

        assertThat(info.get("requestId").asText()).isEqualTo(id.toString());
        assertThat(info.get("status").asText()).isEqualTo("DRAFT");
        assertThat(info.get("statusLabel").asText()).isEqualTo("Черновик");
        assertThat(info.get("terminal").asBoolean()).isFalse();
        JsonNode transitions = info.get("transitions");
        assertThat(transitions).hasSize(2);
        JsonNode ready = transitions.get(0);
        assertThat(ready.get("to").asText()).isEqualTo("READY");
        assertThat(ready.get("toLabel").asText()).isEqualTo("Готов к отправке");
        assertThat(ready.get("action").asText()).isEqualTo("Укомплектовать рейс");
        assertThat(texts(ready.get("roles"))).containsExactly("DISPATCHER");
        assertThat(ready.get("reasonRequired").asBoolean()).isFalse();
        assertThat(ready.get("blockedReason").asText()).isEqualTo("Назначьте обязательные роли: Караван-мастер, Охранник");
        JsonNode cancel = transitions.get(1);
        assertThat(cancel.get("to").asText()).isEqualTo("CANCELLED");
        assertThat(cancel.get("action").asText()).isEqualTo("Отменить заявку");
        assertThat(texts(cancel.get("roles"))).containsExactly("DISPATCHER");
        assertThat(cancel.get("blockedReason").isNull()).isTrue();

        // Goodsprings → New Vegas: угрозы 10 → база 60, груз 20000 → +30 = 90 (критический) — нужен медик.
        Map<String, Object> critical = templateBody(20000, LocalDate.now().plusDays(3), "Ценный груз");
        critical.put("origin", "Goodsprings");
        critical.put("destination", "New Vegas");
        critical.put("routeId", TEMPLATE_GOODSPRINGS_NEW_VEGAS.toString());
        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", critical).andExpect(status().isCreated()));
        assertThat(created.get("riskScore").asInt()).isEqualTo(90);
        assertThat(created.get("recommendation").asText()).isEqualTo(CRITICAL_ADVICE);
        assertThat(created.get("etaHours").asDouble()).isEqualTo(47.5);
        JsonNode criticalInfo = body(getJson(org.as("DISPATCHER"), "/api/requests/" + created.get("id").asText() + "/status")
                .andExpect(status().isOk()));
        assertThat(criticalInfo.get("transitions").get(0).get("blockedReason").asText())
                .isEqualTo("Назначьте обязательные роли: Караван-мастер, Охранник, Полевой медик");

        getJson(foreign.as("DISPATCHER"), "/api/requests/" + id + "/status").andExpect(status().isNotFound());
        getJson(superuser(), "/api/requests/" + id + "/status?organizationId=" + org.id()).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"));
        getJson(null, "/api/requests/" + id + "/status").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("INT-90 / UC-2 (6а), FR-2, FR-9, FR-10 — DRAFT → READY заблокирован без команды, затем без манифеста, затем без припасов (409, статус не меняется); после подготовки — READY, история и аудит")
    void readyIsBlockedUntilTripIsPrepared() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 0);
        String base = "/api/requests/" + id;

        changeStatus(org.as("DISPATCHER"), id, "READY", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Назначьте обязательные роли: Караван-мастер, Охранник"));

        assignCrew(org, id);
        assertThat(readyBlocker(org, id)).isEqualTo("Сохраните груз-манифест с пломбой");
        changeStatus(org.as("DISPATCHER"), id, "READY", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Сохраните груз-манифест с пломбой"));

        saveManifest(org, id);
        assertThat(readyBlocker(org, id)).isEqualTo("Зарезервируйте припасы");
        changeStatus(org.as("DISPATCHER"), id, "READY", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Зарезервируйте припасы"));

        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, id)).isEqualTo("DRAFT");
        assertThat(historyRows(id)).hasSize(1);
        assertThat(auditEvents(org, "REQUEST_STATUS_CHANGED")).isEmpty();

        reserveSupplies(org, id);
        assertThat(readyBlocker(org, id)).isNull();
        JsonNode ready = body(changeStatus(org.as("DISPATCHER"), id, "READY", "Рейс укомплектован")
                .andExpect(status().isOk()));
        assertThat(ready.get("status").asText()).isEqualTo("READY");
        assertThat(ready.get("statusLabel").asText()).isEqualTo("Готов к отправке");
        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, id)).isEqualTo("READY");
        List<Map<String, Object>> history = historyRows(id);
        assertThat(history).hasSize(2);
        assertThat(history.get(1).get("from_status")).isEqualTo("DRAFT");
        assertThat(history.get(1).get("to_status")).isEqualTo("READY");
        assertThat(history.get(1).get("reason")).isEqualTo("Рейс укомплектован");
        assertThat(auditEvents(org, "REQUEST_STATUS_CHANGED")).singleElement().satisfies(e -> {
            assertThat(e.getDetails()).containsEntry("from", "DRAFT").containsEntry("to", "READY");
            assertThat(e.getActor()).isEqualTo("DISPATCHER");
        });

        // В READY заявка ещё на этапе подготовки — ценность груза менять можно.
        putJson(org.as("DISPATCHER"), base + "/cargo-value", Map.of("cargoValueCaps", 5000)).andExpect(status().isOk())
                .andExpect(jsonPath("$.riskScore").value(62));
    }

    static Stream<Arguments> rejectedTransitions() {
        return Stream.of(
                Arguments.of("EN_ROUTE", 409, "Недопустимый переход: «Черновик» → «В пути»"),
                Arguments.of("DELIVERED", 409, "Недопустимый переход: «Черновик» → «Доставлен»"),
                Arguments.of("CLOSED", 409, "Недопустимый переход: «Черновик» → «Закрыт»"),
                Arguments.of("DRAFT", 409, "Заявка уже находится в статусе «Черновик»"),
                Arguments.of("FLYING", 400, "Неизвестный статус заявки: FLYING"),
                Arguments.of("", 400, "Не указан целевой статус"));
    }

    @ParameterizedTest(name = "[{index}] DRAFT → «{0}»: {1}")
    @MethodSource("rejectedTransitions")
    @DisplayName("INT-91 / UC-2 (4а), FR-2 — недопустимый переход — 409, неизвестный или пустой статус — 400; статус и история не меняются")
    void rejectsInvalidTransitions(String target, int expectedStatus, String message) throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);

        changeStatus(org.as("DISPATCHER"), id, target, "Попытка перехода").andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.message").value(message));

        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, id)).isEqualTo("DRAFT");
        assertThat(historyRows(id)).hasSize(1);
        assertThat(auditEvents(org, "REQUEST_STATUS_CHANGED")).isEmpty();
    }

    @Test
    @DisplayName("INT-92 / UC-2 (2а, 8, 9), FR-2, FR-3 — отмена из DRAFT с причиной: история с актором и причиной, аудит; Cancelled финальный — переходов нет, новый переход — 409")
    void cancelsDraftWithReason() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);

        JsonNode cancelled = body(changeStatus(org.as("DISPATCHER"), id, "cancelled", "  Клиент отказался  ")
                .andExpect(status().isOk()));
        assertThat(cancelled.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.get("statusLabel").asText()).isEqualTo("Отменён");
        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, id))
                .isEqualTo("CANCELLED");

        JsonNode history = body(getJson(org.as("GUARD"), "/api/requests/" + id + "/status-history")
                .andExpect(status().isOk()));
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("fromStatus").isNull()).isTrue();
        assertThat(history.get(0).get("toStatus").asText()).isEqualTo("DRAFT");
        assertThat(history.get(0).get("reason").asText()).isEqualTo("Заявка создана");
        JsonNode change = history.get(1);
        assertThat(change.get("fromStatus").asText()).isEqualTo("DRAFT");
        assertThat(change.get("fromLabel").asText()).isEqualTo("Черновик");
        assertThat(change.get("toStatus").asText()).isEqualTo("CANCELLED");
        assertThat(change.get("toLabel").asText()).isEqualTo("Отменён");
        assertThat(change.get("actorRole").asText()).isEqualTo("DISPATCHER");
        assertThat(change.get("actorRoleLabel").asText()).isEqualTo("Диспетчер караванов");
        assertThat(change.get("actorName").asText()).isEqualTo("Диспетчер " + org.name());
        assertThat(change.get("reason").asText()).isEqualTo("Клиент отказался");
        assertThat(change.get("occurredAt").isNull()).isFalse();
        assertThat(historyRows(id)).hasSize(2);

        assertThat(auditEvents(org, "REQUEST_STATUS_CHANGED")).singleElement().satisfies(e -> {
            assertThat(e.getDetails()).containsEntry("from", "DRAFT").containsEntry("to", "CANCELLED")
                    .containsEntry("reason", "Клиент отказался");
        });

        JsonNode info = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id + "/status").andExpect(status().isOk()));
        assertThat(info.get("terminal").asBoolean()).isTrue();
        assertThat(info.get("transitions")).isEmpty();
        changeStatus(org.as("DISPATCHER"), id, "READY", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Статус «Отменён» финальный: переходы из него не предусмотрены"));
        assertThat(historyRows(id)).hasSize(2);
    }

    @Test
    @DisplayName("INT-93 / UC-2 (5а), UC-25, FR-2, FR-24 — права на смену статуса: охранник — 403, неназначенный караван-мастер — 403, назначенный — 409 по роли перехода, чужая организация — 404")
    void statusChangeRespectsRoles() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();
        UUID id = newRequest(org, 0);

        changeStatus(org.as("GUARD"), id, "CANCELLED", null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        changeStatus(org.as("CARAVAN_MASTER"), id, "CANCELLED", null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Действие доступно назначенному караван-мастеру рейса"));

        assignCrew(org, id);
        changeStatus(org.as("CARAVAN_MASTER"), id, "CANCELLED", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        "Роль «Караван-мастер» не может выполнить действие «Отменить заявку». Разрешено: Диспетчер караванов"));

        changeStatus(foreign.as("DISPATCHER"), id, "CANCELLED", null).andExpect(status().isNotFound());
        changeStatus(null, id, "CANCELLED", null).andExpect(status().isUnauthorized());
        getJson(foreign.as("DISPATCHER"), "/api/requests/" + id + "/status-history").andExpect(status().isNotFound());
        getJson(superuser(), "/api/requests/" + id + "/status-history?organizationId=" + org.id())
                .andExpect(status().isOk());
        getJson(null, "/api/requests/" + id + "/status-history").andExpect(status().isUnauthorized());

        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, id)).isEqualTo("DRAFT");
        assertThat(historyRows(id)).hasSize(1);
        assertThat(auditEvents(org, "REQUEST_STATUS_CHANGED")).isEmpty();
    }

    // ================================================================== реестр (UC-3, UC-4)

    @Test
    @DisplayName("INT-94 / UC-3, FR-1, FR-24, FR-25 — реестр по умолчанию: срез активных своей организации, поля строки, сводка; пустой реестр; чужая организация — 403, без сессии — 401")
    void registryShowsActiveSliceOfOwnOrganization() throws Exception {
        TestOrg org = newOrganization();
        TestOrg foreign = newOrganization();

        JsonNode empty = registry(org.as("DISPATCHER"), "");
        assertThat(empty.get("rows")).isEmpty();
        assertThat(empty.get("summary").get("scopeTotal").asInt()).isZero();

        UUID medium = newRequest(org, 0);
        UUID high = newRequest(org, 20000);
        newRequest(foreign, 1000);

        JsonNode registry = registry(org.as("DISPATCHER"), "");
        assertThat(registry.get("organizationId").asText()).isEqualTo(org.id().toString());
        assertThat(registry.get("scope").asText()).isEqualTo("ACTIVE");
        assertThat(registry.get("scopeLabel").asText()).isEqualTo("Активные");
        assertThat(registry.get("sort").asText()).isEqualTo("CREATED_DESC");
        assertThat(registry.get("limit").asInt()).isEqualTo(200);
        assertThat(registry.get("shown").asInt()).isEqualTo(2);
        assertThat(registry.get("truncated").asBoolean()).isFalse();
        assertThat(ids(registry.get("rows"))).containsExactly(high.toString(), medium.toString());

        JsonNode row = rowById(registry, high);
        assertThat(row.get("routeCode").asText()).isEqualTo(routeCode(TEMPLATE_PRIMM_NOVAC));
        assertThat(row.get("routeName").asText()).isEqualTo("Primm -> Novac");
        assertThat(row.get("cargoValueCaps").asInt()).isEqualTo(20000);
        assertThat(row.get("etaHours").asDouble()).isEqualTo(23.75);
        assertThat(row.get("riskScore").asInt()).isEqualTo(72);
        assertThat(row.get("riskLevel").asText()).isEqualTo("HIGH");
        assertThat(row.get("riskLevelLabel").asText()).isEqualTo("Высокий");
        assertThat(row.get("recommendation").asText()).isEqualTo(HIGH_ADVICE);
        assertThat(row.get("status").asText()).isEqualTo("DRAFT");
        assertThat(row.get("statusLabel").asText()).isEqualTo("Черновик");
        assertThat(row.get("terminal").asBoolean()).isFalse();
        assertThat(row.get("lastStatusActorRole").asText()).isEqualTo("DISPATCHER");
        assertThat(row.get("lastStatusActorRoleLabel").asText()).isEqualTo("Диспетчер караванов");
        assertThat(row.get("lastStatusReason").asText()).isEqualTo("Заявка создана");
        assertThat(row.get("lastStatusChangeAt").isNull()).isFalse();
        assertThat(row.get("attention")).isEmpty();
        assertThat(rowById(registry, medium).get("riskLevel").asText()).isEqualTo("MEDIUM");

        JsonNode summary = registry.get("summary");
        assertThat(summary.get("active").asInt()).isEqualTo(2);
        assertThat(summary.get("completed").asInt()).isZero();
        assertThat(summary.get("scopeTotal").asInt()).isEqualTo(2);
        assertThat(fieldNames(summary.get("byStatus"))).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELAYED", "DELIVERED");
        assertThat(summary.get("byStatus").get("DRAFT").asInt()).isEqualTo(2);
        assertThat(fieldNames(summary.get("byRiskLevel"))).containsExactly("UNKNOWN", "LOW", "MEDIUM", "HIGH", "CRITICAL");
        assertThat(summary.get("byRiskLevel").get("MEDIUM").asInt()).isEqualTo(1);
        assertThat(summary.get("byRiskLevel").get("HIGH").asInt()).isEqualTo(1);
        assertThat(summary.get("attentionTotal").asInt()).isZero();

        // Любая роль организации видит активный срез; суперпользователь — выбранной организации.
        assertThat(ids(registry(org.as("GUARD"), "").get("rows"))).containsExactly(high.toString(), medium.toString());
        assertThat(ids(registry(superuser(), "?organizationId=" + org.id()).get("rows")))
                .containsExactly(high.toString(), medium.toString());

        getJson(org.as("DISPATCHER"), "/api/requests/registry?organizationId=" + foreign.id())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(FOREIGN_ORG));
        getJson(null, "/api/requests/registry").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("INT-95 / UC-3 (9б), UC-4, FR-4 — архив завершённых рейсов: только диспетчер и суперпользователь, поиск query по полям рейса, сводка не меняется")
    void archiveIsForDispatcherWithSearch() throws Exception {
        TestOrg org = newOrganization();
        String token = unique("medicine");
        UUID medicines = createRequest(org, templateBody(1000, LocalDate.now().plusDays(3), "Ящики: " + token));
        UUID ammo = createRequest(org, templateBody(1000, LocalDate.now().plusDays(4), "Патроны"));
        UUID active = newRequest(org, 1000);
        changeStatus(org.as("DISPATCHER"), medicines, "CANCELLED", "Отмена 1").andExpect(status().isOk());
        changeStatus(org.as("DISPATCHER"), ammo, "CANCELLED", "Отмена 2").andExpect(status().isOk());

        JsonNode archive = registry(org.as("DISPATCHER"), "?scope=COMPLETED");
        assertThat(archive.get("scope").asText()).isEqualTo("COMPLETED");
        assertThat(archive.get("scopeLabel").asText()).isEqualTo("Архив");
        assertThat(ids(archive.get("rows"))).containsExactlyInAnyOrder(medicines.toString(), ammo.toString())
                .doesNotContain(active.toString());
        archive.get("rows").forEach(r -> assertThat(r.get("terminal").asBoolean()).isTrue());
        JsonNode summary = archive.get("summary");
        assertThat(summary.get("active").asInt()).isEqualTo(1);
        assertThat(summary.get("completed").asInt()).isEqualTo(2);
        assertThat(summary.get("scopeTotal").asInt()).isEqualTo(2);
        assertThat(fieldNames(summary.get("byStatus"))).containsExactly("CLOSED", "CANCELLED");
        assertThat(summary.get("byStatus").get("CANCELLED").asInt()).isEqualTo(2);

        JsonNode found = registry(org.as("DISPATCHER"), "?scope=COMPLETED&query=" + token.toUpperCase(Locale.ROOT));
        assertThat(ids(found.get("rows"))).containsExactly(medicines.toString());
        assertThat(found.get("summary").get("scopeTotal").asInt()).isEqualTo(2);
        JsonNode nothing = registry(org.as("DISPATCHER"), "?scope=COMPLETED&query=" + unique("absent"));
        assertThat(nothing.get("rows")).isEmpty();
        assertThat(nothing.get("summary").get("completed").asInt()).isEqualTo(2);

        assertThat(ids(registry(superuser(), "?scope=COMPLETED&organizationId=" + org.id()).get("rows"))).hasSize(2);
        for (String role : List.of("WAREHOUSE_KEEPER", "CARAVAN_MASTER", "GUARD", "MEDIC")) {
            getJson(org.as(role), "/api/requests/registry?scope=COMPLETED").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
    }

    @Test
    @DisplayName("INT-96 / UC-3 (7, 8, 8а), FR-1 — фильтры реестра status, riskLevel, attentionOnly применяются к строкам, сводка по срезу не меняется")
    void registryFiltersRows() throws Exception {
        TestOrg org = newOrganization();
        UUID medium = newRequest(org, 0);
        UUID high = newRequest(org, 20000);
        stubIntel(WireMock.serverError());
        UUID unknown = newRequest(org, 1000);

        JsonNode byHigh = registry(org.as("DISPATCHER"), "?riskLevel=HIGH");
        assertThat(ids(byHigh.get("rows"))).containsExactly(high.toString());
        assertThat(byHigh.get("summary").get("scopeTotal").asInt()).isEqualTo(3);
        assertThat(byHigh.get("summary").get("byRiskLevel").get("UNKNOWN").asInt()).isEqualTo(1);
        assertThat(byHigh.get("summary").get("byRiskLevel").get("MEDIUM").asInt()).isEqualTo(1);
        assertThat(byHigh.get("summary").get("byRiskLevel").get("HIGH").asInt()).isEqualTo(1);

        assertThat(ids(registry(org.as("DISPATCHER"), "?riskLevel=high&riskLevel=UNKNOWN").get("rows")))
                .containsExactly(unknown.toString(), high.toString());

        JsonNode attention = registry(org.as("DISPATCHER"), "?attentionOnly=true");
        assertThat(ids(attention.get("rows"))).containsExactly(unknown.toString());
        assertThat(attention.get("rows").get(0).get("attention")).singleElement().satisfies(flag -> {
            assertThat(flag.get("code").asText()).isEqualTo("RISK_RECALCULATION_REQUIRED");
            assertThat(flag.get("label").asText()).isEqualTo("Требует пересчёта risk_score");
        });
        assertThat(attention.get("summary").get("attentionTotal").asInt()).isEqualTo(1);
        assertThat(attention.get("summary").get("scopeTotal").asInt()).isEqualTo(3);

        assertThat(ids(registry(org.as("DISPATCHER"), "?status=DRAFT").get("rows")))
                .containsExactly(unknown.toString(), high.toString(), medium.toString());
        JsonNode noMatch = registry(org.as("DISPATCHER"), "?status=READY");
        assertThat(noMatch.get("rows")).isEmpty();
        assertThat(noMatch.get("shown").asInt()).isZero();
        assertThat(noMatch.get("summary").get("scopeTotal").asInt()).isEqualTo(3);
    }

    @Test
    @DisplayName("INT-97 / UC-3 (7), UC-4, FR-1, FR-4 — сортировки реестра: по созданию, по дате отправки, по риску («Н/Д» в конце), по последней смене статуса")
    void registrySortsRows() throws Exception {
        TestOrg org = newOrganization();
        LocalDate today = LocalDate.now();
        UUID a = createRequest(org, templateBody(0, today.plusDays(10), "A"));      // 42
        UUID b = createRequest(org, templateBody(20000, today.plusDays(3), "B"));   // 72
        UUID c = createRequest(org, templateBody(5000, today.plusDays(7), "C"));    // 62
        stubIntel(WireMock.serverError());
        UUID d = createRequest(org, templateBody(1000, today.plusDays(5), "D"));    // Н/Д

        assertThat(ids(registry(org.as("DISPATCHER"), "").get("rows")))
                .containsExactly(d.toString(), c.toString(), b.toString(), a.toString());
        assertThat(ids(registry(org.as("DISPATCHER"), "?sort=DEPARTURE_ASC").get("rows")))
                .containsExactly(b.toString(), d.toString(), c.toString(), a.toString());
        JsonNode byRisk = registry(org.as("DISPATCHER"), "?sort=risk_desc");
        assertThat(byRisk.get("sort").asText()).isEqualTo("RISK_DESC");
        assertThat(ids(byRisk.get("rows"))).containsExactly(b.toString(), c.toString(), a.toString(), d.toString());

        // Архив: созданы A раньше B, отменены B раньше A.
        changeStatus(org.as("DISPATCHER"), b, "CANCELLED", "Первая отмена").andExpect(status().isOk());
        changeStatus(org.as("DISPATCHER"), a, "CANCELLED", "Вторая отмена").andExpect(status().isOk());
        assertThat(ids(registry(org.as("DISPATCHER"), "?scope=COMPLETED").get("rows")))
                .containsExactly(b.toString(), a.toString());
        JsonNode byChange = registry(org.as("DISPATCHER"), "?scope=COMPLETED&sort=STATUS_CHANGED_DESC");
        assertThat(byChange.get("sort").asText()).isEqualTo("STATUS_CHANGED_DESC");
        assertThat(ids(byChange.get("rows"))).containsExactly(a.toString(), b.toString());
        assertThat(byChange.get("rows").get(0).get("lastStatusReason").asText()).isEqualTo("Вторая отмена");
    }

    @Test
    @DisplayName("INT-98 / UC-3, FR-1 — размер выборки реестра: границы 1 и 1000 допустимы, признак truncated; 0 и 1001 — 400")
    void registryLimitBoundaries() throws Exception {
        TestOrg org = newOrganization();
        newRequest(org, 1000);
        UUID newest = newRequest(org, 1000);

        JsonNode one = registry(org.as("DISPATCHER"), "?limit=1");
        assertThat(one.get("limit").asInt()).isEqualTo(1);
        assertThat(one.get("shown").asInt()).isEqualTo(1);
        assertThat(one.get("truncated").asBoolean()).isTrue();
        assertThat(ids(one.get("rows"))).containsExactly(newest.toString());
        assertThat(one.get("summary").get("scopeTotal").asInt()).isEqualTo(2);

        JsonNode exact = registry(org.as("DISPATCHER"), "?limit=2");
        assertThat(exact.get("shown").asInt()).isEqualTo(2);
        assertThat(exact.get("truncated").asBoolean()).isFalse();

        JsonNode max = registry(org.as("DISPATCHER"), "?limit=1000");
        assertThat(max.get("limit").asInt()).isEqualTo(1000);
        assertThat(max.get("shown").asInt()).isEqualTo(2);
        assertThat(max.get("truncated").asBoolean()).isFalse();

        for (int limit : new int[]{0, 1001}) {
            getJson(org.as("DISPATCHER"), "/api/requests/registry?limit=" + limit).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Недопустимый размер выборки: «" + limit
                            + "». Допустимо от 1 до 1000"));
        }
    }

    static Stream<Arguments> invalidRegistryParameters() {
        UUID unknownOrg = UUID.randomUUID();
        return Stream.of(
                Arguments.of("неизвестный срез", "?scope=FOO", false, "Неизвестный срез реестра: «FOO»"),
                Arguments.of("неизвестная сортировка", "?sort=SIDEWAYS", false,
                        "Неизвестный порядок сортировки реестра: «SIDEWAYS»"),
                Arguments.of("финальный статус в активном срезе", "?status=CANCELLED", false,
                        "Статус «Отменён» не входит в срез «Активные»"),
                Arguments.of("активный статус в архиве", "?scope=COMPLETED&status=DRAFT", false,
                        "Статус «Черновик» не входит в срез «Архив»"),
                Arguments.of("неизвестный статус", "?status=FLYING", false, "Неизвестный статус заявки: FLYING"),
                Arguments.of("неизвестный уровень риска", "?riskLevel=EXTREME", false,
                        "Неизвестный уровень риска: «EXTREME»"),
                Arguments.of("limit не число", "?limit=abc", false, "Недопустимое значение параметра «limit»: «abc»"),
                Arguments.of("attentionOnly не логическое", "?attentionOnly=maybe", false,
                        "Недопустимое значение параметра «attentionOnly»: «maybe»"),
                Arguments.of("organizationId не UUID", "?organizationId=not-a-uuid", false,
                        "Недопустимое значение параметра «organizationId»: «not-a-uuid»"),
                Arguments.of("поиск в активном срезе", "?query=Primm", false, SEARCH_ONLY_IN_ARCHIVE),
                Arguments.of("поиск длиннее 200 символов", "?scope=COMPLETED&query=" + "x".repeat(201), false,
                        SEARCH_ONLY_IN_ARCHIVE),
                Arguments.of("суперпользователь без организации", "", true, SUPERUSER_NEEDS_ORG),
                Arguments.of("суперпользователь с несуществующей организацией", "?organizationId=" + unknownOrg, true,
                        "Организация не найдена: «" + unknownOrg + "»"));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("invalidRegistryParameters")
    @DisplayName("INT-99 / UC-3, UC-4 (4а), FR-4 — неверные параметры реестра (срез, сортировка, статус, уровень риска, limit, UUID организации, поиск вне архива) — 400 с пояснением")
    void rejectsInvalidRegistryParameters(String label, String query, boolean asSuperuser, String message)
            throws Exception {
        MockHttpSession session = asSuperuser ? superuser() : newOrganization().as("DISPATCHER");

        getJson(session, "/api/requests/registry" + query).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(message));
    }

    // ================================================================== помощники

    private static Map<String, Object> seg(String from, String to, Double km) {
        Map<String, Object> segment = new LinkedHashMap<>();
        segment.put("fromCode", from);
        segment.put("toCode", to);
        segment.put("distanceKm", km);
        return segment;
    }

    private static String threats(String asOf, String... segments) {
        return "{\"asOf\":\"" + asOf + "\",\"segments\":[" + String.join(",", segments) + "]}";
    }

    /** Тело создания заявки «Primm → Novac» по шаблону (CreateRequest), отправление в 08:00. */
    private static Map<String, Object> templateBody(int caps, LocalDate departure, String description) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("origin", "Primm");
        payload.put("destination", "Novac");
        payload.put("departureDate", departure.toString());
        payload.put("cargoDescription", description);
        payload.put("cargoValueCaps", caps);
        payload.put("routeId", TEMPLATE_PRIMM_NOVAC.toString());
        payload.put("departureTime", "08:00");
        return payload;
    }

    /** Тело создания заявки «Primm → Novac» с ручным маршрутом. */
    private static Map<String, Object> manualBody(List<Map<String, Object>> segments, String routeName, int caps) {
        Map<String, Object> payload = templateBody(caps, LocalDate.now().plusDays(3), "Груз по ручному маршруту");
        payload.remove("routeId");
        payload.put("segments", segments);
        if (routeName != null) {
            payload.put("routeName", routeName);
        }
        return payload;
    }

    private UUID createRequest(TestOrg org, Map<String, Object> payload) throws Exception {
        return UUID.fromString(body(postJson(org.as("DISPATCHER"), "/api/requests", payload)
                .andExpect(status().isCreated())).get("id").asText());
    }

    private ResultActions putJson(MockHttpSession session, String url, Object payload) throws Exception {
        var request = put(url).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload));
        return mvc.perform(session == null ? request : request.session(session));
    }

    private ResultActions changeStatus(MockHttpSession session, UUID id, String target, String reason) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetStatus", target);
        payload.put("reason", reason);
        return postJson(session, "/api/requests/" + id + "/status", payload);
    }

    /** blockedReason перехода в READY из GET /status (null — переход не заблокирован). */
    private String readyBlocker(TestOrg org, UUID id) throws Exception {
        JsonNode info = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id + "/status").andExpect(status().isOk()));
        for (JsonNode transition : info.get("transitions")) {
            if ("READY".equals(transition.get("to").asText())) {
                JsonNode reason = transition.get("blockedReason");
                return reason == null || reason.isNull() ? null : reason.asText();
            }
        }
        throw new AssertionError("Переход в READY не предложен");
    }

    /** UC-9: караван-мастер и охранник организации назначаются на рейс (PUT /team). */
    private void assignCrew(TestOrg org, UUID id) throws Exception {
        List<Map<String, Object>> team = List.of(
                Map.of("role", "CARAVAN_MASTER", "userId", org.userId("CARAVAN_MASTER").toString(), "extraGuard", false),
                Map.of("role", "GUARD", "userId", org.userId("GUARD").toString(), "extraGuard", false));
        putJson(org.as("DISPATCHER"), "/api/requests/" + id + "/team", team).andExpect(status().isOk());
    }

    /** UC-11: груз-манифест из одной позиции с пломбой (PUT /manifest под кладовщиком). */
    private void saveManifest(TestOrg org, UUID id) throws Exception {
        Map<String, Object> manifest = Map.of("note", "Манифест INT-90", "items", List.of(Map.of("name", "Ящики с консервами",
                "quantity", 10, "unit", "шт", "packaging", "ящик", "sealCode", "SEAL-090")));
        putJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + id + "/manifest", manifest).andExpect(status().isOk());
    }

    /** UC-13: приём воды на склад и резерв на рейс под кладовщиком. */
    private void reserveSupplies(TestOrg org, UUID id) throws Exception {
        String base = "/api/requests/" + id;
        postJson(org.as("WAREHOUSE_KEEPER"), base + "/supplies/receipts", Map.of("kind", "WATER", "quantity", 50))
                .andExpect(status().is2xxSuccessful());
        putJson(org.as("WAREHOUSE_KEEPER"), base + "/supplies", List.of(Map.of("kind", "WATER", "quantity", 10)))
                .andExpect(status().isOk());
    }

    private void stubIntel(ResponseDefinitionBuilder response) {
        EXTERNAL.stubFor(WireMock.get(WireMock.urlPathEqualTo("/threats")).atPriority(1).willReturn(response));
    }

    private JsonNode registry(MockHttpSession session, String query) throws Exception {
        return body(getJson(session, "/api/requests/registry" + query).andExpect(status().isOk()));
    }

    private int requestsOf(TestOrg org) {
        return jdbc.queryForObject("select count(*) from caravan_request where organization_id = ?", Integer.class, org.id());
    }

    private int routesOf(TestOrg org) {
        return jdbc.queryForObject("select count(*) from route where organization_id = ?", Integer.class, org.id());
    }

    private String routeCode(UUID routeId) {
        return jdbc.queryForObject("select code from route where id = ?", String.class, routeId);
    }

    private List<Map<String, Object>> historyRows(UUID requestId) {
        return jdbc.queryForList("select from_status, to_status, actor_role, actor_name, reason"
                + " from request_status_history where request_id = ? order by occurred_at", requestId);
    }

    private List<RiskAssessment> assessments(UUID requestId) {
        return mongo.find(Query.query(Criteria.where("requestId").is(requestId)), RiskAssessment.class);
    }

    private RiskAssessment latestAssessment(UUID requestId) {
        return assessments(requestId).stream().max(Comparator.comparing(RiskAssessment::getComputedAt)).orElseThrow();
    }

    private List<AuditEvent> auditEvents(TestOrg org, String type) {
        return mongo.find(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }

    private static List<String> ids(JsonNode array) {
        List<String> result = new ArrayList<>();
        array.forEach(node -> result.add(node.get("id").asText()));
        return result;
    }

    private static List<String> texts(JsonNode array) {
        List<String> result = new ArrayList<>();
        array.forEach(node -> result.add(node.asText()));
        return result;
    }

    private static List<String> fieldNames(JsonNode object) {
        List<String> result = new ArrayList<>();
        object.fieldNames().forEachRemaining(result::add);
        return result;
    }

    private static List<String> attentionCodes(JsonNode row) {
        List<String> result = new ArrayList<>();
        row.get("attention").forEach(flag -> result.add(flag.get("code").asText()));
        return result;
    }

    private static List<String> segmentChain(JsonNode segments) {
        List<String> result = new ArrayList<>();
        segments.forEach(s -> result.add(s.get("fromCode").asText() + "-" + s.get("toCode").asText() + ":"
                + s.get("distanceKm").asDouble()));
        return result;
    }

    private static JsonNode routeById(JsonNode routes, UUID id) {
        for (JsonNode route : routes) {
            if (id.toString().equals(route.get("id").asText())) {
                return route;
            }
        }
        throw new AssertionError("Маршрут " + id + " не найден в справочнике");
    }

    private static JsonNode rowById(JsonNode registry, UUID id) {
        for (JsonNode row : registry.get("rows")) {
            if (id.toString().equals(row.get("id").asText())) {
                return row;
            }
        }
        throw new AssertionError("Рейс " + id + " не найден в реестре");
    }
}

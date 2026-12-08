package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-130…INT-169: выездные операции рейса (UC-15…UC-20, UC-24, FR-15…FR-21) через TripOperationsController —
 * обзор рейса, этапы LOADED/DEPARTED, контрольные точки, КПП и пошлины NCR, инциденты, уведомления диспетчера,
 * запросы помощи и приёмка груза. Идемпотентность по eventId, откат и отказы NCR/Intel проверяются в
 * TransactionIntegrityIntegrationTest и ExternalSystemsIntegrationTest.
 */
class TripOperationsIntegrationTest extends TripIntegrationTestBase {

    /** КПП маршрута «Primm → Novac» (контрольная точка NOVAC); тариф заглушки NCR — 120 CAPS. */
    private static final String ROUTE_GATE = "CAMP_SEARCHLIGHT";
    /** КПП New Vegas — не принадлежит маршруту «Primm → Novac». */
    private static final String FOREIGN_GATE = "HOOVER_DAM";

    @Autowired
    private MongoTemplate mongo;

    // ================================================================== обзор рейса

    @Test
    @DisplayName("INT-130 / UC-16, UC-17, UC-18, FR-18 — обзор рейса в пути: точки маршрута по порядку, КПП только своего "
            + "маршрута, журнал событий; приёмка ещё недоступна")
    void overviewShowsRoutePointsGatesAndEvents() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);

        JsonNode overview = body(getJson(master(org, requestId), operationsUrl(requestId)).andExpect(status().isOk()));

        JsonNode points = overview.get("points");
        assertThat(points).hasSize(2);
        assertThat(points.get(0).get("position").asInt()).isEqualTo(1);
        assertThat(points.get(0).get("code").asText()).isEqualTo("NIPTON");
        assertThat(points.get(0).get("name").asText()).isEqualTo("Nipton");
        assertThat(points.get(1).get("position").asInt()).isEqualTo(2);
        assertThat(points.get(1).get("code").asText()).isEqualTo("NOVAC");
        assertThat(points.get(1).get("name").asText()).isEqualTo("Novac");
        JsonNode gates = overview.get("gates");
        assertThat(gates).hasSize(1);
        assertThat(gates.get(0).get("code").asText()).isEqualTo(ROUTE_GATE);
        assertThat(gates.get(0).get("name").asText()).isEqualTo("Camp Searchlight");
        assertThat(gates.get(0).get("checkpointCode").asText()).isEqualTo("NOVAC");
        assertThat(kinds(overview.get("events"))).containsExactly("LOADED", "DEPARTED");
        assertThat(overview.get("recoveries")).isEmpty();
        assertThat(overview.get("reception").isNull()).isTrue();
        assertThat(overview.get("mayReceive").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("INT-131 / UC-15, FR-16, FR-17 — признак mayReceive после доставки: у кладовщика и назначенного караван-мастера "
            + "есть, у диспетчера и охраны нет; после приёмки — ни у кого, в обзоре виден результат приёмки")
    void mayReceiveDependsOnRoleAndReception() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = deliveredRequest(org);

        assertThat(mayReceive(org.as("WAREHOUSE_KEEPER"), requestId)).isTrue();
        assertThat(mayReceive(master(org, requestId), requestId)).isTrue();
        assertThat(mayReceive(org.as("DISPATCHER"), requestId)).isFalse();
        assertThat(mayReceive(org.as("GUARD"), requestId)).isFalse();

        receive(org, requestId, DEFAULT_SEAL);

        assertThat(mayReceive(org.as("WAREHOUSE_KEEPER"), requestId)).isFalse();
        assertThat(mayReceive(master(org, requestId), requestId)).isFalse();
        JsonNode reception = body(getJson(org.as("DISPATCHER"), operationsUrl(requestId)).andExpect(status().isOk()))
                .get("reception");
        assertThat(reception.get("matches").asBoolean()).isTrue();
        assertThat(reception.get("actorId").asText()).isEqualTo(org.userId("WAREHOUSE_KEEPER").toString());
    }

    @Test
    @DisplayName("INT-132 / UC-16, FR-24 — обзор рейса читают диспетчер, кладовщик и назначенный охранник; полевой сотрудник, "
            + "не назначенный на рейс (охранник, караван-мастер), получает 403")
    void overviewIsHiddenFromUnassignedCrew() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession strayGuard = unassignedStaff(org, "GUARD");
        MockHttpSession strayMaster = unassignedStaff(org, "CARAVAN_MASTER");

        getJson(org.as("DISPATCHER"), operationsUrl(requestId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.points.length()").value(2));
        getJson(org.as("WAREHOUSE_KEEPER"), operationsUrl(requestId)).andExpect(status().isOk());
        getJson(org.as("GUARD"), operationsUrl(requestId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.mayReceive").value(false));
        getJson(strayGuard, operationsUrl(requestId)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        getJson(strayMaster, operationsUrl(requestId)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }

    @Test
    @DisplayName("INT-133 / FR-24, FR-25 — изоляция обзора рейса: чужая организация и несуществующий рейс — 404, подмена "
            + "organizationId — 403; суперпользователь без организации — 400, с организацией — 200")
    void overviewRespectsOrganizationIsolation() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = readyRequest(org);

        getJson(other.as("DISPATCHER"), operationsUrl(requestId)).andExpect(status().isNotFound());
        getJson(org.as("DISPATCHER"), operationsUrl(UUID.randomUUID())).andExpect(status().isNotFound());
        getJson(org.as("DISPATCHER"), operationsUrl(requestId) + "?organizationId=" + other.id())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        MockHttpSession admin = superuser();
        getJson(admin, operationsUrl(requestId)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());
        getJson(admin, operationsUrl(requestId) + "?organizationId=" + org.id()).andExpect(status().isOk())
                .andExpect(jsonPath("$.points.length()").value(2)).andExpect(jsonPath("$.mayReceive").value(false));
    }

    @Test
    @DisplayName("INT-134 / UC-25, FR-26 — без сессии каждый метод выездных операций отвечает 401 UNAUTHENTICATED")
    void everyOperationRequiresSession() throws Exception {
        UUID requestId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String base = "/api/requests/" + requestId;
        List<ResultActions> calls = List.of(
                getJson(null, "/api/requests/incident-notices"),
                getJson(null, base + "/operations"),
                postJson(null, base + "/events", eventBody("LOADED", now())),
                getJson(null, base + "/ncr/tolls/" + ROUTE_GATE),
                putJson(null, base + "/events/" + eventId + "/toll", gateInput(ROUTE_GATE, "120", "CAPS", null)),
                postJson(null, base + "/incidents/" + eventId + "/recovery", Map.of("kind", "SUPPORT", "detail", "Подмога")),
                postJson(null, base + "/reception", receptionBody(List.of(10, 5), true, DEFAULT_SEAL, "")));
        for (ResultActions call : calls) {
            call.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        }
    }

    // ================================================================== этапы LOADED / DEPARTED

    @Test
    @DisplayName("INT-135 / UC-16, FR-18, FR-3 — загрузка в READY сохраняется без смены статуса, выход переводит READY → EN_ROUTE "
            + "с историей от имени караван-мастера и аудитом")
    void loadingAndDepartureAreRecorded() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        String masterId = org.userId("CARAVAN_MASTER").toString();
        OffsetDateTime at = now();

        UUID loadedId = UUID.randomUUID();
        JsonNode loaded = body(postJson(master, eventsUrl(requestId), eventBody(loadedId, "LOADED", at.minusMinutes(2),
                Map.of("note", "Погрузка завершена"))).andExpect(status().isOk()));
        assertThat(loaded.get("eventId").asText()).isEqualTo(loadedId.toString());
        assertThat(loaded.get("kind").asText()).isEqualTo("LOADED");
        assertThat(loaded.get("actorId").asText()).isEqualTo(masterId);
        assertThat(loaded.get("latitude").asDouble()).isEqualTo(PRIMM_LAT);
        assertThat(loaded.get("longitude").asDouble()).isEqualTo(PRIMM_LON);
        assertThat(loaded.get("note").asText()).isEqualTo("Погрузка завершена");
        assertThat(OffsetDateTime.parse(loaded.get("occurredAt").asText()).isEqual(at.minusMinutes(2))).isTrue();
        assertThat(statusOf(org, requestId)).isEqualTo("READY");

        UUID departedId = UUID.randomUUID();
        JsonNode departed = body(postJson(master, eventsUrl(requestId),
                eventBody(departedId, "DEPARTED", at.minusMinutes(1), Map.of())).andExpect(status().isOk()));
        assertThat(departed.get("kind").asText()).isEqualTo("DEPARTED");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");

        assertThat(jdbc.queryForList("select event_id::text from trip_field_event where request_id = ? order by sequence_no",
                String.class, requestId)).containsExactly(loadedId.toString(), departedId.toString());
        assertThat(jdbc.queryForList("select distinct actor_id::text from trip_field_event where request_id = ?",
                String.class, requestId)).containsExactly(masterId);
        Map<String, Object> history = jdbc.queryForMap("select from_status, actor_role from request_status_history "
                + "where request_id = ? and to_status = 'EN_ROUTE'", requestId);
        assertThat(history).containsEntry("from_status", "READY").containsEntry("actor_role", "CARAVAN_MASTER");
        assertThat(auditTypes(org)).contains("TRIP_LOADED", "TRIP_DEPARTED");
        List<AuditEvent> departures = statusAudits(org, "EN_ROUTE");
        assertThat(departures).hasSize(1);
        assertThat(departures.get(0).getActor()).isEqualTo("CARAVAN_MASTER");
        assertThat(departures.get(0).getDetails()).containsEntry("from", "READY");
    }

    @Test
    @DisplayName("INT-136 / UC-16, FR-18 — порядок этапов: выход без загрузки, выход раньше загрузки и повторная загрузка "
            + "отклоняются 409, рейс остаётся READY")
    void stageOrderIsEnforced() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();

        postJson(master, eventsUrl(requestId), eventBody("DEPARTED", at)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").isNotEmpty());
        postJson(master, eventsUrl(requestId), eventBody("LOADED", at.minusMinutes(1))).andExpect(status().isOk());
        postJson(master, eventsUrl(requestId), eventBody("DEPARTED", at.minusMinutes(5))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").isNotEmpty());
        postJson(master, eventsUrl(requestId), eventBody("LOADED", at)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").isNotEmpty());

        assertThat(countEvents(requestId, "LOADED")).isEqualTo(1);
        assertThat(countEvents(requestId, "DEPARTED")).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("select count(*) from request_status_history where request_id = ? "
                + "and to_status = 'EN_ROUTE'", Integer.class, requestId)).isZero();
        assertThat(auditTypes(org).stream().filter("TRIP_LOADED"::equals).count()).isEqualTo(1);
        assertThat(auditTypes(org)).doesNotContain("TRIP_DEPARTED");
        assertThat(statusAudits(org, "EN_ROUTE")).isEmpty();
    }

    @Test
    @DisplayName("INT-137 / UC-16, UC-17, UC-18, UC-19, FR-18 — событие в неподходящем статусе рейса отклоняется 409: загрузка "
            + "в DRAFT, КТ/КПП/инцидент в READY, повторные загрузка и выход в EN_ROUTE")
    void eventsRequireApplicableStatus() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        prepareTeam(org, requestId);
        MockHttpSession master = master(org, requestId);

        postJson(master, eventsUrl(requestId), eventBody("LOADED", now())).andExpect(status().isConflict());
        assertThat(statusOf(org, requestId)).isEqualTo("DRAFT");

        prepareManifest(org, requestId, DEFAULT_SEAL);
        prepareSupplies(org, requestId);
        changeStatus(org.as("DISPATCHER"), requestId, "READY", "Рейс укомплектован");
        postJson(master, eventsUrl(requestId), checkpointEvent(1, now())).andExpect(status().isConflict());
        postJson(master, eventsUrl(requestId), gateEvent(gateInput(ROUTE_GATE, null, null, null)))
                .andExpect(status().isConflict());
        postJson(master, eventsUrl(requestId), incidentEvent(incident("ATTACK", "LOW", "Выстрелы у склада", List.of())))
                .andExpect(status().isConflict());
        assertThat(statusOf(org, requestId)).isEqualTo("READY");

        depart(org, requestId);
        postJson(master, eventsUrl(requestId), eventBody("LOADED", now())).andExpect(status().isConflict());
        postJson(master, eventsUrl(requestId), eventBody("DEPARTED", now())).andExpect(status().isConflict());

        assertThat(countEvents(requestId, "LOADED")).isEqualTo(1);
        assertThat(countEvents(requestId, "DEPARTED")).isEqualTo(1);
        assertThat(countEvents(requestId, "CHECKPOINT")).isZero();
        assertThat(countEvents(requestId, "GATE")).isZero();
        assertThat(countEvents(requestId, "INCIDENT")).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
    }

    @Test
    @DisplayName("INT-138 / UC-16, FR-18 — событие без идентификатора, типа, времени, с некорректными координатами, неизвестным "
            + "типом или примечанием длиннее 2000 символов отклоняется 400 и не сохраняется")
    void eventInputIsValidated() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);

        for (String field : List.of("eventId", "kind", "occurredAt", "latitude", "longitude")) {
            Map<String, Object> event = eventBody("LOADED", now());
            event.remove(field);
            postJson(master, eventsUrl(requestId), event).andExpect(status().isBadRequest());
        }
        postJson(master, eventsUrl(requestId), eventBody(UUID.randomUUID(), "LOADED", now(), Map.of("latitude", 91.0)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        postJson(master, eventsUrl(requestId), eventBody(UUID.randomUUID(), "LOADED", now(), Map.of("longitude", -180.5)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        postJson(master, eventsUrl(requestId), eventBody("TELEPORT", now())).andExpect(status().isBadRequest());
        postJson(master, eventsUrl(requestId), eventBody(UUID.randomUUID(), "LOADED", now(), Map.of("note", "x".repeat(2001))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());

        assertThat(countAllEvents(requestId)).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("READY");
        assertThat(auditTypes(org)).doesNotContain("TRIP_LOADED");
    }

    @Test
    @DisplayName("INT-139 / UC-16, FR-18, FR-24 — этапы рейса фиксирует только назначенный караван-мастер: диспетчер, кладовщик, "
            + "охранник и неназначенный мастер получают 403, мастер чужой организации — 404")
    void onlyAssignedMasterRecordsStages() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = readyRequest(org);

        for (String role : List.of("DISPATCHER", "WAREHOUSE_KEEPER", "GUARD")) {
            postJson(org.as(role), eventsUrl(requestId), eventBody("LOADED", now())).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        postJson(unassignedStaff(org, "CARAVAN_MASTER"), eventsUrl(requestId), eventBody("LOADED", now()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        postJson(other.as("CARAVAN_MASTER"), eventsUrl(requestId), eventBody("LOADED", now()))
                .andExpect(status().isNotFound());

        assertThat(countAllEvents(requestId)).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("READY");
        assertThat(auditTypes(org)).doesNotContain("TRIP_LOADED");
        assertThat(auditTypes(other)).doesNotContain("TRIP_LOADED");
    }

    // ================================================================== контрольные точки

    @Test
    @DisplayName("INT-140 / UC-17, FR-18 — контрольные точки отмечаются по порядку маршрута (Nipton, затем Novac); "
            + "статус остаётся EN_ROUTE, отметки сохранены в журнале")
    void checkpointsAreRecordedInRouteOrder() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();

        JsonNode first = body(postJson(master, eventsUrl(requestId), checkpointEvent(1, at)).andExpect(status().isOk()));
        assertThat(first.get("point").get("position").asInt()).isEqualTo(1);
        assertThat(first.get("point").get("code").asText()).isEqualTo("NIPTON");
        assertThat(first.get("point").get("name").asText()).isEqualTo("Nipton");
        JsonNode second = body(postJson(master, eventsUrl(requestId), checkpointEvent(2, at.plusSeconds(1)))
                .andExpect(status().isOk()));
        assertThat(second.get("point").get("code").asText()).isEqualTo("NOVAC");

        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(jdbc.queryForList("select document->'point'->>'code' from trip_field_event where request_id = ? "
                + "and kind = 'CHECKPOINT' order by sequence_no", String.class, requestId)).containsExactly("NIPTON", "NOVAC");
        assertThat(auditTypes(org)).contains("TRIP_CHECKPOINT");
    }

    @Test
    @DisplayName("INT-141 / UC-17, FR-18 — нарушение порядка контрольных точек отклоняется 409: пропуск точки, точка без номера, "
            + "повтор пройденной и отметка после последней точки маршрута")
    void checkpointOrderIsStrict() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();

        postJson(master, eventsUrl(requestId), checkpointEvent(2, at)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").isNotEmpty());
        postJson(master, eventsUrl(requestId), eventBody("CHECKPOINT", at)).andExpect(status().isConflict());
        postJson(master, eventsUrl(requestId), checkpointEvent(1, at)).andExpect(status().isOk());
        postJson(master, eventsUrl(requestId), checkpointEvent(1, at.plusSeconds(1))).andExpect(status().isConflict());
        postJson(master, eventsUrl(requestId), checkpointEvent(2, at.plusSeconds(2))).andExpect(status().isOk());
        postJson(master, eventsUrl(requestId), checkpointEvent(3, at.plusSeconds(3))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").isNotEmpty());

        assertThat(countEvents(requestId, "CHECKPOINT")).isEqualTo(2);
    }

    @Test
    @DisplayName("INT-142 / UC-16, UC-17, FR-18 — время контрольной точки не может быть раньше предыдущего события рейса "
            + "(выхода или предыдущей точки) — 409")
    void checkpointTimeMustNotGoBackwards() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();

        postJson(master, eventsUrl(requestId), checkpointEvent(1, at.minusMinutes(10))).andExpect(status().isConflict());
        assertThat(countEvents(requestId, "CHECKPOINT")).isZero();
        postJson(master, eventsUrl(requestId), checkpointEvent(1, at)).andExpect(status().isOk());
        postJson(master, eventsUrl(requestId), checkpointEvent(2, at.minusSeconds(30))).andExpect(status().isConflict());

        assertThat(countEvents(requestId, "CHECKPOINT")).isEqualTo(1);
    }

    // ================================================================== КПП и пошлины

    @Test
    @DisplayName("INT-143 / UC-18, FR-18 — отметка КПП без пошлины сохраняется без суммы и тарифа, NCR не запрашивается")
    void gateWithoutTollIsRecorded() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);

        UUID eventId = UUID.randomUUID();
        JsonNode event = body(postJson(master(org, requestId), eventsUrl(requestId),
                gateEvent(eventId, gateInput(ROUTE_GATE, null, null, null))).andExpect(status().isOk()));
        JsonNode gate = event.get("gate");
        assertThat(gate.get("code").asText()).isEqualTo(ROUTE_GATE);
        assertThat(gate.get("name").asText()).isEqualTo("Camp Searchlight");
        assertThat(gate.get("amount").isNull()).isTrue();
        assertThat(gate.get("currency").isNull()).isTrue();
        assertThat(gate.get("tariffAsOf").isNull()).isTrue();

        assertThat(countEvents(requestId, "GATE")).isEqualTo(1);
        assertThat(gateAmount(eventId)).isNull();
        EXTERNAL.verify(0, getRequestedFor(urlPathMatching("/ncr/.*")));
        assertThat(auditTypes(org)).contains("TRIP_GATE");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
    }

    @Test
    @DisplayName("INT-144 / UC-18, UC-24, FR-22 — пошлина КПП, совпадающая с тарифом NCR (120 CAPS), сохраняется с датой "
            + "тарифа; NCR запрошен один раз")
    void gateTollMatchingNcrTariffIsRecorded() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);

        UUID eventId = UUID.randomUUID();
        JsonNode gate = body(postJson(master(org, requestId), eventsUrl(requestId),
                gateEvent(eventId, gateInput(ROUTE_GATE, "120", "CAPS", null))).andExpect(status().isOk())).get("gate");
        assertThat(gate.get("code").asText()).isEqualTo(ROUTE_GATE);
        assertThat(gate.get("name").asText()).isEqualTo("Camp Searchlight");
        assertThat(gate.get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(gate.get("currency").asText()).isEqualTo("CAPS");
        assertThat(gate.get("tariffAsOf").isNull()).isFalse();

        assertThat(gateAmount(eventId)).isEqualByComparingTo("120");
        assertThat(jdbc.queryForObject("select document->'gate'->>'currency' from trip_field_event where event_id = ?",
                String.class, eventId)).isEqualTo("CAPS");
        EXTERNAL.verify(1, getRequestedFor(urlPathEqualTo("/ncr/tolls/" + ROUTE_GATE)));
    }

    @Test
    @DisplayName("INT-145 / UC-18, UC-24, FR-22 — сумма или валюта, расходящиеся с тарифом NCR, без номера квитанции отклоняются 400; "
            + "с квитанцией сохраняется фактическая сумма")
    void tollDiscrepancyRequiresReceipt() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);

        postJson(master, eventsUrl(requestId), gateEvent(gateInput(ROUTE_GATE, "100", "CAPS", null)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        postJson(master, eventsUrl(requestId), gateEvent(gateInput(ROUTE_GATE, "120", "NCRD", "  ")))
                .andExpect(status().isBadRequest());
        assertThat(countEvents(requestId, "GATE")).isZero();

        UUID eventId = UUID.randomUUID();
        JsonNode gate = body(postJson(master, eventsUrl(requestId),
                gateEvent(eventId, gateInput(ROUTE_GATE, "100", "CAPS", "КВ-0042"))).andExpect(status().isOk())).get("gate");
        assertThat(gate.get("amount").decimalValue()).isEqualByComparingTo("100");
        assertThat(gate.get("receipt").asText()).isEqualTo("КВ-0042");
        assertThat(gate.get("tariffAsOf").isNull()).isFalse();

        assertThat(gateAmount(eventId)).isEqualByComparingTo("100");
        assertThat(jdbc.queryForObject("select document->'gate'->>'receipt' from trip_field_event where event_id = ?",
                String.class, eventId)).isEqualTo("КВ-0042");
    }

    @Test
    @DisplayName("INT-146 / UC-18, UC-24, FR-18 — КПП чужого маршрута, неизвестный или не указанный КПП, некорректные сумма "
            + "и валюта отклоняются 400; событие не сохраняется, NCR не запрашивается")
    void gateInputIsValidated() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);

        List<Map<String, Object>> invalid = List.of(
                gateEvent(gateInput(FOREIGN_GATE, null, null, null)),
                gateEvent(gateInput("UNKNOWN_GATE", null, null, null)),
                eventBody("GATE", now()),
                gateEvent(gateInput(ROUTE_GATE, "-5", "CAPS", null)),
                gateEvent(gateInput(ROUTE_GATE, "1.005", "CAPS", null)),
                gateEvent(gateInput(ROUTE_GATE, "120", "caps", null)),
                gateEvent(gateInput(ROUTE_GATE, "120", null, null)));
        for (Map<String, Object> event : invalid) {
            postJson(master, eventsUrl(requestId), event).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }

        assertThat(countEvents(requestId, "GATE")).isZero();
        EXTERNAL.verify(0, getRequestedFor(urlPathMatching("/ncr/.*")));
    }

    @Test
    @DisplayName("INT-147 / UC-18, FR-18 — повторная отметка того же КПП новым событием отклоняется 409")
    void gateCannotBePassedTwice() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);

        postJson(master, eventsUrl(requestId), gateEvent(gateInput(ROUTE_GATE, null, null, null)))
                .andExpect(status().isOk());
        postJson(master, eventsUrl(requestId), gateEvent(gateInput(ROUTE_GATE, "120", "CAPS", null)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").isNotEmpty());

        assertThat(countEvents(requestId, "GATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-148 / UC-24, UC-18 — запрос пошлины КПП маршрута возвращает данные заглушки NCR (Camp Searchlight, "
            + "120 CAPS, свежая дата) и не создаёт события")
    void tollQuoteReturnsNcrData() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);

        JsonNode toll = body(getJson(master(org, requestId), tollUrl(requestId, ROUTE_GATE)).andExpect(status().isOk()));
        assertThat(toll.get("gateCode").asText()).isEqualTo(ROUTE_GATE);
        assertThat(toll.get("name").asText()).isEqualTo("Camp Searchlight");
        assertThat(toll.get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(toll.get("currency").asText()).isEqualTo("CAPS");
        assertThat(OffsetDateTime.parse(toll.get("asOf").asText()).isAfter(now().minusHours(24))).isTrue();

        assertThat(countEvents(requestId, "GATE")).isZero();
        EXTERNAL.verify(1, getRequestedFor(urlPathEqualTo("/ncr/tolls/" + ROUTE_GATE)));
    }

    @Test
    @DisplayName("INT-149 / UC-24 — запрос пошлины КПП не своего маршрута или неизвестного КПП отклоняется 400 без обращения к NCR")
    void tollQuoteRejectsForeignGate() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);

        getJson(master, tollUrl(requestId, FOREIGN_GATE)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());
        getJson(master, tollUrl(requestId, "UNKNOWN_GATE")).andExpect(status().isBadRequest());

        EXTERNAL.verify(0, getRequestedFor(urlPathMatching("/ncr/.*")));
    }

    @Test
    @DisplayName("INT-150 / UC-18, UC-24, FR-24 — запрос и подтверждение пошлины доступны только назначенному караван-мастеру: "
            + "диспетчер, кладовщик, охранник и неназначенный мастер получают 403, мастер чужой организации — 404")
    void tollOperationsRequireAssignedMaster() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = enRouteRequest(org);
        UUID gateId = UUID.randomUUID();
        postJson(master(org, requestId), eventsUrl(requestId), gateEvent(gateId, gateInput(ROUTE_GATE, null, null, null)))
                .andExpect(status().isOk());
        Map<String, Object> confirmation = gateInput(ROUTE_GATE, "120", "CAPS", null);

        List<MockHttpSession> denied = List.of(org.as("DISPATCHER"), org.as("WAREHOUSE_KEEPER"), org.as("GUARD"),
                unassignedStaff(org, "CARAVAN_MASTER"));
        for (MockHttpSession session : denied) {
            getJson(session, tollUrl(requestId, ROUTE_GATE)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
            putJson(session, confirmTollUrl(requestId, gateId), confirmation).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        getJson(other.as("CARAVAN_MASTER"), tollUrl(requestId, ROUTE_GATE)).andExpect(status().isNotFound());
        putJson(other.as("CARAVAN_MASTER"), confirmTollUrl(requestId, gateId), confirmation)
                .andExpect(status().isNotFound());

        assertThat(gateAmount(gateId)).isNull();
        EXTERNAL.verify(0, getRequestedFor(urlPathMatching("/ncr/.*")));
    }

    @Test
    @DisplayName("INT-151 / UC-18, UC-24, FR-22 — подтверждение пошлины по ранее отмеченному КПП сохраняет сумму по тарифу NCR "
            + "в событии и пишет аудит")
    void tollIsConfirmedForRecordedGate() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);
        UUID gateId = UUID.randomUUID();
        postJson(master, eventsUrl(requestId), gateEvent(gateId, gateInput(ROUTE_GATE, null, null, null)))
                .andExpect(status().isOk());

        JsonNode confirmed = body(putJson(master, confirmTollUrl(requestId, gateId), gateInput(ROUTE_GATE, "120", "CAPS", null))
                .andExpect(status().isOk()));
        assertThat(confirmed.get("eventId").asText()).isEqualTo(gateId.toString());
        assertThat(confirmed.get("kind").asText()).isEqualTo("GATE");
        assertThat(confirmed.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(confirmed.get("gate").get("currency").asText()).isEqualTo("CAPS");
        assertThat(confirmed.get("gate").get("tariffAsOf").isNull()).isFalse();

        assertThat(gateAmount(gateId)).isEqualByComparingTo("120");
        assertThat(countEvents(requestId, "GATE")).isEqualTo(1);
        assertThat(auditTypes(org)).contains("TRIP_TOLL_CONFIRMED");
    }

    @Test
    @DisplayName("INT-152 / UC-18, FR-22 — подтверждённая пошлина не перезаписывается: повторное подтверждение с другой суммой "
            + "возвращает сохранённую запись")
    void confirmedTollIsNotOverwritten() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);
        UUID gateId = UUID.randomUUID();
        postJson(master, eventsUrl(requestId), gateEvent(gateId, gateInput(ROUTE_GATE, null, null, null)))
                .andExpect(status().isOk());
        putJson(master, confirmTollUrl(requestId, gateId), gateInput(ROUTE_GATE, "120", "CAPS", null))
                .andExpect(status().isOk());

        JsonNode again = body(putJson(master, confirmTollUrl(requestId, gateId), gateInput(ROUTE_GATE, "999", "CAPS", "КВ-1"))
                .andExpect(status().isOk()));
        assertThat(again.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(again.get("gate").get("receipt").asText()).isEmpty();

        assertThat(gateAmount(gateId)).isEqualByComparingTo("120");
        assertThat(auditTypes(org).stream().filter("TRIP_TOLL_CONFIRMED"::equals).count()).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-153 / UC-18, UC-24 — ошибки подтверждения пошлины: другой КПП и расхождение без квитанции — 400, "
            + "подтверждение без суммы и неизвестное или не-КПП событие — 409; запись не меняется")
    void tollConfirmationErrors() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        JsonNode departed = depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID gateId = UUID.randomUUID();
        postJson(master, eventsUrl(requestId), gateEvent(gateId, gateInput(ROUTE_GATE, null, null, null)))
                .andExpect(status().isOk());

        putJson(master, confirmTollUrl(requestId, gateId), gateInput(FOREIGN_GATE, "120", "CAPS", null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        putJson(master, confirmTollUrl(requestId, gateId), gateInput(ROUTE_GATE, "100", "CAPS", null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        putJson(master, confirmTollUrl(requestId, gateId), gateInput(ROUTE_GATE, null, null, null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").isNotEmpty());
        putJson(master, confirmTollUrl(requestId, UUID.randomUUID()), gateInput(ROUTE_GATE, "120", "CAPS", null))
                .andExpect(status().isConflict());
        putJson(master, confirmTollUrl(requestId, UUID.fromString(departed.get("eventId").asText())),
                gateInput(ROUTE_GATE, "120", "CAPS", null)).andExpect(status().isConflict());

        assertThat(gateAmount(gateId)).isNull();
        assertThat(auditTypes(org)).doesNotContain("TRIP_TOLL_CONFIRMED");
    }

    // ================================================================== инциденты

    @Test
    @DisplayName("INT-154 / UC-19, FR-19, FR-20, FR-3 — инцидент высокой тяжести в пути сохраняется с типом, тяжестью, описанием "
            + "и участниками и переводит EN_ROUTE → DELAYED с актором «Система»")
    void highSeverityIncidentDelaysTrip() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        UUID guardId = org.userId("GUARD");

        UUID eventId = UUID.randomUUID();
        JsonNode event = body(postJson(master(org, requestId), eventsUrl(requestId),
                incidentEvent(eventId, incident("ATTACK", "HIGH", "  Налёт рейдеров у Nipton  ", List.of(guardId, guardId))))
                .andExpect(status().isOk()));
        assertThat(event.get("kind").asText()).isEqualTo("INCIDENT");
        JsonNode incident = event.get("incident");
        assertThat(incident.get("type").asText()).isEqualTo("ATTACK");
        assertThat(incident.get("severity").asText()).isEqualTo("HIGH");
        assertThat(incident.get("description").asText()).isEqualTo("Налёт рейдеров у Nipton");
        assertThat(incident.get("participants")).hasSize(1);
        assertThat(incident.get("participants").get(0).asText()).isEqualTo(guardId.toString());
        assertThat(event.get("latitude").asDouble()).isEqualTo(PRIMM_LAT);

        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        Map<String, Object> history = jdbc.queryForMap("select from_status, actor_role, actor_name, reason "
                + "from request_status_history where request_id = ? and to_status = 'DELAYED'", requestId);
        assertThat(history).containsEntry("from_status", "EN_ROUTE").containsEntry("actor_role", "SYSTEM")
                .containsEntry("actor_name", "Система");
        assertThat((String) history.get("reason")).contains(eventId.toString());
        assertThat(jdbc.queryForObject("select document->'incident'->>'severity' from trip_field_event where event_id = ?",
                String.class, eventId)).isEqualTo("HIGH");
        assertThat(auditTypes(org)).contains("TRIP_INCIDENT");
        List<AuditEvent> delays = statusAudits(org, "DELAYED");
        assertThat(delays).hasSize(1);
        assertThat(delays.get(0).getActor()).isEqualTo("SYSTEM");
        assertThat(delays.get(0).getDetails()).containsEntry("from", "EN_ROUTE").containsEntry("actorName", "Система");
    }

    @Test
    @DisplayName("INT-155 / UC-19, FR-19 — инциденты низкой и средней тяжести не меняют статус; в DELAYED критический инцидент "
            + "сохраняется без повторного перехода")
    void incidentDelaysTripOnlyOnce() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);

        postJson(master, eventsUrl(requestId), incidentEvent(incident("WEATHER", "LOW", "Пыльная буря", List.of())))
                .andExpect(status().isOk());
        postJson(master, eventsUrl(requestId), incidentEvent(incident("BREAKDOWN", "MEDIUM", "Сломалось колесо", List.of())))
                .andExpect(status().isOk());
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(delayedTransitions(requestId)).isZero();

        postJson(master, eventsUrl(requestId), incidentEvent(incident("ATTACK", "HIGH", "Засада", List.of())))
                .andExpect(status().isOk());
        postJson(master, eventsUrl(requestId), incidentEvent(incident("CARGO_LOSS", "CRITICAL", "Потеря груза", List.of())))
                .andExpect(status().isOk());

        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        assertThat(delayedTransitions(requestId)).isEqualTo(1);
        assertThat(statusAudits(org, "DELAYED")).hasSize(1);
        assertThat(countEvents(requestId, "INCIDENT")).isEqualTo(4);
    }

    @Test
    @DisplayName("INT-156 / UC-19, FR-19 — инцидент сообщают назначенные охранник и медик рейса; автор события — сообщивший")
    void assignedGuardAndMedicReportIncidents() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequestWithMedic(org);
        depart(org, requestId);
        UUID guardId = org.userId("GUARD");
        UUID medicId = org.userId("MEDIC");

        JsonNode byGuard = body(postJson(org.as("GUARD"), eventsUrl(requestId),
                incidentEvent(incident("OTHER", "LOW", "Следы рейдеров", List.of()))).andExpect(status().isOk()));
        assertThat(byGuard.get("actorId").asText()).isEqualTo(guardId.toString());
        JsonNode byMedic = body(postJson(org.as("MEDIC"), eventsUrl(requestId),
                incidentEvent(incident("INJURY", "MEDIUM", "Ранен охранник", List.of(guardId)))).andExpect(status().isOk()));
        assertThat(byMedic.get("actorId").asText()).isEqualTo(medicId.toString());
        assertThat(byMedic.get("incident").get("participants").get(0).asText()).isEqualTo(guardId.toString());

        assertThat(jdbc.queryForList("select actor_id::text from trip_field_event where request_id = ? and kind = 'INCIDENT' "
                + "order by sequence_no", String.class, requestId)).containsExactly(guardId.toString(), medicId.toString());
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
    }

    @Test
    @DisplayName("INT-157 / UC-19, FR-19, FR-24 — инцидент не принимается от постороннего: неназначенные охранник и медик, "
            + "кладовщик, диспетчер — 403, охранник чужой организации — 404")
    void outsidersCannotReportIncidents() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = enRouteRequest(org);
        Map<String, Object> incident = incident("ATTACK", "HIGH", "Нападение", List.of());

        List<MockHttpSession> denied = List.of(unassignedStaff(org, "GUARD"), unassignedStaff(org, "MEDIC"),
                org.as("WAREHOUSE_KEEPER"), org.as("DISPATCHER"));
        for (MockHttpSession session : denied) {
            postJson(session, eventsUrl(requestId), incidentEvent(incident)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        postJson(other.as("GUARD"), eventsUrl(requestId), incidentEvent(incident)).andExpect(status().isNotFound());

        assertThat(countEvents(requestId, "INCIDENT")).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(auditTypes(org)).doesNotContain("TRIP_INCIDENT");
        assertThat(delayedTransitions(requestId)).isZero();
    }

    @Test
    @DisplayName("INT-158 / UC-19, FR-20 — форма инцидента без типа, тяжести, описания, с неизвестной тяжестью или участником "
            + "вне команды отклоняется 400; инцидент не сохраняется, статус не меняется")
    void incidentFormIsValidated() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession master = master(org, requestId);

        List<Map<String, Object>> invalid = List.of(
                incidentEvent(null),
                incidentEvent(incident(null, "HIGH", "Нападение", List.of())),
                incidentEvent(incident("ATTACK", null, "Нападение", List.of())),
                incidentEvent(incident("ATTACK", "HIGH", "   ", List.of())),
                incidentEvent(incident("ATTACK", "HIGH", null, List.of())),
                incidentEvent(incident("ATTACK", "HIGH", "Нападение", List.of(org.userId("WAREHOUSE_KEEPER")))));
        for (Map<String, Object> event : invalid) {
            postJson(master, eventsUrl(requestId), event).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }
        postJson(master, eventsUrl(requestId), incidentEvent(incident("ATTACK", "EXTREME", "Нападение", List.of())))
                .andExpect(status().isBadRequest());

        assertThat(countEvents(requestId, "INCIDENT")).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(delayedTransitions(requestId)).isZero();
        assertThat(auditTypes(org)).doesNotContain("TRIP_INCIDENT");
    }

    @Test
    @DisplayName("INT-159 / UC-19, FR-19, FR-24 — лента инцидентов диспетчера показывает инциденты рейсов своей организации "
            + "с тяжестью и описанием; инциденты другой организации не видны")
    void dispatcherSeesOwnIncidentNotices() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = enRouteRequest(org);
        UUID otherRequestId = enRouteRequest(other);
        UUID eventId = UUID.randomUUID();
        UUID otherEventId = UUID.randomUUID();
        postJson(master(org, requestId), eventsUrl(requestId),
                incidentEvent(eventId, incident("ATTACK", "HIGH", "Налёт на караван", List.of()))).andExpect(status().isOk());
        postJson(master(other, otherRequestId), eventsUrl(otherRequestId),
                incidentEvent(otherEventId, incident("WEATHER", "LOW", "Буря", List.of()))).andExpect(status().isOk());

        JsonNode notices = body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices").andExpect(status().isOk()));
        assertThat(notices).hasSize(1);
        JsonNode notice = notices.get(0);
        assertThat(notice.get("requestId").asText()).isEqualTo(requestId.toString());
        assertThat(notice.get("eventId").asText()).isEqualTo(eventId.toString());
        assertThat(notice.get("severity").asText()).isEqualTo("HIGH");
        assertThat(notice.get("description").asText()).isEqualTo("Налёт на караван");
        assertThat(notice.get("occurredAt").isNull()).isFalse();

        JsonNode otherNotices = body(getJson(other.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()));
        assertThat(otherNotices).hasSize(1);
        assertThat(otherNotices.get(0).get("eventId").asText()).isEqualTo(otherEventId.toString());
    }

    @Test
    @DisplayName("INT-160 / UC-19, FR-24 — ленту инцидентов получает только диспетчер: караван-мастер, кладовщик, охранник "
            + "и медик получают 403")
    void incidentNoticesAreForDispatcherOnly() throws Exception {
        TestOrg org = newOrganization();

        for (String role : List.of("CARAVAN_MASTER", "WAREHOUSE_KEEPER", "GUARD", "MEDIC")) {
            getJson(org.as(role), "/api/requests/incident-notices").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        getJson(org.as("DISPATCHER"), "/api/requests/incident-notices").andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    // ================================================================== запросы помощи (RecoveryRequest)

    @Test
    @DisplayName("INT-161 / UC-20, FR-21 — RecoveryRequest по инциденту создают диспетчер и назначенный караван-мастер; "
            + "запрос связан с инцидентом, виден в обзоре рейса и записан в аудит")
    void recoveryIsRequestedByDispatcherAndMaster() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        UUID attack = UUID.randomUUID();
        UUID injury = UUID.randomUUID();
        postJson(master(org, requestId), eventsUrl(requestId),
                incidentEvent(attack, incident("ATTACK", "HIGH", "Налёт рейдеров", List.of()))).andExpect(status().isOk());
        postJson(org.as("GUARD"), eventsUrl(requestId),
                incidentEvent(injury, incident("INJURY", "LOW", "Лёгкое ранение", List.of()))).andExpect(status().isOk());

        JsonNode byDispatcher = body(postJson(org.as("DISPATCHER"), recoveryUrl(requestId, attack),
                Map.of("kind", "EVACUATION", "detail", " Эвакуировать раненых ")).andExpect(status().isOk()));
        assertThat(byDispatcher.get("incidentId").asText()).isEqualTo(attack.toString());
        assertThat(byDispatcher.get("kind").asText()).isEqualTo("EVACUATION");
        assertThat(byDispatcher.get("detail").asText()).isEqualTo("Эвакуировать раненых");
        assertThat(byDispatcher.get("actorId").asText()).isEqualTo(org.userId("DISPATCHER").toString());
        assertThat(byDispatcher.get("createdAt").isNull()).isFalse();
        JsonNode byMaster = body(postJson(master(org, requestId), recoveryUrl(requestId, injury),
                Map.of("kind", "SUPPORT", "detail", "Нужна подмога")).andExpect(status().isOk()));
        assertThat(byMaster.get("kind").asText()).isEqualTo("SUPPORT");
        assertThat(byMaster.get("actorId").asText()).isEqualTo(org.userId("CARAVAN_MASTER").toString());

        assertThat(countRecoveries(requestId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select document->>'kind' from trip_recovery_request where incident_id = ?",
                String.class, attack)).isEqualTo("EVACUATION");
        JsonNode recoveries = body(getJson(org.as("DISPATCHER"), operationsUrl(requestId)).andExpect(status().isOk()))
                .get("recoveries");
        assertThat(recoveries).hasSize(2);
        assertThat(auditTypes(org).stream().filter("TRIP_RECOVERY_REQUESTED"::equals).count()).isEqualTo(2);
    }

    @Test
    @DisplayName("INT-162 / UC-20, FR-21 — на инцидент создаётся один RecoveryRequest: повторный запрос возвращает уже "
            + "созданный, второй записи и аудита нет")
    void oneRecoveryPerIncident() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        UUID attack = UUID.randomUUID();
        postJson(master(org, requestId), eventsUrl(requestId),
                incidentEvent(attack, incident("ATTACK", "CRITICAL", "Караван окружён", List.of()))).andExpect(status().isOk());

        postJson(org.as("DISPATCHER"), recoveryUrl(requestId, attack), Map.of("kind", "EVACUATION", "detail", "Эвакуация"))
                .andExpect(status().isOk());
        JsonNode second = body(postJson(master(org, requestId), recoveryUrl(requestId, attack),
                Map.of("kind", "REDELIVERY", "detail", "Повторная доставка")).andExpect(status().isOk()));
        assertThat(second.get("kind").asText()).isEqualTo("EVACUATION");
        assertThat(second.get("detail").asText()).isEqualTo("Эвакуация");
        assertThat(second.get("actorId").asText()).isEqualTo(org.userId("DISPATCHER").toString());

        assertThat(countRecoveries(requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select document->>'kind' from trip_recovery_request where incident_id = ?",
                String.class, attack)).isEqualTo("EVACUATION");
        assertThat(auditTypes(org).stream().filter("TRIP_RECOVERY_REQUESTED"::equals).count()).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-163 / UC-20, FR-21, FR-24 — ошибки RecoveryRequest: неизвестный инцидент или событие другого типа — 409, "
            + "без вида помощи или описания — 400, охранник, кладовщик и неназначенный мастер — 403, чужая организация — 404")
    void recoveryErrors() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = readyRequest(org);
        JsonNode departed = depart(org, requestId);
        UUID incidentId = UUID.randomUUID();
        postJson(master(org, requestId), eventsUrl(requestId),
                incidentEvent(incidentId, incident("BREAKDOWN", "LOW", "Поломка", List.of()))).andExpect(status().isOk());
        Map<String, Object> valid = Map.of("kind", "SUPPORT", "detail", "Нужен механик");
        MockHttpSession dispatcher = org.as("DISPATCHER");

        postJson(dispatcher, recoveryUrl(requestId, UUID.randomUUID()), valid).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").isNotEmpty());
        postJson(dispatcher, recoveryUrl(requestId, UUID.fromString(departed.get("eventId").asText())), valid)
                .andExpect(status().isConflict());
        postJson(dispatcher, recoveryUrl(requestId, incidentId), Map.of("detail", "Нужен механик"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        postJson(dispatcher, recoveryUrl(requestId, incidentId), Map.of("kind", "SUPPORT", "detail", "   "))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        for (MockHttpSession session : List.of(org.as("GUARD"), org.as("WAREHOUSE_KEEPER"),
                unassignedStaff(org, "CARAVAN_MASTER"))) {
            postJson(session, recoveryUrl(requestId, incidentId), valid).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        postJson(other.as("DISPATCHER"), recoveryUrl(requestId, incidentId), valid).andExpect(status().isNotFound());

        assertThat(countRecoveries(requestId)).isZero();
        assertThat(auditTypes(org)).doesNotContain("TRIP_RECOVERY_REQUESTED");
    }

    // ================================================================== приёмка груза

    @Test
    @DisplayName("INT-164 / UC-15, FR-16 — кладовщик принимает груз без расхождений: результат «Совпадение» с позициями манифеста "
            + "сохранён, статус остаётся DELIVERED, после приёмки диспетчер закрывает рейс")
    void warehouseKeeperReceivesMatchingCargo() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = deliveredRequest(org);

        JsonNode reception = body(postJson(org.as("WAREHOUSE_KEEPER"), receptionUrl(requestId),
                receptionBody(List.of(10, 5), true, DEFAULT_SEAL, "")).andExpect(status().isOk()));
        assertThat(reception.get("matches").asBoolean()).isTrue();
        assertThat(reception.get("sealCode").asText()).isEqualTo(DEFAULT_SEAL);
        assertThat(reception.get("sealIntact").asBoolean()).isTrue();
        assertThat(reception.get("actorId").asText()).isEqualTo(org.userId("WAREHOUSE_KEEPER").toString());
        assertThat(reception.get("noReceivingWarehouseKeeper").asBoolean()).isFalse();
        assertThat(reception.get("receivedAt").isNull()).isFalse();
        JsonNode lines = reception.get("lines");
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).get("position").asInt()).isEqualTo(1);
        assertThat(lines.get(0).get("name").asText()).isEqualTo("Ящики с консервами");
        assertThat(lines.get(0).get("unit").asText()).isEqualTo("шт");
        assertThat(lines.get(0).get("expected").asInt()).isEqualTo(10);
        assertThat(lines.get(0).get("received").asInt()).isEqualTo(10);
        assertThat(lines.get(1).get("expected").asInt()).isEqualTo(5);

        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(jdbc.queryForObject("select document->>'matches' from trip_reception where request_id = ?",
                String.class, requestId)).isEqualTo("true");
        assertThat(auditTypes(org)).contains("TRIP_RECEPTION_COMPLETED");
        closeTrip(org, requestId);
    }

    @Test
    @DisplayName("INT-165 / UC-15, FR-17 — при отсутствии кладовщика приёмку закрывает назначенный караван-мастер; без флага "
            + "подтверждения отсутствия кладовщика — 400")
    void masterReceivesWithoutWarehouseKeeper() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = deliveredRequest(org);
        MockHttpSession master = master(org, requestId);

        postJson(master, receptionUrl(requestId), receptionBody(List.of(10, 5), true, DEFAULT_SEAL, ""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        assertThat(countReceptions(requestId)).isZero();

        Map<String, Object> body = receptionBody(List.of(10, 5), true, DEFAULT_SEAL, "");
        body.put("noReceivingWarehouseKeeper", true);
        JsonNode reception = body(postJson(master, receptionUrl(requestId), body).andExpect(status().isOk()));
        assertThat(reception.get("noReceivingWarehouseKeeper").asBoolean()).isTrue();
        assertThat(reception.get("actorId").asText()).isEqualTo(org.userId("CARAVAN_MASTER").toString());
        assertThat(reception.get("matches").asBoolean()).isTrue();

        assertThat(jdbc.queryForObject("select document->>'noReceivingWarehouseKeeper' from trip_reception "
                + "where request_id = ?", String.class, requestId)).isEqualTo("true");
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
    }

    @Test
    @DisplayName("INT-166 / UC-15, FR-16 — расхождение по количеству, номеру или целостности пломбы без причины отклоняется 400; "
            + "с причиной сохраняется результат «Расхождение» с ожидаемым и фактическим количеством")
    void discrepancyRequiresReason() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = deliveredRequest(org);
        MockHttpSession keeper = org.as("WAREHOUSE_KEEPER");

        postJson(keeper, receptionUrl(requestId), receptionBody(List.of(9, 5), true, DEFAULT_SEAL, ""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        postJson(keeper, receptionUrl(requestId), receptionBody(List.of(10, 5), true, "SEAL-999", " "))
                .andExpect(status().isBadRequest());
        postJson(keeper, receptionUrl(requestId), receptionBody(List.of(10, 5), false, DEFAULT_SEAL, ""))
                .andExpect(status().isBadRequest());
        assertThat(countReceptions(requestId)).isZero();

        JsonNode reception = body(postJson(keeper, receptionUrl(requestId),
                receptionBody(List.of(9, 5), true, DEFAULT_SEAL, "Недостача одного ящика")).andExpect(status().isOk()));
        assertThat(reception.get("matches").asBoolean()).isFalse();
        assertThat(reception.get("note").asText()).isEqualTo("Недостача одного ящика");
        assertThat(reception.get("lines").get(0).get("expected").asInt()).isEqualTo(10);
        assertThat(reception.get("lines").get(0).get("received").asInt()).isEqualTo(9);

        assertThat(jdbc.queryForObject("select document->>'matches' from trip_reception where request_id = ?",
                String.class, requestId)).isEqualTo("false");
    }

    @Test
    @DisplayName("INT-167 / UC-15, FR-16 — приёмка до доставки и повторная приёмка отклоняются 409; сохраняется одна приёмка")
    void receptionRequiresDeliveryAndHappensOnce() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = enRouteRequest(org);
        MockHttpSession keeper = org.as("WAREHOUSE_KEEPER");

        postJson(keeper, receptionUrl(requestId), receptionBody(List.of(10, 5), true, DEFAULT_SEAL, ""))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").isNotEmpty());
        assertThat(countReceptions(requestId)).isZero();

        deliver(org, requestId, DEFAULT_SEAL);
        receive(org, requestId, DEFAULT_SEAL);
        postJson(keeper, receptionUrl(requestId), receptionBody(List.of(9, 5), true, DEFAULT_SEAL, "Повтор"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").isNotEmpty());
        Map<String, Object> byMaster = receptionBody(List.of(10, 5), true, DEFAULT_SEAL, "");
        byMaster.put("noReceivingWarehouseKeeper", true);
        postJson(master(org, requestId), receptionUrl(requestId), byMaster).andExpect(status().isConflict());

        assertThat(countReceptions(requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select document->>'matches' from trip_reception where request_id = ?",
                String.class, requestId)).isEqualTo("true");
    }

    @Test
    @DisplayName("INT-168 / UC-15, FR-16, FR-17, FR-24 — приёмку не выполняют диспетчер, охранник и неназначенный караван-мастер "
            + "(403), кладовщик чужой организации (404)")
    void receptionIsDeniedToOtherRoles() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = deliveredRequest(org);
        Map<String, Object> body = receptionBody(List.of(10, 5), true, DEFAULT_SEAL, "");
        body.put("noReceivingWarehouseKeeper", true);

        for (MockHttpSession session : List.of(org.as("DISPATCHER"), org.as("GUARD"),
                unassignedStaff(org, "CARAVAN_MASTER"))) {
            postJson(session, receptionUrl(requestId), body).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        postJson(other.as("WAREHOUSE_KEEPER"), receptionUrl(requestId), body).andExpect(status().isNotFound());

        assertThat(countReceptions(requestId)).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
    }

    @Test
    @DisplayName("INT-169 / UC-15, FR-16 — приёмка без количества по каждой позиции, с отрицательным или пустым количеством, "
            + "без состояния или номера пломбы, со слишком длинным номером или примечанием отклоняется 400")
    void receptionInputIsValidated() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = deliveredRequest(org);
        MockHttpSession keeper = org.as("WAREHOUSE_KEEPER");

        List<Map<String, Object>> invalid = new ArrayList<>();
        invalid.add(receptionBody(List.of(10), true, DEFAULT_SEAL, ""));
        invalid.add(receptionBody(List.of(10, -1), true, DEFAULT_SEAL, "Причина"));
        invalid.add(receptionBody(Arrays.asList(10, null), true, DEFAULT_SEAL, "Причина"));
        Map<String, Object> noQuantities = receptionBody(List.of(10, 5), true, DEFAULT_SEAL, "");
        noQuantities.put("quantities", null);
        invalid.add(noQuantities);
        Map<String, Object> noSealState = receptionBody(List.of(10, 5), true, DEFAULT_SEAL, "");
        noSealState.put("sealIntact", null);
        invalid.add(noSealState);
        invalid.add(receptionBody(List.of(10, 5), true, "   ", "Причина"));
        invalid.add(receptionBody(List.of(10, 5), true, "S".repeat(65), "Причина"));
        invalid.add(receptionBody(List.of(10, 5), true, DEFAULT_SEAL, "x".repeat(2001)));
        for (Map<String, Object> body : invalid) {
            postJson(keeper, receptionUrl(requestId), body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }

        assertThat(countReceptions(requestId)).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(auditTypes(org)).doesNotContain("TRIP_RECEPTION_COMPLETED");
    }

    // ================================================================== помощники

    private static String operationsUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/operations";
    }

    private static String eventsUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/events";
    }

    private static String tollUrl(UUID requestId, String code) {
        return "/api/requests/" + requestId + "/ncr/tolls/" + code;
    }

    private static String confirmTollUrl(UUID requestId, UUID eventId) {
        return "/api/requests/" + requestId + "/events/" + eventId + "/toll";
    }

    private static String recoveryUrl(UUID requestId, UUID incidentId) {
        return "/api/requests/" + requestId + "/incidents/" + incidentId + "/recovery";
    }

    private static String receptionUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/reception";
    }

    /** Рейс «Primm → Novac» в статусе EN_ROUTE (загрузка и выход отмечены мастером). */
    private UUID enRouteRequest(TestOrg org) throws Exception {
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        return requestId;
    }

    /** Рейс в статусе DELIVERED: доставка подтверждена с пломбой DEFAULT_SEAL, приёмки ещё нет. */
    private UUID deliveredRequest(TestOrg org) throws Exception {
        UUID requestId = enRouteRequest(org);
        deliver(org, requestId, DEFAULT_SEAL);
        return requestId;
    }

    /**
     * Рейс в READY, в команде которого гарантированно есть медик организации: если рекомендация медика не требует,
     * команда переназначается с добавлением медика (дополнительная роль готовность не нарушает).
     */
    private UUID readyRequestWithMedic(TestOrg org) throws Exception {
        UUID requestId = newRequest(org, 1000);
        JsonNode team = prepareTeam(org, requestId);
        List<Map<String, Object>> assignments = new ArrayList<>();
        boolean hasMedic = false;
        for (JsonNode member : team.get("crew")) {
            assignments.add(Map.of("role", member.get("role").asText(), "userId", member.get("userId").asText(),
                    "extraGuard", member.get("extraGuard").asBoolean()));
            hasMedic |= member.get("role").asText().equals("MEDIC");
        }
        if (!hasMedic) {
            assignments.add(Map.of("role", "MEDIC", "userId", org.userId("MEDIC").toString(), "extraGuard", false));
            putJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/team", assignments).andExpect(status().isOk());
        }
        assertThat(jdbc.queryForObject("select count(*) from trip_crew_member where request_id = ? and role = 'MEDIC' "
                + "and user_id = ?", Integer.class, requestId, org.userId("MEDIC"))).isEqualTo(1);
        prepareManifest(org, requestId, DEFAULT_SEAL);
        prepareSupplies(org, requestId);
        changeStatus(org.as("DISPATCHER"), requestId, "READY", "Рейс укомплектован");
        return requestId;
    }

    /** Сотрудник полевой роли в организации, не назначенный ни на один рейс; возвращает его сессию. */
    private MockHttpSession unassignedStaff(TestOrg org, String role) throws Exception {
        String login = unique(role.toLowerCase().substring(0, 4));
        createStaff(org, role, login);
        return login(login, PASSWORD);
    }

    private boolean mayReceive(MockHttpSession session, UUID requestId) throws Exception {
        return body(getJson(session, operationsUrl(requestId)).andExpect(status().isOk())).get("mayReceive").asBoolean();
    }

    private static Map<String, Object> checkpointEvent(int position, OffsetDateTime at) {
        return eventBody(UUID.randomUUID(), "CHECKPOINT", at, Map.of("position", position));
    }

    /** Тело GateInput; null-поля не передаются. */
    private static Map<String, Object> gateInput(String code, String amount, String currency, String receipt) {
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("code", code);
        if (amount != null) {
            gate.put("amount", new BigDecimal(amount));
        }
        if (currency != null) {
            gate.put("currency", currency);
        }
        if (receipt != null) {
            gate.put("receipt", receipt);
        }
        return gate;
    }

    private static Map<String, Object> gateEvent(Map<String, Object> gate) {
        return gateEvent(UUID.randomUUID(), gate);
    }

    private static Map<String, Object> gateEvent(UUID eventId, Map<String, Object> gate) {
        return eventBody(eventId, "GATE", now(), Map.of("gate", gate));
    }

    /** Тело Incident: тип, тяжесть, описание, участники (null передаётся как null). */
    private static Map<String, Object> incident(String type, String severity, String description, List<UUID> participants) {
        Map<String, Object> incident = new LinkedHashMap<>();
        incident.put("type", type);
        incident.put("severity", severity);
        incident.put("description", description);
        incident.put("participants", participants.stream().map(UUID::toString).toList());
        return incident;
    }

    private static Map<String, Object> incidentEvent(Map<String, Object> incident) {
        return incidentEvent(UUID.randomUUID(), incident);
    }

    private static Map<String, Object> incidentEvent(UUID eventId, Map<String, Object> incident) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("incident", incident);
        return eventBody(eventId, "INCIDENT", now(), extra);
    }

    private static List<String> kinds(JsonNode events) {
        List<String> kinds = new ArrayList<>();
        events.forEach(event -> kinds.add(event.get("kind").asText()));
        return kinds;
    }

    private int countEvents(UUID requestId, String kind) {
        Integer count = jdbc.queryForObject("select count(*) from trip_field_event where request_id = ? and kind = ?",
                Integer.class, requestId, kind);
        return count == null ? 0 : count;
    }

    private int countAllEvents(UUID requestId) {
        Integer count = jdbc.queryForObject("select count(*) from trip_field_event where request_id = ?",
                Integer.class, requestId);
        return count == null ? 0 : count;
    }

    private int countRecoveries(UUID requestId) {
        Integer count = jdbc.queryForObject("select count(*) from trip_recovery_request r join trip_field_event e "
                + "on e.event_id = r.incident_id where e.request_id = ?", Integer.class, requestId);
        return count == null ? 0 : count;
    }

    private int countReceptions(UUID requestId) {
        Integer count = jdbc.queryForObject("select count(*) from trip_reception where request_id = ?",
                Integer.class, requestId);
        return count == null ? 0 : count;
    }

    private int delayedTransitions(UUID requestId) {
        Integer count = jdbc.queryForObject("select count(*) from request_status_history where request_id = ? "
                + "and to_status = 'DELAYED'", Integer.class, requestId);
        return count == null ? 0 : count;
    }

    /** Сумма пошлины из сохранённого документа события КПП (null — пошлина не подтверждена). */
    private BigDecimal gateAmount(UUID eventId) {
        String amount = jdbc.queryForObject("select document->'gate'->>'amount' from trip_field_event where event_id = ?",
                String.class, eventId);
        return amount == null ? null : new BigDecimal(amount);
    }

    /**
     * Аудит смены статуса (REQUEST_STATUS_CHANGED) в организации теста с целевым статусом target. В тестах, где он
     * используется, у организации один рейс, поэтому фильтра по организации достаточно.
     */
    private List<AuditEvent> statusAudits(TestOrg org, String target) {
        return mongo.find(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is("REQUEST_STATUS_CHANGED")),
                        AuditEvent.class).stream()
                .filter(event -> event.getDetails() != null && target.equals(event.getDetails().get("to")))
                .toList();
    }

    /** Типы событий журнала аудита MongoDB по организации теста. */
    private List<String> auditTypes(TestOrg org) {
        return mongo.find(Query.query(Criteria.where("organizationId").is(org.id())), AuditEvent.class)
                .stream().map(AuditEvent::getType).toList();
    }
}

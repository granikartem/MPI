package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** INT-01…INT-09: сквозной бизнес-цикл рейса через REST и работоспособность помощника TripIntegrationTestBase. */
class TripFlowSmokeIntegrationTest extends TripIntegrationTestBase {

    @Autowired
    private MongoTemplate mongo;

    @Test
    @DisplayName("INT-01 / UC-2, UC-9, UC-11, UC-14, UC-15, FR-2, FR-3, FR-9, FR-12, FR-15, FR-16, FR-18 — рейс проходит DRAFT → READY → EN_ROUTE → DELIVERED → приёмка → CLOSED, "
            + "состояние PostgreSQL и журнал аудита MongoDB соответствуют циклу")
    void fullTripCycle() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        assertThat(statusOf(org, requestId)).isEqualTo("DRAFT");

        makeReady(org, requestId, DEFAULT_SEAL);
        JsonNode departed = depart(org, requestId);
        assertThat(departed.get("kind").asText()).isEqualTo("DEPARTED");
        JsonNode delivery = deliver(org, requestId, DEFAULT_SEAL);
        assertThat(delivery.get("sealIntact").asBoolean()).isTrue();
        JsonNode reception = receive(org, requestId, DEFAULT_SEAL);
        assertThat(reception.get("lines")).hasSize(2);
        // После приёмки рейс остаётся DELIVERED: закрывает его диспетчер отдельным действием.
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        closeTrip(org, requestId);

        // Терминальный статус: переходов нет.
        getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/status").andExpect(status().isOk())
                .andExpect(jsonPath("$.terminal").value(true)).andExpect(jsonPath("$.transitions").isEmpty());

        // Контрольное чтение PostgreSQL.
        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, requestId))
                .isEqualTo("CLOSED");
        List<String> history = jdbc.queryForList(
                "select to_status from request_status_history where request_id = ? order by occurred_at", String.class,
                requestId);
        assertThat(history).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELIVERED", "CLOSED");
        assertThat(jdbc.queryForObject("select count(*) from trip_crew_member where request_id = ? "
                + "and role = 'CARAVAN_MASTER' and user_id = ?", Integer.class, requestId, org.userId("CARAVAN_MASTER")))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from cargo_manifest_item where request_id = ? and seal_code = ?",
                Integer.class, requestId, DEFAULT_SEAL)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from trip_supply_reservation where request_id = ?",
                Integer.class, requestId)).isEqualTo(4);
        assertThat(jdbc.queryForList("select kind from trip_field_event where request_id = ? order by sequence_no",
                String.class, requestId)).containsExactly("LOADED", "DEPARTED");
        Map<String, Object> confirmation = jdbc.queryForMap(
                "select seal_code, seal_intact, seal_matches from delivery_confirmation where request_id = ?", requestId);
        assertThat(confirmation).containsEntry("seal_code", DEFAULT_SEAL).containsEntry("seal_intact", true)
                .containsEntry("seal_matches", true);
        assertThat(jdbc.queryForObject("select count(*) from trip_reception where request_id = ?", Integer.class,
                requestId)).isEqualTo(1);

        // Журнал аудита MongoDB: каждый шаг цикла оставил событие (в организации теста одна заявка).
        List<String> types = mongo.find(Query.query(Criteria.where("organizationId").is(org.id())), AuditEvent.class)
                .stream().map(AuditEvent::getType).toList();
        assertThat(types).contains("TRIP_CREW_CHANGED", "CARGO_MANIFEST_SAVED", "TRIP_SUPPLIES_RESERVED",
                "TRIP_LOADED", "TRIP_DEPARTED", "DELIVERY_CONFIRMED", "TRIP_RECEPTION_COMPLETED",
                "REQUEST_STATUS_CHANGED");
    }

    @Test
    @DisplayName("INT-02 / UC-9, UC-10, FR-9, FR-11 — сотрудник, занятый на активном рейсе, не назначается на второй рейс (409, "
            + "команда не сохранена); с другими сотрудниками второй рейс доходит до READY")
    void busyStaffIsNotReassigned() throws Exception {
        TestOrg org = newOrganization();
        UUID first = readyRequest(org);
        UUID second = newRequest(org, 1000);

        List<Map<String, Object>> busyTeam = List.of(
                Map.of("role", "CARAVAN_MASTER", "userId", org.userId("CARAVAN_MASTER").toString(), "extraGuard", false),
                Map.of("role", "GUARD", "userId", org.userId("GUARD").toString(), "extraGuard", false));
        putJson(org.as("DISPATCHER"), "/api/requests/" + second + "/team", busyTeam)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").isNotEmpty());
        assertThat(jdbc.queryForObject("select count(*) from trip_crew_member where request_id = ?", Integer.class,
                second)).isZero();

        makeReady(org, second);

        assertThat(statusOf(org, first)).isEqualTo("READY");
        Integer shared = jdbc.queryForObject("""
                select count(*) from trip_crew_member a join trip_crew_member b on a.user_id = b.user_id
                where a.request_id = ? and b.request_id = ?""", Integer.class, first, second);
        assertThat(shared).isZero();
        // Второй рейс ведёт свой караван-мастер: он и выводит караван на маршрут.
        depart(org, second);
        assertThat(statusOf(org, first)).isEqualTo("READY");
    }
}

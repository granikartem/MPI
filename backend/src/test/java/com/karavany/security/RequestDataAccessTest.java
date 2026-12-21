package com.karavany.security;

import com.karavany.audit.AuditEvent;
import com.karavany.integration.TripIntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SEC-08…SEC-12: изоляция организаций на изменяющих операциях подготовки и доставки рейса (TestPlan 5.2.9,
 * FR-24, UC-11, UC-14, UC-15). Закрывают пробел п. 2 «Известные пробелы покрытия»: для PUT /manifest,
 * PUT /supplies, POST /supplies/receipts и POST /delivery нет 404 для чужой организации и несуществующей заявки.
 *
 * <p>Чужая организация получает тот же 404 «Рейс не найден», что и для несуществующего идентификатора: данные
 * рейса не раскрываются, а манифест, резерв, склад и доставка владельца не меняются. Роль вызывающего
 * проверяется раньше доступа, поэтому чужая организация действует от имени своей роли (кладовщик/мастер).
 */
class RequestDataAccessTest extends TripIntegrationTestBase {

    @Autowired
    private MongoTemplate mongo;

    @Test
    @DisplayName("SEC-08 / UC-11, UC-25, FR-24: PUT /api/requests/{id}/manifest от кладовщика чужой организации → "
            + "404, манифест владельца (2 позиции, пломба SEAL-001) не изменён, аудита нет")
    void foreignKeeperCannotReplaceManifest() throws Exception {
        TestOrg owner = newOrganization();
        TestOrg stranger = newOrganization();
        UUID requestId = newRequest(owner, 1000);
        makeReady(owner, requestId);

        Map<String, Object> tampered = Map.of("note", "Чужой манифест", "items", List.of(Map.of(
                "name", "Подмена груза", "quantity", 1, "unit", "шт", "packaging", "ящик", "sealCode", "SEAL-EVIL")));
        MvcResult rejected = putJson(stranger.as("WAREHOUSE_KEEPER"),
                "/api/requests/" + requestId + "/manifest", tampered)
                .andExpect(status().isNotFound()).andReturn();
        assertThat(rejected.getResponse().getContentAsString()).doesNotContain("Подмена груза");

        assertThat(jdbc.queryForObject("select count(*) from cargo_manifest_item where request_id = ?",
                Integer.class, requestId)).isEqualTo(2);
        assertThat(jdbc.queryForList("select seal_code from cargo_manifest_item where request_id = ?", String.class,
                requestId)).containsOnly(DEFAULT_SEAL);
        assertThat(jdbc.queryForObject("select note from cargo_manifest where request_id = ?", String.class,
                requestId)).isEqualTo("Манифест интеграционного теста");
        assertThat(jdbc.queryForObject("select count(*) from cargo_manifest_item where seal_code = 'SEAL-EVIL'",
                Integer.class)).isZero();
        assertThat(auditCount(stranger, "CARGO_MANIFEST_SAVED")).isZero();
        assertThat(auditCount(owner, "CARGO_MANIFEST_SAVED")).isEqualTo(1);
    }

    @Test
    @DisplayName("SEC-09 / UC-13, UC-25, FR-24: PUT /api/requests/{id}/supplies от кладовщика чужой организации → "
            + "404, резерв владельца (по 10 каждого вида) не изменён, аудита нет")
    void foreignKeeperCannotReplaceSupplies() throws Exception {
        TestOrg owner = newOrganization();
        TestOrg stranger = newOrganization();
        UUID requestId = newRequest(owner, 1000);
        makeReady(owner, requestId);

        putJson(stranger.as("WAREHOUSE_KEEPER"), "/api/requests/" + requestId + "/supplies",
                List.of(Map.of("kind", "WATER", "quantity", 1)))
                .andExpect(status().isNotFound());

        assertThat(jdbc.queryForObject("select count(*) from trip_supply_reservation where request_id = ?",
                Integer.class, requestId)).isEqualTo(4);
        assertThat(jdbc.queryForList("select quantity from trip_supply_reservation where request_id = ?",
                Integer.class, requestId)).containsOnly(10);
        assertThat(jdbc.queryForObject("select count(*) from trip_supply_reservation where request_id = ? "
                + "and kind = 'WATER' and quantity = 1", Integer.class, requestId)).isZero();
        assertThat(auditCount(stranger, "TRIP_SUPPLIES_RESERVED")).isZero();
        assertThat(auditCount(owner, "TRIP_SUPPLIES_RESERVED")).isEqualTo(1);
    }

    @Test
    @DisplayName("SEC-10 / UC-13, UC-25, FR-24: POST /api/requests/{id}/supplies/receipts от кладовщика чужой "
            + "организации → 404, склад владельца и чужой организации не пополнен, аудита нет")
    void foreignKeeperCannotReceiveStock() throws Exception {
        TestOrg owner = newOrganization();
        TestOrg stranger = newOrganization();
        UUID requestId = newRequest(owner, 1000);

        postJson(stranger.as("WAREHOUSE_KEEPER"), "/api/requests/" + requestId + "/supplies/receipts",
                Map.of("kind", "WATER", "quantity", 50))
                .andExpect(status().isNotFound());

        assertThat(jdbc.queryForObject("select count(*) from supply_stock where organization_id = ?",
                Integer.class, stranger.id())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from supply_stock where organization_id = ?",
                Integer.class, owner.id())).isZero();
        assertThat(auditCount(stranger, "SUPPLY_STOCK_RECEIVED")).isZero();
        assertThat(auditCount(owner, "SUPPLY_STOCK_RECEIVED")).isZero();
        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, requestId))
                .isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("SEC-11 / UC-14, UC-25, FR-24: POST /api/requests/{id}/delivery от караван-мастера чужой "
            + "организации → 404, рейс остаётся EN_ROUTE, подтверждения доставки и аудита нет")
    void foreignMasterCannotConfirmDelivery() throws Exception {
        TestOrg owner = newOrganization();
        TestOrg stranger = newOrganization();
        UUID requestId = newRequest(owner, 1000);
        makeReady(owner, requestId);
        depart(owner, requestId);

        postJson(stranger.as("CARAVAN_MASTER"), "/api/requests/" + requestId + "/delivery",
                deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true))
                .andExpect(status().isNotFound());

        assertThat(statusOf(owner, requestId)).isEqualTo("EN_ROUTE");
        assertThat(jdbc.queryForObject("select count(*) from delivery_confirmation where request_id = ?",
                Integer.class, requestId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from request_status_history where request_id = ? "
                + "and to_status = 'DELIVERED'", Integer.class, requestId)).isZero();
        assertThat(auditCount(stranger, "DELIVERY_CONFIRMED")).isZero();
        assertThat(auditCount(owner, "DELIVERY_CONFIRMED")).isZero();
    }

    @Test
    @DisplayName("SEC-12 / UC-11, UC-13, UC-14, UC-25, FR-24: PUT /manifest, PUT /supplies, POST /supplies/receipts и "
            + "POST /delivery для несуществующей заявки → 404 без записей в PostgreSQL и аудите")
    void unknownRequestIsNotFoundForPreparationAndDelivery() throws Exception {
        TestOrg org = newOrganization();
        UUID missing = UUID.randomUUID();

        putJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + missing + "/manifest",
                Map.of("note", "Нет заявки", "items", List.of(Map.of("name", "Груз", "quantity", 1, "unit", "шт",
                        "packaging", "ящик", "sealCode", DEFAULT_SEAL))))
                .andExpect(status().isNotFound());
        putJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + missing + "/supplies",
                List.of(Map.of("kind", "WATER", "quantity", 1)))
                .andExpect(status().isNotFound());
        postJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + missing + "/supplies/receipts",
                Map.of("kind", "FOOD", "quantity", 10))
                .andExpect(status().isNotFound());
        postJson(org.as("CARAVAN_MASTER"), "/api/requests/" + missing + "/delivery",
                deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true))
                .andExpect(status().isNotFound());

        for (String table : List.of("cargo_manifest", "cargo_manifest_item", "trip_supply_reservation",
                "delivery_confirmation")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table + " where request_id = ?",
                    Integer.class, missing)).as("таблица %s не должна получить строк для несуществующей заявки", table)
                    .isZero();
        }
        assertThat(jdbc.queryForObject("select count(*) from supply_stock where organization_id = ?",
                Integer.class, org.id())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from request_status_history where request_id = ?",
                Integer.class, missing)).isZero();
        for (String type : List.of("CARGO_MANIFEST_SAVED", "TRIP_SUPPLIES_RESERVED", "SUPPLY_STOCK_RECEIVED",
                "DELIVERY_CONFIRMED")) {
            assertThat(auditCount(org, type)).as("аудит %s", type).isZero();
        }
    }

    private long auditCount(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }
}

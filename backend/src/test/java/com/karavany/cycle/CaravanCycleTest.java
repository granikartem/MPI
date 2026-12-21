package com.karavany.cycle;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import com.karavany.integration.TripIntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BC-01, BC-02: бизнес-цикл рейса (TestPlan 5.2.3, UC-1…UC-22) — сквозной прогон только через REST, с передачей
 * работы между ролями: диспетчер, кладовщик, караван-мастер, охранник. Каждый шаг проверяет ответ, статус,
 * историю статусов и запись аудита; итог финансового отчёта считается в тесте независимо от FinanceCalculator
 * по фактическим данным рейса (сутки, ставки, резерв, пошлина, стоимость перевозки).
 *
 * <p>BC-01 — полный цикл: заявка → команда → манифест → припасы → READY → LOADED/DEPARTED → CHECKPOINT →
 * GATE (CAMP_SEARCHLIGHT, пошлина 120 CAPS по тарифу NCR) → INCIDENT HIGH (EN_ROUTE → DELAYED) → recovery →
 * возобновление движения → DELIVERED → приёмка → CLOSED → финансовый отчёт и выгрузка .holo. По пути
 * проверяются блокеры ручного перехода в DELIVERED и закрытия до приёмки.
 *
 * <p>BC-02 — альтернативная ветвь READY → CANCELLED: отмена возвращает зарезервированные припасы складу
 * (другой рейс той же организации снова может зарезервировать все 50 единиц каждого вида), а отменённый рейс
 * больше не принимает полевые события.
 */
class CaravanCycleTest extends TripIntegrationTestBase {

    private static final String GATE_CODE = "CAMP_SEARCHLIGHT";
    private static final String GATE_NAME = "Camp Searchlight";
    /** Подтверждённая пошлина КПП: тариф NCR из заглушки (120 CAPS), валюта совпадает — квитанция не нужна. */
    private static final BigDecimal TOLL = new BigDecimal("120");
    /** Стоимость перевозки, вводимая диспетчером в отчёт (UC-21). */
    private static final BigDecimal FEE = new BigDecimal("5000");
    /** Ставки команды, крышек в сутки (UC-31): мастер 150, каждый охранник 100. */
    private static final int MASTER_RATE = 150;
    private static final int GUARD_RATE = 100;
    /** Цены припасов, вводимые диспетчером в отчёт; резерв — по 10 единиц каждого вида. */
    private static final Map<String, BigDecimal> SUPPLY_PRICES = supplyPrices();

    @Autowired
    private MongoTemplate mongo;

    // ================================================================== BC-01: полный бизнес-цикл

    @Test
    @DisplayName("BC-01 / UC-1…UC-22: полный бизнес-цикл рейса с передачей ролей — заявка → команда → манифест → припасы → "
            + "READY → LOADED/DEPARTED → CHECKPOINT → GATE (CAMP_SEARCHLIGHT, 120 CAPS) → INCIDENT HIGH (DELAYED) → "
            + "recovery → возобновление → DELIVERED → приёмка → CLOSED → финансовый отчёт с точной суммой 3532.50 и .holo")
    void fullBusinessCycleWithRoleHandoff() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        MockHttpSession dispatcher = org.as("DISPATCHER");
        MockHttpSession keeper = org.as("WAREHOUSE_KEEPER");
        String base = "/api/requests/" + requestId;
        String events = base + "/events";

        // UC-1: заявка создана диспетчером, статус DRAFT, история содержит стартовую запись.
        assertThat(statusOf(org, requestId)).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("select count(*) from caravan_request where organization_id = ?", Integer.class,
                org.id())).isEqualTo(1);

        // UC-9: диспетчер назначает команду. Риск «Средний» (52) требует 4 охранников: мастер + 4 охранника.
        JsonNode team = prepareTeam(org, requestId);
        assertThat(team.get("missingRoles")).isEmpty();
        JsonNode crewNodes = team.get("crew");
        assertThat(crewNodes).hasSize(5);
        assertThat(texts(crewNodes, "role")).containsExactly("CARAVAN_MASTER", "GUARD", "GUARD", "GUARD", "GUARD");
        UUID masterId = org.userId("CARAVAN_MASTER");
        UUID guardId = org.userId("GUARD");
        assertThat(crewNodes.get(0).get("userId").asText()).isEqualTo(masterId.toString());
        assertThat(crewNodes.get(1).get("userId").asText()).isEqualTo(guardId.toString());
        assertThat(crewNodes.get(1).get("extraGuard").asBoolean()).isFalse();
        long extraGuards = 0;
        for (JsonNode member : crewNodes) {
            if (member.get("extraGuard").asBoolean()) {
                extraGuards++;
            }
        }
        assertThat(extraGuards).as("дополнительные охранники сверх обязательных ролей").isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from trip_crew_member where request_id = ?", Integer.class,
                requestId)).isEqualTo(5);
        MockHttpSession master = master(org, requestId);

        // UC-11: кладовщик сохраняет манифест из двух позиций с пломбой DEFAULT_SEAL.
        JsonNode manifest = prepareManifest(org, requestId, DEFAULT_SEAL);
        assertThat(manifest.get("items")).hasSize(2);
        assertThat(jdbc.queryForList("select seal_code from cargo_manifest_item where request_id = ?", String.class,
                requestId)).containsOnly(DEFAULT_SEAL);

        // UC-13: кладовщик принимает по 50 единиц каждого вида и резервирует по 10; доступно по 40.
        JsonNode balances = prepareSupplies(org, requestId);
        assertThat(texts(balances, "kind")).contains("WATER", "FOOD", "AMMUNITION", "MEDICAL");
        JsonNode reservedBalances = reservedBalances(balances);
        assertThat(texts(reservedBalances, "kind"))
                .containsExactlyInAnyOrder("WATER", "FOOD", "AMMUNITION", "MEDICAL");
        for (JsonNode balance : reservedBalances) {
            assertThat(balance.get("reserved").asInt()).as(balance.get("kind").asText()).isEqualTo(10);
            assertThat(balance.get("available").asLong()).as(balance.get("kind").asText()).isEqualTo(40);
        }
        Map<String, Integer> reserved = reservedSupplies(requestId);
        assertThat(reserved).containsOnlyKeys("WATER", "FOOD", "AMMUNITION", "MEDICAL")
                .containsEntry("WATER", 10).containsEntry("FOOD", 10)
                .containsEntry("AMMUNITION", 10).containsEntry("MEDICAL", 10);

        // UC-2: диспетчер переводит DRAFT → READY (команда, манифест и припасы на месте).
        changeStatus(dispatcher, requestId, "READY", "Рейс укомплектован");
        assertThat(statusOf(org, requestId)).isEqualTo("READY");

        // UC-14, UC-16: хронология рейса — вчерашний выход, сегодняшняя доставка (двое суток оплаты).
        OffsetDateTime departedAt = now().minusDays(1);
        OffsetDateTime loadedAt = departedAt.minusMinutes(30);
        OffsetDateTime checkpoint1At = departedAt.plusHours(1);
        OffsetDateTime gateAt = departedAt.plusHours(2);
        OffsetDateTime incidentAt = departedAt.plusHours(3);
        OffsetDateTime checkpoint2At = departedAt.plusHours(4);

        // Загрузка: мастер, статус остаётся READY.
        JsonNode loaded = body(postJson(master, events, eventBody("LOADED", loadedAt)).andExpect(status().isOk()));
        assertThat(loaded.get("kind").asText()).isEqualTo("LOADED");
        assertThat(loaded.get("actorId").asText()).isEqualTo(masterId.toString());
        assertThat(statusOf(org, requestId)).isEqualTo("READY");

        // Выход: событие DEPARTED переводит READY → EN_ROUTE.
        JsonNode departed = body(postJson(master, events, eventBody("DEPARTED", departedAt))
                .andExpect(status().isOk()));
        assertThat(departed.get("kind").asText()).isEqualTo("DEPARTED");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");

        // UC-17: первая контрольная точка маршрута Primm → Novac — Nipton.
        JsonNode checkpoint1 = body(postJson(master, events,
                eventBody(UUID.randomUUID(), "CHECKPOINT", checkpoint1At, Map.of("position", 1)))
                .andExpect(status().isOk()));
        assertThat(checkpoint1.get("point").get("position").asInt()).isEqualTo(1);
        assertThat(checkpoint1.get("point").get("code").asText()).isEqualTo("NIPTON");

        // UC-18, UC-24: КПП Camp Searchlight, пошлина совпадает с тарифом NCR (120 CAPS) — сумма и дата тарифа
        // сохраняются из котировки; NCR запрошен ровно один раз.
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("code", GATE_CODE);
        gate.put("amount", TOLL);
        gate.put("currency", "CAPS");
        JsonNode gateEvent = body(postJson(master, events,
                eventBody(UUID.randomUUID(), "GATE", gateAt, Map.of("gate", gate))).andExpect(status().isOk()));
        JsonNode passage = gateEvent.get("gate");
        assertThat(passage.get("code").asText()).isEqualTo(GATE_CODE);
        assertThat(passage.get("name").asText()).isEqualTo(GATE_NAME);
        assertThat(decimal(passage.get("amount"))).isEqualByComparingTo(TOLL);
        assertThat(passage.get("currency").asText()).isEqualTo("CAPS");
        assertThat(passage.get("tariffAsOf").isNull()).as("дата тарифа NCR должна быть сохранена").isFalse();
        EXTERNAL.verify(1, getRequestedFor(urlEqualTo("/ncr/tolls/" + GATE_CODE)));

        // UC-19: охранник (назначенный участник рейса) фиксирует инцидент HIGH → система переводит EN_ROUTE → DELAYED.
        UUID incidentId = UUID.randomUUID();
        Map<String, Object> incident = new LinkedHashMap<>();
        incident.put("type", "ATTACK");
        incident.put("severity", "HIGH");
        incident.put("description", "  Налёт рейдеров у Nipton  ");
        incident.put("participants", List.of(guardId.toString()));
        Map<String, Object> incidentExtra = new LinkedHashMap<>();
        incidentExtra.put("incident", incident);
        JsonNode incidentEvent = body(postJson(org.as("GUARD"), events,
                eventBody(incidentId, "INCIDENT", incidentAt, incidentExtra)).andExpect(status().isOk()));
        assertThat(incidentEvent.get("kind").asText()).isEqualTo("INCIDENT");
        assertThat(incidentEvent.get("actorId").asText()).isEqualTo(guardId.toString());
        assertThat(incidentEvent.get("incident").get("severity").asText()).isEqualTo("HIGH");
        assertThat(incidentEvent.get("incident").get("type").asText()).isEqualTo("ATTACK");
        assertThat(incidentEvent.get("incident").get("description").asText()).isEqualTo("Налёт рейдеров у Nipton");
        assertThat(incidentEvent.get("incident").get("participants").get(0).asText()).isEqualTo(guardId.toString());
        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        Map<String, Object> delayRow = jdbc.queryForMap("select from_status, actor_role, actor_name, reason "
                + "from request_status_history where request_id = ? and to_status = 'DELAYED'", requestId);
        assertThat(delayRow).containsEntry("from_status", "EN_ROUTE").containsEntry("actor_role", "SYSTEM")
                .containsEntry("actor_name", "Система");
        assertThat((String) delayRow.get("reason")).contains(incidentId.toString());

        // UC-20: диспетчер запрашивает помощь по инциденту (один RecoveryRequest на инцидент).
        JsonNode recovery = body(postJson(dispatcher, base + "/incidents/" + incidentId + "/recovery",
                Map.of("kind", "SUPPORT", "detail", "  Выслать подмогу из Nipton  ")).andExpect(status().isOk()));
        assertThat(recovery.get("kind").asText()).isEqualTo("SUPPORT");
        assertThat(recovery.get("detail").asText()).isEqualTo("Выслать подмогу из Nipton");
        assertThat(recovery.get("actorId").asText()).isEqualTo(org.userId("DISPATCHER").toString());
        assertThat(jdbc.queryForObject("select count(*) from trip_recovery_request where incident_id = ?",
                Integer.class, incidentId)).isEqualTo(1);

        // UC-2, UC-20: диспетчер возобновляет движение DELAYED → EN_ROUTE.
        changeStatus(dispatcher, requestId, "EN_ROUTE", "Движение возобновлено");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");

        // Руками, через /status, доставку не подтвердить: нужна карточка доставки (блокер 409).
        postJson(master, base + "/status", Map.of("targetStatus", "DELIVERED", "reason", "Ручная отметка"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Заполните подтверждение доставки в карточке рейса"));
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");

        // UC-17: вторая контрольная точка — Novac.
        JsonNode checkpoint2 = body(postJson(master, events,
                eventBody(UUID.randomUUID(), "CHECKPOINT", checkpoint2At, Map.of("position", 2)))
                .andExpect(status().isOk()));
        assertThat(checkpoint2.get("point").get("position").asInt()).isEqualTo(2);
        assertThat(checkpoint2.get("point").get("code").asText()).isEqualTo("NOVAC");

        // UC-14: мастер подтверждает доставку с целой пломбой → DELIVERED.
        JsonNode delivery = deliver(org, requestId, DEFAULT_SEAL);
        assertThat(delivery.get("sealMatches").asBoolean()).isTrue();
        assertThat(delivery.get("sealIntact").asBoolean()).isTrue();
        OffsetDateTime deliveredAt = OffsetDateTime.parse(delivery.get("deliveredAt").asText());
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");

        // До приёмки закрыть рейс нельзя: 409 и статус не меняется.
        postJson(dispatcher, base + "/status", Map.of("targetStatus", "CLOSED", "reason", "Закрыть без приёмки"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Завершите сверку манифеста при приёмке"));
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");

        // UC-15: кладовщик принимает груз без расхождений: количества из манифеста, пломба цела и совпадает.
        JsonNode reception = receive(org, requestId, DEFAULT_SEAL);
        assertThat(reception.get("matches").asBoolean()).isTrue();
        assertThat(reception.get("lines")).hasSize(2);
        assertThat(reception.get("actorId").asText()).isEqualTo(org.userId("WAREHOUSE_KEEPER").toString());
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");

        // UC-2: диспетчер закрывает рейс DELIVERED → CLOSED; терминальный статус без переходов.
        changeStatus(dispatcher, requestId, "CLOSED", "Рейс завершён и принят");
        assertThat(statusOf(org, requestId)).isEqualTo("CLOSED");
        JsonNode statusInfo = body(getJson(dispatcher, base + "/status").andExpect(status().isOk()));
        assertThat(statusInfo.get("terminal").asBoolean()).isTrue();
        assertThat(statusInfo.get("transitions")).isEmpty();

        // UC-31: диспетчер назначает ставки команде через PATCH /api/users/{id}/rate (мастер 150, охрана 100).
        List<CrewPay> crew = assignRates(org, crewNodes);

        // UC-21, UC-22: диспетчер вводит стоимость перевозки 5000 CAPS и цены припасов и формирует отчёт.
        int days = tripDays(departedAt, deliveredAt);
        assertThat(days).as("рейс ДОЛЖЕН занимать двое суток: вчерашний выход и сегодняшняя доставка").isEqualTo(2);
        BigDecimal expected = expectedTotal(crew, reserved, days);
        assertThat(expected).as("независимый расчёт: 5000 − 120 − 1100 − 247.50").isEqualByComparingTo("3532.50");

        JsonNode generated = body(postJson(dispatcher, base + "/finance-report", financeInput(false))
                .andExpect(status().isOk()));
        JsonNode report = generated.get("report");
        assertThat(report.isNull()).isFalse();
        assertThat(decimal(report.get("totalCaps"))).isEqualByComparingTo(expected);
        assertThat(generated.get("missing")).isEmpty();
        assertThat(generated.get("receptionRecorded").asBoolean()).isTrue();
        int expectedEntries = 1 + crew.size() + reserved.size() + 1;
        assertThat(report.get("entries")).hasSize(expectedEntries);

        // Расшифровка: доход, оплата команды, припасы, пошлина — и сумма строк равна итогу.
        JsonNode entries = report.get("entries");
        BigDecimal sumOfEntries = BigDecimal.ZERO;
        for (JsonNode line : entries) {
            sumOfEntries = sumOfEntries.add(decimal(line.get("caps")));
        }
        assertThat(sumOfEntries).as("сумма строк отчёта").isEqualByComparingTo(expected);

        JsonNode income = entry(entries, "Доход: стоимость перевозки");
        assertThat(decimal(income.get("amount"))).isEqualByComparingTo(FEE);
        assertThat(income.get("currency").asText()).isEqualTo("CAPS");
        assertThat(decimal(income.get("caps"))).isEqualByComparingTo(FEE);

        for (CrewPay member : crew) {
            JsonNode pay = entry(entries, "Оплата команды: " + member.name() + " (");
            assertThat(pay.get("label").asText()).endsWith("— " + member.rate() + " кр./сут. × " + days + " сут.");
            assertThat(decimal(pay.get("caps")))
                    .isEqualByComparingTo(BigDecimal.valueOf(-(long) member.rate() * days));
        }
        for (Map.Entry<String, Integer> supply : reserved.entrySet()) {
            JsonNode line = entry(entries, "Припасы: " + supply.getKey() + " × " + supply.getValue());
            assertThat(decimal(line.get("caps"))).isEqualByComparingTo(
                    SUPPLY_PRICES.get(supply.getKey()).multiply(BigDecimal.valueOf(supply.getValue())).negate());
        }
        JsonNode toll = entry(entries, "Пошлина КПП: " + GATE_NAME);
        assertThat(decimal(toll.get("amount"))).isEqualByComparingTo(TOLL);
        assertThat(toll.get("currency").asText()).isEqualTo("CAPS");
        assertThat(decimal(toll.get("caps"))).isEqualByComparingTo(TOLL.negate());

        // Контрольные чтения PostgreSQL и журнала аудита.
        assertThat(jdbc.queryForObject("select count(*) from trip_finance_report where request_id = ?",
                Integer.class, requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select (document->>'totalCaps')::numeric from trip_finance_report "
                + "where request_id = ?", BigDecimal.class, requestId)).isEqualByComparingTo(expected);
        assertThat(jdbc.queryForObject("select jsonb_array_length(document->'entries') from trip_finance_report "
                + "where request_id = ?", Integer.class, requestId)).isEqualTo(expectedEntries);
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isZero();

        // UC-22: выгрузка .holo совпадает с сохранённым отчётом и не меняет его.
        MvcResult tape = getJson(dispatcher, base + "/finance-report/holotape")
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"trip-" + requestId + ".holo\""))
                .andReturn();
        JsonNode holotape = body(tape);
        assertThat(decimal(holotape.get("totalCaps"))).isEqualByComparingTo(expected);
        assertThat(labels(holotape.get("entries"))).containsExactlyElementsOf(labels(entries));

        // UC-21: обзор отчёта показывает сохранённый итог и не содержит пробелов.
        JsonNode overview = body(getJson(dispatcher, base + "/finance-report").andExpect(status().isOk()));
        assertThat(decimal(overview.get("report").get("totalCaps"))).isEqualByComparingTo(expected);
        assertThat(overview.get("missing")).isEmpty();

        // История статусов: все переходы цикла в хронологическом порядке, включая системную задержку.
        JsonNode history = body(getJson(dispatcher, base + "/status-history").andExpect(status().isOk()));
        assertThat(texts(history, "toStatus")).containsExactly(
                "DRAFT", "READY", "EN_ROUTE", "DELAYED", "EN_ROUTE", "DELIVERED", "CLOSED");
        JsonNode delay = history.get(3);
        assertThat(delay.get("fromStatus").asText()).isEqualTo("EN_ROUTE");
        assertThat(delay.get("actorRole").asText()).isEqualTo("SYSTEM");
        assertThat(delay.get("reason").asText()).contains(incidentId.toString());
        JsonNode resumed = history.get(4);
        assertThat(resumed.get("fromStatus").asText()).isEqualTo("DELAYED");
        assertThat(resumed.get("actorRole").asText()).isEqualTo("DISPATCHER");
        assertThat(resumed.get("reason").asText()).isEqualTo("Движение возобновлено");

        // Обзор выездных операций: точки маршрута, КПП, события, помощь и приёмка.
        JsonNode operations = body(getJson(dispatcher, base + "/operations").andExpect(status().isOk()));
        assertThat(texts(operations.get("points"), "code")).containsExactly("NIPTON", "NOVAC");
        assertThat(texts(operations.get("gates"), "code")).containsExactly(GATE_CODE);
        assertThat(texts(operations.get("events"), "kind")).containsExactly(
                "LOADED", "DEPARTED", "CHECKPOINT", "GATE", "INCIDENT", "CHECKPOINT");
        assertThat(operations.get("recoveries")).hasSize(1);
        assertThat(operations.get("recoveries").get(0).get("incidentId").asText()).isEqualTo(incidentId.toString());
        assertThat(operations.get("reception").get("matches").asBoolean()).isTrue();

        // Журнал аудита MongoDB: каждый шаг цикла оставил ровно одну запись (кроме двух КПП и четырёх приёмов на склад).
        Map<String, Long> expectedAudits = new LinkedHashMap<>();
        expectedAudits.put("REQUEST_CREATED", 1L);
        expectedAudits.put("TRIP_CREW_CHANGED", 1L);
        expectedAudits.put("CARGO_MANIFEST_SAVED", 1L);
        expectedAudits.put("SUPPLY_STOCK_RECEIVED", 4L);
        expectedAudits.put("TRIP_SUPPLIES_RESERVED", 1L);
        expectedAudits.put("REQUEST_STATUS_CHANGED", 5L);
        expectedAudits.put("TRIP_LOADED", 1L);
        expectedAudits.put("TRIP_DEPARTED", 1L);
        expectedAudits.put("TRIP_CHECKPOINT", 2L);
        expectedAudits.put("TRIP_GATE", 1L);
        expectedAudits.put("TRIP_INCIDENT", 1L);
        expectedAudits.put("TRIP_RECOVERY_REQUESTED", 1L);
        expectedAudits.put("DELIVERY_CONFIRMED", 1L);
        expectedAudits.put("TRIP_RECEPTION_COMPLETED", 1L);
        expectedAudits.put("FINANCE_REPORT_GENERATED", 1L);
        expectedAudits.put("FINANCE_REPORT_REPLACED", 0L);
        expectedAudits.put("USER_RATE_CHANGED", (long) crew.size());
        expectedAudits.forEach((type, count) ->
                assertThat(auditCount(org, type)).as("аудит %s", type).isEqualTo(count));
        List<AuditEvent> delayedAudits = mongo.find(Query.query(Criteria.where("organizationId").is(org.id())
                .and("type").is("REQUEST_STATUS_CHANGED").and("details.to").is("DELAYED")), AuditEvent.class);
        assertThat(delayedAudits).singleElement().satisfies(e -> {
            assertThat(e.getActor()).isEqualTo("SYSTEM");
            assertThat(String.valueOf(e.getDetails().get("reason"))).contains(incidentId.toString());
        });

        // Контрольные выборки PostgreSQL: события, КПП, помощь, приёмка, доставка, команда.
        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, requestId))
                .isEqualTo("CLOSED");
        assertThat(jdbc.queryForList("select kind from trip_field_event where request_id = ? order by sequence_no",
                String.class, requestId)).containsExactly(
                "LOADED", "DEPARTED", "CHECKPOINT", "GATE", "INCIDENT", "CHECKPOINT");
        Map<String, Object> gateDoc = jdbc.queryForMap("select document->'gate'->>'code' as code, "
                + "document->'gate'->>'amount' as amount, document->'gate'->>'currency' as currency, "
                + "document->'gate'->>'tariffAsOf' as tariff_as_of from trip_field_event "
                + "where request_id = ? and kind = 'GATE'", requestId);
        assertThat(gateDoc).containsEntry("code", GATE_CODE).containsEntry("amount", "120")
                .containsEntry("currency", "CAPS");
        assertThat(gateDoc.get("tariff_as_of")).isNotNull();
        assertThat(jdbc.queryForObject("select seal_code from delivery_confirmation where request_id = ?",
                String.class, requestId)).isEqualTo(DEFAULT_SEAL);
        assertThat(jdbc.queryForObject("select count(*) from trip_reception where request_id = ?", Integer.class,
                requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from trip_crew_member where request_id = ?", Integer.class,
                requestId)).isEqualTo(5);
    }

    // ================================================================== BC-02: READY → CANCELLED и возврат резерва

    @Test
    @DisplayName("BC-02 / UC-2 альт. 1а, UC-13, FR-3, FR-8: отмена рейса в READY возвращает резерв припасов — другой рейс "
            + "той же организации снова резервирует все 50 единиц каждого вида, а отменённый рейс не принимает события")
    void cancellingReadyTripReturnsReservedSupplies() throws Exception {
        TestOrg org = newOrganization();
        MockHttpSession dispatcher = org.as("DISPATCHER");
        MockHttpSession keeper = org.as("WAREHOUSE_KEEPER");

        UUID cancelledId = newRequest(org, 1000);
        prepareTeam(org, cancelledId);
        prepareManifest(org, cancelledId, DEFAULT_SEAL);
        prepareSupplies(org, cancelledId);
        changeStatus(dispatcher, cancelledId, "READY", "Рейс укомплектован");

        // Пока рейс в READY и не отменён, его резерв (10 каждого вида) удерживает склад: свободно по 40.
        JsonNode before = reservedBalances(supplyBalances(org, cancelledId));
        for (JsonNode balance : before) {
            assertThat(balance.get("reserved").asInt()).as(balance.get("kind").asText()).isEqualTo(10);
            assertThat(balance.get("available").asLong()).as(balance.get("kind").asText()).isEqualTo(40);
        }

        // Второй рейс той же организации: до отмены первого все 50 единиц FOOD зарезервировать нельзя (409).
        UUID nextId = newRequest(org, 1000);
        putJson(keeper, "/api/requests/" + nextId + "/supplies", List.of(Map.of("kind", "FOOD", "quantity", 50)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Еда: требуется 50, доступно 40"));
        assertThat(jdbc.queryForObject("select count(*) from trip_supply_reservation where request_id = ?",
                Integer.class, nextId)).isZero();

        // READY → CANCELLED диспетчером: причина сохраняется в истории и аудите.
        JsonNode cancelled = changeStatus(dispatcher, cancelledId, "CANCELLED", "Клиент отказался от рейса");
        assertThat(cancelled.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, cancelledId))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForList("select to_status from request_status_history where request_id = ? "
                + "order by occurred_at", String.class, cancelledId)).containsExactly("DRAFT", "READY", "CANCELLED");
        assertThat(auditCount(org, "REQUEST_STATUS_CHANGED")).isEqualTo(2);
        List<AuditEvent> cancelAudits = mongo.find(Query.query(Criteria.where("organizationId").is(org.id())
                .and("type").is("REQUEST_STATUS_CHANGED").and("details.to").is("CANCELLED")), AuditEvent.class);
        assertThat(cancelAudits).singleElement().satisfies(e -> {
            assertThat(e.getActor()).isEqualTo("DISPATCHER");
            assertThat(e.getDetails()).containsEntry("from", "READY").containsEntry("to", "CANCELLED")
                    .containsEntry("reason", "Клиент отказался от рейса");
        });
        JsonNode statusInfo = body(getJson(dispatcher, "/api/requests/" + cancelledId + "/status")
                .andExpect(status().isOk()));
        assertThat(statusInfo.get("terminal").asBoolean()).isTrue();
        assertThat(statusInfo.get("transitions")).isEmpty();

        // Резерв отменённого рейса больше не удерживает склад: кладовщик видит свободными все 50 единиц каждого вида.
        JsonNode after = reservedBalances(supplyBalances(org, cancelledId));
        for (JsonNode balance : after) {
            assertThat(balance.get("reserved").asInt()).as(balance.get("kind").asText()).isEqualTo(10);
            assertThat(balance.get("available").asLong()).as("возвращено складу: %s", balance.get("kind").asText())
                    .isEqualTo(50);
        }
        // Физический остаток склада не изменился — по 50 каждого вида.
        for (Map.Entry<String, Integer> stock : stock(org).entrySet()) {
            assertThat(stock.getValue()).as("остаток склада: %s", stock.getKey()).isEqualTo(50);
        }

        // Второй рейс теперь резервирует все 50 единиц каждого вида — склад доступен полностью.
        List<Map<String, Object>> reserveAll = new ArrayList<>();
        for (String kind : List.of("WATER", "FOOD", "AMMUNITION", "MEDICAL")) {
            reserveAll.add(Map.of("kind", kind, "quantity", 50));
        }
        JsonNode reservedByNext = reservedBalances(body(putJson(keeper, "/api/requests/" + nextId + "/supplies",
                reserveAll).andExpect(status().isOk())));
        assertThat(reservedByNext).hasSize(4);
        for (JsonNode balance : reservedByNext) {
            assertThat(balance.get("reserved").asInt()).as(balance.get("kind").asText()).isEqualTo(50);
            assertThat(balance.get("available").asLong()).as(balance.get("kind").asText()).isZero();
        }
        assertThat(reservedSupplies(nextId)).containsEntry("FOOD", 50).containsEntry("WATER", 50);
        assertThat(jdbc.queryForObject("select count(*) from trip_supply_reservation where request_id = ?",
                Integer.class, cancelledId)).as("исторические строки резерва отменённого рейса сохраняются")
                .isEqualTo(4);

        // Отменённый рейс не принимает полевые события: выход даёт 409, статус остаётся CANCELLED.
        postJson(master(org, cancelledId), "/api/requests/" + cancelledId + "/events",
                eventBody("LOADED", now())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Действие недоступно в текущем статусе рейса"));
        assertThat(statusOf(org, cancelledId)).isEqualTo("CANCELLED");

        // Команда отменённого рейса свободна: в списке сотрудников второго рейса мастер и охранник не заняты.
        JsonNode staff = body(getJson(dispatcher, "/api/requests/" + nextId + "/staff").andExpect(status().isOk()));
        for (JsonNode member : staff) {
            String id = member.get("id").asText();
            if (id.equals(org.userId("CARAVAN_MASTER").toString()) || id.equals(org.userId("GUARD").toString())) {
                assertThat(member.path("busyRequestId").isNull() || member.path("busyRequestId").isMissingNode())
                        .as("сотрудник %s свободен после отмены рейса", member.get("name").asText()).isTrue();
            }
        }
    }

    // ================================================================== помощники

    private record CrewPay(UUID userId, String name, String role, int rate) {
    }

    private static Map<String, BigDecimal> supplyPrices() {
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        prices.put("WATER", new BigDecimal("2.50"));
        prices.put("FOOD", new BigDecimal("3.00"));
        prices.put("AMMUNITION", new BigDecimal("7.25"));
        prices.put("MEDICAL", new BigDecimal("12.00"));
        return prices;
    }

    /** Тело TripOperations.FinanceInput: перевозка 5000 CAPS, цены припасов, без курсов (пошлина в CAPS), replace. */
    private static Map<String, Object> financeInput(boolean replace) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deliveryFee", Map.of("amount", FEE, "currency", "CAPS"));
        body.put("supplyPrices", SUPPLY_PRICES);
        body.put("rates", Map.of());
        body.put("replace", replace);
        return body;
    }

    /**
     * UC-31: назначает ставки через PATCH /api/users/{id}/rate и сверяет app_user.rate_caps.
     * Мастеру — 150, каждому охраннику — 100 крышек в сутки; возвращает список для независимого расчёта.
     */
    private List<CrewPay> assignRates(TestOrg org, JsonNode crewNodes) throws Exception {
        List<CrewPay> crew = new ArrayList<>();
        for (JsonNode member : crewNodes) {
            UUID userId = UUID.fromString(member.get("userId").asText());
            String role = member.get("role").asText();
            int rate = "CARAVAN_MASTER".equals(role) ? MASTER_RATE : GUARD_RATE;
            mvc.perform(patch("/api/users/" + userId + "/rate").session(org.as("DISPATCHER"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("rateCaps", rate))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.rateCaps").value(rate));
            assertThat(jdbc.queryForObject("select rate_caps from app_user where id = ?", Integer.class, userId))
                    .as("ставка %s", member.get("name").asText()).isEqualTo(rate);
            crew.add(new CrewPay(userId, member.get("name").asText(), role, rate));
        }
        return crew;
    }

    /** Сутки рейса: от календарной даты выхода до даты доставки (UTC) включительно, не меньше 1. */
    private static int tripDays(OffsetDateTime departedAt, OffsetDateTime deliveredAt) {
        java.time.LocalDate from = departedAt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        java.time.LocalDate to = deliveredAt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        return (int) Math.max(1, ChronoUnit.DAYS.between(from, to) + 1);
    }

    /**
     * Независимый расчёт итога в крышках по фактическим данным рейса:
     * стоимость перевозки − Σ(ставка × сутки) − Σ(цена припаса × резерв) − пошлина КПП.
     */
    private static BigDecimal expectedTotal(List<CrewPay> crew, Map<String, Integer> reserved, int days) {
        BigDecimal total = FEE;
        for (CrewPay member : crew) {
            total = total.subtract(BigDecimal.valueOf((long) member.rate() * days));
        }
        for (Map.Entry<String, Integer> supply : reserved.entrySet()) {
            total = total.subtract(SUPPLY_PRICES.get(supply.getKey()).multiply(BigDecimal.valueOf(supply.getValue())));
        }
        return total.subtract(TOLL).setScale(2, RoundingMode.HALF_UP);
    }

    /** Резерв припасов рейса (trip_supply_reservation): вид → количество. */
    private Map<String, Integer> reservedSupplies(UUID requestId) {
        Map<String, Integer> result = new LinkedHashMap<>();
        jdbc.queryForList("select kind, quantity from trip_supply_reservation where request_id = ?", requestId)
                .forEach(row -> result.put((String) row.get("kind"), ((Number) row.get("quantity")).intValue()));
        return result;
    }

    /** Только виды припасов с ненулевым резервом (ответ preparation содержит и остальные виды склада). */
    private static JsonNode reservedBalances(JsonNode supplies) {
        List<JsonNode> reserved = new ArrayList<>();
        supplies.forEach(balance -> {
            if (balance.get("reserved").asInt() > 0) {
                reserved.add(balance);
            }
        });
        com.fasterxml.jackson.databind.node.ArrayNode result = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
        result.addAll(reserved);
        return result;
    }

    /** Балансы припасов глазами кладовщика (GET /preparation: reserved и доступно). */
    private JsonNode supplyBalances(TestOrg org, UUID requestId) throws Exception {
        return body(getJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + requestId + "/preparation")
                .andExpect(status().isOk())).get("supplies");
    }

    /** Остаток склада организации по видам (supply_stock). */
    private Map<String, Integer> stock(TestOrg org) {
        Map<String, Integer> result = new LinkedHashMap<>();
        jdbc.queryForList("select kind, quantity from supply_stock where organization_id = ? order by kind", org.id())
                .forEach(row -> result.put((String) row.get("kind"), ((Number) row.get("quantity")).intValue()));
        return result;
    }

    private long auditCount(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> result = new ArrayList<>();
        array.forEach(node -> result.add(node.path(field).asText()));
        return result;
    }

    private static List<String> labels(JsonNode entries) {
        List<String> result = new ArrayList<>();
        entries.forEach(entry -> result.add(entry.get("label").asText()));
        return result;
    }

    private static BigDecimal decimal(JsonNode node) {
        assertThat(node).as("ожидалось числовое значение").isNotNull();
        assertThat(node.isNull()).isFalse();
        return new BigDecimal(node.asText());
    }

    /** Строка отчёта, подпись которой начинается с prefix (ровно одна). */
    private static JsonNode entry(JsonNode entries, String prefix) {
        List<JsonNode> found = new ArrayList<>();
        entries.forEach(entry -> {
            if (entry.get("label").asText().startsWith(prefix)) {
                found.add(entry);
            }
        });
        assertThat(found).as("строка отчёта «" + prefix + "…»").hasSize(1);
        return found.get(0);
    }
}

package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.karavany.risk.RiskAssessment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-263…INT-276: снимок риска при отказе MongoDB (п. 12), идемпотентность INCIDENT LOW/MEDIUM и GATE с пошлиной
 * (п. 13), повтор пакета с подтверждением доставки (п. 14), параллельные дубли INCIDENT HIGH и GATE (п. 15),
 * коллизия eventId между полевым событием и подтверждением доставки (п. 16).
 * <p>
 * Сбой вспомогательной MongoDB (снимок риска) — деградация по RL-1/RL-4: основная операция PostgreSQL завершается
 * успешно, итоги риска в заявке сохраняются, снимок не пишется/не удаляется, {@code /api/health} показывает
 * {@code riskSnapshots: degraded}. Один {@code eventId} нельзя использовать дважды — ни в полевом журнале
 * ({@code trip_field_event}), ни в подтверждении доставки ({@code delivery_confirmation}), ни между разными рейсами;
 * повтор события с тем же автором и изменённым телом получает 409 (см. docs/DefectFixes.md).
 */
class RiskSnapshotIdempotencyIntegrationTest extends IntegrationGapsTestBase {

    // ================================================================== п. 12: снимок риска и MongoDB

    @Test
    @DisplayName("INT-263 / UC-7, UC-23, FR-7, RL-1, RL-4 — POST /risk-score при отказе записи снимка в MongoDB: 200, "
            + "risk_score в PostgreSQL пересчитан (64), прежний снимок 52 остаётся и его отдаёт GET /risk, нового снимка "
            + "нет, /api/health — riskSnapshots degraded; после восстановления пересчёт сохраняет новый снимок 64")
    void riskRecalculationSurvivesSnapshotWriteFailure() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        assertThat(riskRow(requestId).get("risk_score")).isEqualTo(52);
        assertThat(riskSnapshots(requestId)).isEqualTo(1);
        stubThreatLevels(5, 4);
        long snapshotFailuresBefore = failures("riskSnapshots");
        long auditFailuresBefore = failures("audit");

        doThrow(new InjectedFailure("снимок риска при пересчёте")).when(riskAssessments)
                .save(any(RiskAssessment.class));

        JsonNode recalculated = body(postJson(org.as("DISPATCHER"),
                "/api/requests/" + requestId + "/risk-score", Map.of()).andExpect(status().isOk()));

        // Основная операция (PostgreSQL) выполнена: пересчитанный риск 5 + 4 = 9 → 54 + 10 = 64.
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(64);
        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(riskRow(requestId).get("risk_score")).isEqualTo(64);
        assertThat(riskRow(requestId).get("risk_status")).isEqualTo("OK");
        // Снимок не записан: в MongoDB остался только прежний (создание заявки, 52), его же отдаёт разбор риска.
        assertThat(riskSnapshots(requestId)).isEqualTo(1);
        assertThat(latestSnapshot(requestId).getScore()).isEqualTo(52);
        getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/risk").andExpect(status().isOk())
                .andExpect(jsonPath("$.score").value(52));
        JsonNode health = health();
        assertThat(health.get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("riskSnapshots").get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("riskSnapshots").get("failures").asLong()).isEqualTo(snapshotFailuresBefore + 1);
        assertThat(health.get("riskSnapshots").get("lastError").asText()).isEqualTo("InjectedFailure");
        assertThat(health.get("audit").get("failures").asLong()).isEqualTo(auditFailuresBefore);

        // Восстановление MongoDB: следующий пересчёт сохраняет снимок 64, счётчик отказов не растёт.
        reset(riskAssessments);
        JsonNode afterRecovery = body(postJson(org.as("DISPATCHER"),
                "/api/requests/" + requestId + "/risk-score", Map.of()).andExpect(status().isOk()));
        assertThat(afterRecovery.get("riskScore").asInt()).isEqualTo(64);
        assertThat(riskSnapshots(requestId)).isEqualTo(2);
        assertThat(latestSnapshot(requestId).getScore()).isEqualTo(64);
        getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/risk").andExpect(status().isOk())
                .andExpect(jsonPath("$.score").value(64));
        assertThat(failures("riskSnapshots")).isEqualTo(snapshotFailuresBefore + 1);
        assertThat(failures("audit")).isEqualTo(auditFailuresBefore);
    }

    @Test
    @DisplayName("INT-264 / UC-7, FR-7, RL-1, RL-4 — DELETE /risk при отказе удаления снимков в MongoDB: 200, в "
            + "PostgreSQL риск сброшен в «Н/Д», прежний снимок остался, /api/health — riskSnapshots degraded; после "
            + "восстановления POST /risk-score снова считает риск и сохраняет новый снимок")
    void riskResetSurvivesSnapshotDeleteFailure() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        assertThat(riskSnapshots(requestId)).isEqualTo(1);
        long snapshotFailuresBefore = failures("riskSnapshots");
        long auditFailuresBefore = failures("audit");

        doThrow(new InjectedFailure("удаление снимков риска")).when(riskAssessments).deleteByRequestId(eq(requestId));

        JsonNode cleared = body(mvc.perform(delete("/api/requests/" + requestId + "/risk")
                        .session(org.as("DISPATCHER")))
                .andExpect(status().isOk()));
        assertThat(cleared.get("riskScore").isNull()).isTrue();
        assertThat(cleared.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(cleared.get("recommendation").isNull()).isTrue();

        // Сброс в PostgreSQL состоялся, а удаление снимка в MongoDB — нет: прежний снимок остался, отказ виден в health.
        Map<String, Object> row = riskRow(requestId);
        assertThat(row.get("risk_score")).isNull();
        assertThat(row.get("risk_status")).isEqualTo("NA");
        assertThat(row.get("recommendation")).isNull();
        assertThat(riskSnapshots(requestId)).isEqualTo(1);
        JsonNode health = health();
        assertThat(health.get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("riskSnapshots").get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("riskSnapshots").get("failures").asLong()).isEqualTo(snapshotFailuresBefore + 1);
        assertThat(health.get("audit").get("failures").asLong()).isEqualTo(auditFailuresBefore);

        reset(riskAssessments);
        JsonNode recalculated = body(postJson(org.as("DISPATCHER"),
                "/api/requests/" + requestId + "/risk-score", Map.of()).andExpect(status().isOk()));
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(52);
        assertThat(recalculated.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(riskSnapshots(requestId)).as("старый снимок + новый после восстановления").isEqualTo(2);
        assertThat(latestSnapshot(requestId).getScore()).isEqualTo(52);
        getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/risk").andExpect(status().isOk())
                .andExpect(jsonPath("$.score").value(52));
        assertThat(failures("riskSnapshots")).isEqualTo(snapshotFailuresBefore + 1);
    }

    // ================================================================== п. 13: идемпотентность INCIDENT и GATE с пошлиной

    @Test
    @DisplayName("INT-265 / UC-19, FR-18, FR-19 — повтор INCIDENT LOW с тем же eventId: тот же ответ, одна карточка "
            + "инцидента, одно уведомление, статус EN_ROUTE, без перехода в DELAYED и один аудит TRIP_INCIDENT")
    void repeatedLowIncidentHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID incidentId = UUID.randomUUID();
        Map<String, Object> incident = incidentBody(incidentId, "LOW", now());

        JsonNode first = sendEvent(master, requestId, incident);
        JsonNode repeated = sendEvent(master, requestId, incident);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(first.get("incident").get("severity").asText()).isEqualTo("LOW");
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(1);
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED", "INCIDENT");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(historyCount(requestId, "DELAYED")).isZero();
        assertThat(statusAuditCount(org, "DELAYED")).isZero();
        assertThat(auditCount(org, "TRIP_INCIDENT")).isEqualTo(1);
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).hasSize(1);
    }

    @Test
    @DisplayName("INT-266 / UC-19, FR-18, FR-19 — повтор INCIDENT MEDIUM с тем же eventId: тот же ответ, одна карточка "
            + "инцидента, одно уведомление, статус EN_ROUTE, без перехода в DELAYED и один аудит TRIP_INCIDENT")
    void repeatedMediumIncidentHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID incidentId = UUID.randomUUID();
        Map<String, Object> incident = incidentBody(incidentId, "MEDIUM", now());

        JsonNode first = sendEvent(master, requestId, incident);
        JsonNode repeated = sendEvent(master, requestId, incident);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(first.get("incident").get("severity").asText()).isEqualTo("MEDIUM");
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(1);
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED", "INCIDENT");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(historyCount(requestId, "DELAYED")).isZero();
        assertThat(statusAuditCount(org, "DELAYED")).isZero();
        assertThat(auditCount(org, "TRIP_INCIDENT")).isEqualTo(1);
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).hasSize(1);
    }

    @Test
    @DisplayName("INT-267 / UC-19, FR-19, FR-20 — инцидент MEDIUM в статусе DELAYED (после HIGH) принимается без смены "
            + "статуса, а его повтор с тем же eventId возвращает тот же ответ: одна вторая карточка, один переход в "
            + "DELAYED, один аудит смены статуса и два аудита TRIP_INCIDENT")
    void incidentInDelayedStatusIsIdempotent() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        JsonNode high = sendEvent(master, requestId, incidentBody(UUID.randomUUID(), "HIGH", now()));
        assertThat(high.get("incident").get("severity").asText()).isEqualTo("HIGH");
        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        assertThat(historyCount(requestId, "DELAYED")).isEqualTo(1);

        UUID secondId = UUID.randomUUID();
        Map<String, Object> second = incidentBody(secondId, "MEDIUM", now());
        JsonNode first = sendEvent(master, requestId, second);
        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        assertThat(historyCount(requestId, "DELAYED")).isEqualTo(1);
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(2);

        JsonNode repeated = sendEvent(master, requestId, second);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(repeated.get("eventId").asText()).isEqualTo(secondId.toString());
        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        assertThat(historyCount(requestId, "DELAYED")).isEqualTo(1);
        assertThat(statusAuditCount(org, "DELAYED")).isEqualTo(1);
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(2);
        assertThat(auditCount(org, "TRIP_INCIDENT")).isEqualTo(2);
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).hasSize(2);
    }

    @Test
    @DisplayName("INT-268 / UC-18, UC-24, FR-18, FR-22 — повтор GATE с суммой пошлины 120 CAPS тем же eventId: тот же "
            + "ответ, NCR повторно не опрашивается, сумма и tariffAsOf совпадают с первым ответом, одна отметка КПП и "
            + "один аудит")
    void repeatedGateWithTollDoesNotCallNcrAgain() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID gateId = UUID.randomUUID();
        Map<String, Object> gate = gateWithAmountBody(gateId, now(), 120);

        JsonNode first = sendEvent(master, requestId, gate);
        int ncrCallsAfterFirst = ncrCalls().size();
        assertThat(ncrCallsAfterFirst).isEqualTo(1);
        String tariffAsOf = first.get("gate").get("tariffAsOf").asText();
        assertThat(tariffAsOf).isNotBlank();

        JsonNode repeated = sendEvent(master, requestId, gate);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(repeated.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(repeated.get("gate").get("currency").asText()).isEqualTo("CAPS");
        assertThat(repeated.get("gate").get("tariffAsOf").asText()).isEqualTo(tariffAsOf);
        assertThat(ncrCalls()).as("NCR при повторе не вызывается").hasSize(ncrCallsAfterFirst);
        assertThat(gateAmount(gateId)).isEqualByComparingTo("120");
        assertThat(gateTariffAsOf(gateId)).isNotBlank();
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_GATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-269 / UC-18, UC-24, FR-18, FR-22 — повтор GATE с суммой пошлины после того, как NCR стал "
            + "недоступен (503): возвращается прежний ответ с суммой 120 CAPS и тем же tariffAsOf, NCR не опрашивается "
            + "повторно, событие и аудит не дублируются")
    void repeatedGateWithTollSurvivesNcrOutageBetweenAttempts() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID gateId = UUID.randomUUID();
        Map<String, Object> gate = gateWithAmountBody(gateId, now(), 120);
        JsonNode first = sendEvent(master, requestId, gate);
        int ncrCallsAfterFirst = ncrCalls().size();
        assertThat(ncrCallsAfterFirst).isEqualTo(1);

        // Между попытками терминал NCR перестал отвечать (приоритет 1 перекрывает штатный стаб).
        EXTERNAL.stubFor(get(urlPathEqualTo("/ncr/tolls/" + ROUTE_GATE)).atPriority(1)
                .willReturn(aResponse().withStatus(503)));

        JsonNode repeated = sendEvent(master, requestId, gate);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(repeated.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(repeated.get("gate").get("tariffAsOf").asText())
                .isEqualTo(first.get("gate").get("tariffAsOf").asText());
        assertThat(ncrCalls()).as("повтор не обращается к NCR").hasSize(ncrCallsAfterFirst);
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
        assertThat(gateAmount(gateId)).isEqualByComparingTo("120");
        assertThat(auditCount(org, "TRIP_GATE")).isEqualTo(1);
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
    }

    @Test
    @DisplayName("INT-270 / UC-19, FR-18, FR-19 — повтор INCIDENT с тем же eventId и изменённым телом (LOW → HIGH): "
            + "409 «Идентификатор события уже используется» без смены статуса и без второго инцидента")
    void repeatedIncidentWithChangedBodyConflicts() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID incidentId = UUID.randomUUID();
        sendEvent(master, requestId, incidentBody(incidentId, "LOW", now(), "Мелкая стычка"));

        JsonNode error = body(postJson(master, eventsUrl(requestId),
                incidentBody(incidentId, "HIGH", now(), "Налёт рейдеров")).andExpect(status().isConflict()));

        assertThat(error.get("message").asText()).isEqualTo(EVENT_ID_TAKEN);
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(1);
        assertThat(historyCount(requestId, "DELAYED")).isZero();
        assertThat(statusAuditCount(org, "DELAYED")).isZero();
        assertThat(auditCount(org, "TRIP_INCIDENT")).isEqualTo(1);
    }

    // ================================================================== п. 14: пакет после разрыва с доставкой

    @Test
    @DisplayName("INT-271 / UC-14, UC-16…UC-19, FR-15, FR-18 — пакет после разрыва связи, включающий подтверждение "
            + "доставки (LOADED, DEPARTED, CHECKPOINT, GATE, INCIDENT MEDIUM, delivery): первая передача переводит рейс "
            + "в DELIVERED, повтор всего пакета возвращает те же ответы и не даёт второго эффекта ни по одному eventId")
    void replayedBatchIncludingDeliveryHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();
        List<Map<String, Object>> batch = List.of(
                eventBody(UUID.randomUUID(), "LOADED", at.minusMinutes(4), Map.of()),
                eventBody(UUID.randomUUID(), "DEPARTED", at.minusMinutes(3), Map.of()),
                eventBody(UUID.randomUUID(), "CHECKPOINT", at.minusMinutes(2), Map.of("position", 1)),
                gateBody(UUID.randomUUID(), at.minusMinutes(1)),
                incidentBody(UUID.randomUUID(), "MEDIUM", at));
        UUID deliveryId = UUID.randomUUID();
        Map<String, Object> delivery = deliveryBody(deliveryId, DEFAULT_SEAL, true);

        List<JsonNode> firstPass = new ArrayList<>();
        for (Map<String, Object> event : batch) {
            firstPass.add(sendEvent(master, requestId, event));
        }
        JsonNode firstDelivery = body(postJson(master, deliveryUrl(requestId), delivery)
                .andExpect(status().isOk()));
        assertThat(firstDelivery.get("eventId").asText()).isEqualTo(deliveryId.toString());
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");

        // Разрыв: клиент не получил подтверждений и повторяет весь накопленный пакет, включая доставку.
        for (int i = 0; i < batch.size(); i++) {
            assertSameResponse(firstPass.get(i), sendEvent(master, requestId, batch.get(i)), "occurredAt");
        }
        JsonNode repeatedDelivery = body(postJson(master, deliveryUrl(requestId), delivery)
                .andExpect(status().isOk()));
        assertSameResponse(firstDelivery, repeatedDelivery, "deliveredAt");

        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED", "CHECKPOINT", "GATE", "INCIDENT");
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELIVERED");
        assertThat(historyCount(requestId, "EN_ROUTE")).isEqualTo(1);
        assertThat(historyCount(requestId, "DELIVERED")).isEqualTo(1);
        assertThat(statusAuditCount(org, "EN_ROUTE")).isEqualTo(1);
        // Подтверждение доставки пишет DELIVERY_CONFIRMED (ниже), отдельного REQUEST_STATUS_CHANGED для DELIVERED нет.
        assertThat(statusAuditCount(org, "DELIVERED")).isZero();
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select event_id from delivery_confirmation where request_id = ?",
                UUID.class, requestId)).isEqualTo(deliveryId);
        for (String type : List.of("TRIP_LOADED", "TRIP_DEPARTED", "TRIP_CHECKPOINT", "TRIP_GATE", "TRIP_INCIDENT",
                "DELIVERY_CONFIRMED")) {
            assertThat(auditCount(org, type)).as("аудит %s", type).isEqualTo(1);
        }
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).hasSize(1);
    }

    // ================================================================== п. 15: параллельные дубли

    @Test
    @DisplayName("INT-272 / UC-19, FR-19, FR-20 — параллельная отправка одинакового инцидента HIGH из двух сессий "
            + "караван-мастера: оба ответа 200 и совпадают, одна карточка, один переход EN_ROUTE → DELAYED, одна "
            + "история, один аудит инцидента и смены статуса, одно уведомление диспетчеру")
    void concurrentDuplicateHighIncidentHasSingleDelay() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        assertThat(master(org, requestId)).as("рейс ведёт караван-мастер организации")
                .isSameAs(org.as("CARAVAN_MASTER"));
        depart(org, requestId);
        UUID incidentId = UUID.randomUUID();
        Map<String, Object> incident = incidentBody(incidentId, "HIGH", now());
        MockHttpSession first = login(org.login("CARAVAN_MASTER"), PASSWORD);
        MockHttpSession second = login(org.login("CARAVAN_MASTER"), PASSWORD);

        List<MvcResult> results = concurrently(List.of(
                () -> postJson(first, eventsUrl(requestId), incident).andReturn(),
                () -> postJson(second, eventsUrl(requestId), incident).andReturn()));

        assertThat(results).allSatisfy(result -> assertThat(result.getResponse().getStatus()).isEqualTo(200));
        assertSameResponse(body(results.get(0)), body(results.get(1)), "occurredAt");
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(1);
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED", "INCIDENT");
        assertThat(dbStatus(requestId)).isEqualTo("DELAYED");
        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        assertThat(historyCount(requestId, "DELAYED")).isEqualTo(1);
        assertThat(statusAuditCount(org, "DELAYED")).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_INCIDENT")).isEqualTo(1);
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).hasSize(1);
    }

    @Test
    @DisplayName("INT-273 / UC-18, FR-18 — параллельная отправка одинаковой отметки GATE из двух сессий "
            + "караван-мастера: оба ответа 200 и совпадают, одна отметка КПП, один аудит TRIP_GATE, статус EN_ROUTE")
    void concurrentDuplicateGateHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        assertThat(master(org, requestId)).as("рейс ведёт караван-мастер организации")
                .isSameAs(org.as("CARAVAN_MASTER"));
        depart(org, requestId);
        UUID gateId = UUID.randomUUID();
        Map<String, Object> gate = gateBody(gateId, now());
        MockHttpSession first = login(org.login("CARAVAN_MASTER"), PASSWORD);
        MockHttpSession second = login(org.login("CARAVAN_MASTER"), PASSWORD);

        List<MvcResult> results = concurrently(List.of(
                () -> postJson(first, eventsUrl(requestId), gate).andReturn(),
                () -> postJson(second, eventsUrl(requestId), gate).andReturn()));

        assertThat(results).allSatisfy(result -> assertThat(result.getResponse().getStatus()).isEqualTo(200));
        assertSameResponse(body(results.get(0)), body(results.get(1)), "occurredAt");
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from trip_field_event where event_id = ?", Integer.class,
                gateId)).isEqualTo(1);
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED", "GATE");
        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE");
        assertThat(auditCount(org, "TRIP_GATE")).isEqualTo(1);
    }

    // ================================================================== п. 16: коллизия eventId полевого события и доставки

    @Test
    @DisplayName("INT-274 / UC-14, UC-16, FR-15, FR-18 — подтверждение доставки с eventId уже принятого события "
            + "LOADED: 409 без смены статуса, без доставки и без аудита")
    void deliveryWithLoadedEventIdConflicts() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        UUID loadedId = UUID.randomUUID();
        sendEvent(master, requestId, eventBody(loadedId, "LOADED", now().minusMinutes(2), Map.of()));
        sendEvent(master, requestId, eventBody(UUID.randomUUID(), "DEPARTED", now().minusMinutes(1), Map.of()));
        assertThat(dbStatus(requestId)).as("доставка возможна только в пути").isEqualTo("EN_ROUTE");

        JsonNode error = body(postJson(master, deliveryUrl(requestId),
                deliveryBody(loadedId, DEFAULT_SEAL, true)).andExpect(status().isConflict()));

        assertThat(error.get("message").asText()).isNotBlank();
        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();
        assertThat(historyCount(requestId, "DELIVERED")).isZero();
        assertThat(auditCount(org, "DELIVERY_CONFIRMED")).isZero();
        assertThat(eventCount(requestId, "LOADED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-275 / UC-14, UC-18, FR-15, FR-18 — подтверждение доставки с eventId уже принятой отметки "
            + "GATE: 409 без смены статуса, без доставки и без аудита")
    void deliveryWithGateEventIdConflicts() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID gateId = UUID.randomUUID();
        sendEvent(master, requestId, gateBody(gateId, now()));

        JsonNode error = body(postJson(master, deliveryUrl(requestId),
                deliveryBody(gateId, DEFAULT_SEAL, true)).andExpect(status().isConflict()));

        assertThat(error.get("message").asText()).isNotBlank();
        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();
        assertThat(historyCount(requestId, "DELIVERED")).isZero();
        assertThat(auditCount(org, "DELIVERY_CONFIRMED")).isZero();
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-276 / UC-14, UC-16, UC-18, FR-15, FR-18 — полевое событие GATE с eventId уже принятого "
            + "подтверждения доставки другого рейса: 409 без отметки КПП и аудита")
    void fieldEventWithDeliveryEventIdConflicts() throws Exception {
        TestOrg first = newOrganization();
        UUID firstRequest = readyRequest(first);
        depart(first, firstRequest);
        UUID deliveryEventId = UUID.randomUUID();
        postJson(master(first, firstRequest), deliveryUrl(firstRequest),
                deliveryBody(deliveryEventId, DEFAULT_SEAL, true)).andExpect(status().isOk());
        assertThat(dbStatus(firstRequest)).isEqualTo("DELIVERED");

        TestOrg second = newOrganization();
        UUID secondRequest = readyRequest(second);
        depart(second, secondRequest);

        JsonNode error = body(postJson(master(second, secondRequest), eventsUrl(secondRequest),
                gateBody(deliveryEventId, now())).andExpect(status().isConflict()));

        assertThat(error.get("message").asText()).isEqualTo(EVENT_ID_TAKEN);
        assertThat(dbStatus(secondRequest)).isEqualTo("EN_ROUTE");
        assertThat(eventCount(secondRequest, "GATE")).isZero();
        assertThat(auditCount(second, "TRIP_GATE")).isZero();
    }

    // ------------------------------------------------------------------ помощники

    private static List<LoggedRequest> ncrCalls() {
        return EXTERNAL.findAll(getRequestedFor(urlPathEqualTo("/ncr/tolls/" + ROUTE_GATE)));
    }

    /** Свежие данные Wasteland Intel с заданными уровнями двух участков шаблона «Primm → Novac». */
    private void stubThreatLevels(int firstLevel, int secondLevel) throws Exception {
        ResponseDefinitionBuilder response = aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody(json.writeValueAsString(Map.of(
                        "asOf", isoHoursAgo(1),
                        "segments", List.of(
                                Map.of("segment", "PRIMM-NIPTON", "threatLevel", firstLevel,
                                        "threats", List.of("LEGION")),
                                Map.of("segment", "NIPTON-NOVAC", "threatLevel", secondLevel,
                                        "threats", List.of("RADIATION"))))));
        EXTERNAL.stubFor(get(urlPathEqualTo("/threats")).atPriority(1).willReturn(response));
    }
}

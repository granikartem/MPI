package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.domain.RequestStatusHistory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.mock.web.MockHttpSession;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-238…INT-262: откат на последнем шаге для операций, у которых после изменения PostgreSQL идёт запись истории,
 * журнала или снимка (TestPlan 5.2.8, шаг 5; RL-1, RL-4, FR-3).
 * <p>
 * Сбой внедряется {@code @SpyBean} в последнюю зависимость PostgreSQL/аудита операции так, что к моменту отказа
 * строки уже записаны (или запись аудита зарегистрирована после коммита): ожидается ошибка сервера, полное
 * восстановление состояния PostgreSQL и отсутствие событий аудита MongoDB. После снятия заглушки тот же запрос
 * проходит и даёт один бизнес-эффект. Отдельно фиксируется, что сбой аудита MongoDB (он пишется после коммита)
 * операцию не откатывает — это поведение RL-1/RL-4 закреплено в INT-211 и DEG-01…03.
 * <p>
 * Отказы для DRAFT → CANCELLED, создания заявки, команды, манифеста, резерва, DEPARTED, INCIDENT HIGH, доставки и
 * смены маршрута уже проверены в INT-210…INT-220 и INT-237 (TransactionIntegrityIntegrationTest) — здесь только
 * пробелы пп. 7–11 «Известных пробелов покрытия».
 */
class RollbackFinalStepIntegrationTest extends IntegrationGapsTestBase {

    // ================================================================== п. 7: смена статуса

    @Test
    @DisplayName("INT-238 / UC-2, UC-15, FR-2, FR-3 — сбой записи истории на последнем шаге DELIVERED → CLOSED: ошибка "
            + "сервера, рейс остаётся DELIVERED, история без CLOSED, аудит смены статуса не записан; повтор без сбоя "
            + "закрывает рейс, история и аудит получают одну запись CLOSED")
    void closingRolledBackWhenHistoryFails() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        deliver(org, requestId, DEFAULT_SEAL);
        receive(org, requestId, DEFAULT_SEAL);
        List<String> historyBefore = historyStatuses(requestId);
        assertThat(historyBefore).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELIVERED");
        long closedAuditsBefore = statusAuditCount(org, "CLOSED");

        doThrow(new InjectedFailure("запись истории закрытия")).when(statusHistory)
                .saveAndFlush(ArgumentMatchers.<RequestStatusHistory>argThat(h -> h != null
                        && h.getToStatus() == RequestStatus.CLOSED && h.getRequest() != null
                        && requestId.equals(h.getRequest().getId())));

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), statusUrl(requestId),
                Map.of("targetStatus", "CLOSED", "reason", "Рейс завершён")));

        assertThat(dbStatus(requestId)).isEqualTo("DELIVERED");
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(historyStatuses(requestId)).isEqualTo(historyBefore);
        assertThat(historyCount(requestId, "CLOSED")).isZero();
        assertThat(statusAuditCount(org, "CLOSED")).isZero();
        assertThat(statusAuditCount(org, "CLOSED")).isEqualTo(closedAuditsBefore);

        reset(statusHistory);
        JsonNode closed = changeStatus(org.as("DISPATCHER"), requestId, "CLOSED", "Рейс завершён");
        assertThat(closed.get("status").asText()).isEqualTo("CLOSED");
        assertThat(dbStatus(requestId)).isEqualTo("CLOSED");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELIVERED", "CLOSED");
        assertThat(historyCount(requestId, "CLOSED")).isEqualTo(1);
        assertThat(statusAuditCount(org, "CLOSED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-239 / UC-2, FR-2, FR-3, FR-11 — сбой записи истории на последнем шаге READY → CANCELLED: ошибка "
            + "сервера, рейс остаётся READY, история без CANCELLED, аудит отмены не записан; повтор отменяет рейс")
    void readyCancellationRolledBackWhenHistoryFails() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        long cancelledAuditsBefore = statusAuditCount(org, "CANCELLED");

        doThrow(new InjectedFailure("запись истории отмены")).when(statusHistory)
                .saveAndFlush(ArgumentMatchers.<RequestStatusHistory>argThat(h -> h != null
                        && h.getToStatus() == RequestStatus.CANCELLED && h.getRequest() != null
                        && requestId.equals(h.getRequest().getId())));

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), statusUrl(requestId),
                Map.of("targetStatus", "CANCELLED", "reason", "Клиент отказался до выхода")));

        assertThat(dbStatus(requestId)).isEqualTo("READY");
        assertThat(statusOf(org, requestId)).isEqualTo("READY");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY");
        assertThat(historyCount(requestId, "CANCELLED")).isZero();
        assertThat(statusAuditCount(org, "CANCELLED")).isZero();
        assertThat(statusAuditCount(org, "CANCELLED")).isEqualTo(cancelledAuditsBefore);

        reset(statusHistory);
        changeStatus(org.as("DISPATCHER"), requestId, "CANCELLED", "Клиент отказался до выхода");
        assertThat(dbStatus(requestId)).isEqualTo("CANCELLED");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "CANCELLED");
        assertThat(statusAuditCount(org, "CANCELLED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-240 / UC-2, UC-16, FR-2, FR-3 — сбой записи истории на последнем шаге ручного EN_ROUTE → DELAYED "
            + "(с причиной): ошибка сервера, рейс остаётся EN_ROUTE, в истории и аудите нет DELAYED; повтор с причиной "
            + "переводит рейс в DELAYED, причина и аудит сохранены")
    void manualDelayRolledBackWhenHistoryFails() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        List<String> historyBefore = historyStatuses(requestId);
        assertThat(historyBefore).containsExactly("DRAFT", "READY", "EN_ROUTE");

        doThrow(new InjectedFailure("запись истории ручной задержки")).when(statusHistory)
                .saveAndFlush(ArgumentMatchers.<RequestStatusHistory>argThat(h -> h != null
                        && h.getToStatus() == RequestStatus.DELAYED && h.getRequest() != null
                        && requestId.equals(h.getRequest().getId())));

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), statusUrl(requestId),
                Map.of("targetStatus", "DELAYED", "reason", "Пробка на трассе")));

        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(historyStatuses(requestId)).isEqualTo(historyBefore);
        assertThat(historyCount(requestId, "DELAYED")).isZero();
        assertThat(statusAuditCount(org, "DELAYED")).isZero();

        reset(statusHistory);
        changeStatus(org.as("DISPATCHER"), requestId, "DELAYED", "Пробка на трассе");
        assertThat(dbStatus(requestId)).isEqualTo("DELAYED");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELAYED");
        assertThat(jdbc.queryForObject("select reason from request_status_history where request_id = ? "
                + "and to_status = 'DELAYED'", String.class, requestId)).isEqualTo("Пробка на трассе");
        assertThat(statusAuditCount(org, "DELAYED")).isEqualTo(1);
    }

    // ================================================================== п. 8: POST /events

    @Test
    @DisplayName("INT-241 / UC-16, FR-18 — событие LOADED: отказ на последнем шаге (после вставки trip_field_event) "
            + "откатывает событие: оно не сохранено, статус READY, аудит TRIP_LOADED отсутствует; повтор с тем же eventId "
            + "сохраняет загрузку и один аудит")
    void loadedEventRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        UUID eventId = UUID.randomUUID();
        Map<String, Object> loaded = eventBody(eventId, "LOADED", now().minusMinutes(1), Map.of());
        doThrow(new InjectedFailure("аудит загрузки после вставки события")).when(requestAudit)
                .record(eq("TRIP_LOADED"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(master, eventsUrl(requestId), loaded));

        assertThat(dbStatus(requestId)).isEqualTo("READY");
        assertThat(eventKinds(requestId)).isEmpty();
        assertThat(eventCount(requestId, "LOADED")).isZero();
        assertThat(auditCount(org, "TRIP_LOADED")).isZero();
        assertThat(historyCount(requestId, "EN_ROUTE")).isZero();

        reset(requestAudit);
        JsonNode saved = sendEvent(master, requestId, loaded);
        assertThat(saved.get("eventId").asText()).isEqualTo(eventId.toString());
        assertThat(eventKinds(requestId)).containsExactly("LOADED");
        assertThat(dbStatus(requestId)).isEqualTo("READY");
        assertThat(auditCount(org, "TRIP_LOADED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-242 / UC-17, FR-18 — событие CHECKPOINT: отказ на последнем шаге откатывает отметку точки: "
            + "события нет, следующей точкой остаётся Nipton, аудит TRIP_CHECKPOINT отсутствует; повтор с тем же "
            + "eventId закрывает точку 1 и пишет один аудит")
    void checkpointEventRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID eventId = UUID.randomUUID();
        Map<String, Object> checkpoint = eventBody(eventId, "CHECKPOINT", now(), Map.of("position", 1));
        doThrow(new InjectedFailure("аудит контрольной точки после вставки события")).when(requestAudit)
                .record(eq("TRIP_CHECKPOINT"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(master, eventsUrl(requestId), checkpoint));

        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(eventCount(requestId, "CHECKPOINT")).isZero();
        assertThat(auditCount(org, "TRIP_CHECKPOINT")).isZero();

        reset(requestAudit);
        JsonNode saved = sendEvent(master, requestId, checkpoint);
        assertThat(saved.get("point").get("code").asText()).isEqualTo("NIPTON");
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED", "CHECKPOINT");
        assertThat(auditCount(org, "TRIP_CHECKPOINT")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-243 / UC-18, FR-18 — событие GATE без пошлины: отказ на последнем шаге откатывает отметку КПП: "
            + "события нет, КПП можно отметить повторно, аудит TRIP_GATE отсутствует; повтор с тем же eventId сохраняет "
            + "прохождение и один аудит")
    void gateWithoutTollRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID eventId = UUID.randomUUID();
        Map<String, Object> gate = gateBody(eventId, now());
        doThrow(new InjectedFailure("аудит КПП после вставки события")).when(requestAudit)
                .record(eq("TRIP_GATE"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(master, eventsUrl(requestId), gate));

        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(eventCount(requestId, "GATE")).isZero();
        assertThat(auditCount(org, "TRIP_GATE")).isZero();

        reset(requestAudit);
        JsonNode saved = sendEvent(master, requestId, gate);
        assertThat(saved.get("gate").get("code").asText()).isEqualTo(ROUTE_GATE);
        assertThat(saved.get("gate").get("amount").isNull()).isTrue();
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_GATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-244 / UC-18, UC-24, FR-18, FR-22 — событие GATE с пошлиной 120 CAPS: отказ на последнем шаге "
            + "откатывает отметку вместе с суммой и датой тарифа NCR; повтор с тем же eventId сохраняет пошлину, "
            + "tariffAsOf и один аудит TRIP_GATE")
    void gateWithTollRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID eventId = UUID.randomUUID();
        Map<String, Object> gate = gateWithAmountBody(eventId, now(), 120);
        doThrow(new InjectedFailure("аудит КПП с пошлиной после вставки события")).when(requestAudit)
                .record(eq("TRIP_GATE"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(master, eventsUrl(requestId), gate));

        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(eventCount(requestId, "GATE")).isZero();
        assertThat(gateAmount(eventId)).isNull();
        assertThat(auditCount(org, "TRIP_GATE")).isZero();

        reset(requestAudit);
        JsonNode saved = sendEvent(master, requestId, gate);
        assertThat(saved.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(saved.get("gate").get("currency").asText()).isEqualTo("CAPS");
        assertThat(saved.get("gate").get("tariffAsOf").isNull()).isFalse();
        assertThat(gateAmount(eventId)).isEqualByComparingTo("120");
        assertThat(gateTariffAsOf(eventId)).isNotBlank();
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_GATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-245 / UC-19, FR-19, FR-20 — инцидент LOW: отказ на последнем шаге откатывает карточку инцидента: "
            + "события и уведомления нет, статус EN_ROUTE, аудит TRIP_INCIDENT отсутствует; повтор с тем же eventId "
            + "сохраняет инцидент без смены статуса")
    void incidentLowRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID eventId = UUID.randomUUID();
        Map<String, Object> incident = incidentBody(eventId, "LOW", now());
        doThrow(new InjectedFailure("аудит инцидента LOW после вставки события")).when(requestAudit)
                .record(eq("TRIP_INCIDENT"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(master, eventsUrl(requestId), incident));

        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventCount(requestId, "INCIDENT")).isZero();
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(auditCount(org, "TRIP_INCIDENT")).isZero();
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).isEmpty();

        reset(requestAudit);
        JsonNode saved = sendEvent(master, requestId, incident);
        assertThat(saved.get("incident").get("severity").asText()).isEqualTo("LOW");
        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(1);
        assertThat(historyCount(requestId, "DELAYED")).isZero();
        assertThat(auditCount(org, "TRIP_INCIDENT")).isEqualTo(1);
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).hasSize(1);
    }

    @Test
    @DisplayName("INT-246 / UC-19, FR-19, FR-20 — инцидент MEDIUM: отказ на последнем шаге откатывает карточку "
            + "инцидента: события и уведомления нет, статус EN_ROUTE, аудит TRIP_INCIDENT отсутствует; повтор с тем же "
            + "eventId сохраняет инцидент без смены статуса")
    void incidentMediumRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID eventId = UUID.randomUUID();
        Map<String, Object> incident = incidentBody(eventId, "MEDIUM", now());
        doThrow(new InjectedFailure("аудит инцидента MEDIUM после вставки события")).when(requestAudit)
                .record(eq("TRIP_INCIDENT"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(master, eventsUrl(requestId), incident));

        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventCount(requestId, "INCIDENT")).isZero();
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(auditCount(org, "TRIP_INCIDENT")).isZero();
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).isEmpty();

        reset(requestAudit);
        JsonNode saved = sendEvent(master, requestId, incident);
        assertThat(saved.get("incident").get("severity").asText()).isEqualTo("MEDIUM");
        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(1);
        assertThat(historyCount(requestId, "DELAYED")).isZero();
        assertThat(auditCount(org, "TRIP_INCIDENT")).isEqualTo(1);
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()))).hasSize(1);
    }

    // ================================================================== п. 9: пошлина, помощь, приёмка, приход, ценность груза

    @Test
    @DisplayName("INT-247 / UC-18, UC-24, FR-22 — подтверждение пошлины PUT /events/{eventId}/toll: отказ на последнем "
            + "шаге (после UPDATE trip_field_event) откатывает сумму и дату тарифа: отметка КПП остаётся без пошлины, "
            + "аудита TRIP_TOLL_CONFIRMED нет; повтор подтверждает 120 CAPS и пишет один аудит")
    void tollConfirmationRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID gateId = UUID.randomUUID();
        sendEvent(master, requestId, gateBody(gateId, now()));
        Map<String, Object> confirmation = Map.of("code", ROUTE_GATE, "amount", 120, "currency", "CAPS", "receipt", "");
        doThrow(new InjectedFailure("аудит подтверждения пошлины после UPDATE события")).when(requestAudit)
                .record(eq("TRIP_TOLL_CONFIRMED"), any(), any(), anyMap());

        expectInjectedFailure(() -> putJson(master, confirmTollUrl(requestId, gateId), confirmation));

        assertThat(gateAmount(gateId)).isNull();
        assertThat(gateTariffAsOf(gateId)).isNull();
        assertThat(jdbc.queryForObject("select document->'gate'->>'currency' from trip_field_event where event_id = ?",
                String.class, gateId)).isNull();
        assertThat(auditCount(org, "TRIP_TOLL_CONFIRMED")).isZero();
        assertThat(auditCount(org, "TRIP_GATE")).isEqualTo(1);
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);

        reset(requestAudit);
        JsonNode confirmed = body(putJson(master, confirmTollUrl(requestId, gateId), confirmation)
                .andExpect(status().isOk()));
        assertThat(confirmed.get("gate").get("amount").decimalValue()).isEqualByComparingTo("120");
        assertThat(confirmed.get("gate").get("tariffAsOf").isNull()).isFalse();
        assertThat(gateAmount(gateId)).isEqualByComparingTo("120");
        assertThat(auditCount(org, "TRIP_TOLL_CONFIRMED")).isEqualTo(1);
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-248 / UC-20, FR-21 — запрос помощи POST /incidents/{id}/recovery: отказ на последнем шаге "
            + "(после INSERT trip_recovery_request) откатывает запрос: строки нет, обзор без помощи, аудита "
            + "TRIP_RECOVERY_REQUESTED нет; повтор сохраняет один запрос и один аудит")
    void recoveryRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID incidentId = UUID.randomUUID();
        sendEvent(master, requestId, incidentBody(incidentId, "LOW", now()));
        Map<String, Object> recovery = Map.of("kind", "SUPPORT", "detail", "Нужна подмога");
        doThrow(new InjectedFailure("аудит запроса помощи после вставки")).when(requestAudit)
                .record(eq("TRIP_RECOVERY_REQUESTED"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), recoveryUrl(requestId, incidentId), recovery));

        assertThat(count("select count(*) from trip_recovery_request where incident_id = ?", incidentId)).isZero();
        assertThat(auditCount(org, "TRIP_RECOVERY_REQUESTED")).isZero();
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/operations")
                .andExpect(status().isOk())).get("recoveries")).isEmpty();

        reset(requestAudit);
        JsonNode saved = body(postJson(org.as("DISPATCHER"), recoveryUrl(requestId, incidentId), recovery)
                .andExpect(status().isOk()));
        assertThat(saved.get("incidentId").asText()).isEqualTo(incidentId.toString());
        assertThat(saved.get("kind").asText()).isEqualTo("SUPPORT");
        assertThat(count("select count(*) from trip_recovery_request where incident_id = ?", incidentId)).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_RECOVERY_REQUESTED")).isEqualTo(1);
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/operations")
                .andExpect(status().isOk())).get("recoveries")).hasSize(1);
    }

    @Test
    @DisplayName("INT-249 / UC-15, FR-16 — приёмка POST /reception: отказ на последнем шаге (после INSERT trip_reception) "
            + "откатывает приёмку: строки нет, обзор без приёмки, аудит TRIP_RECEPTION_COMPLETED отсутствует; повтор "
            + "сохраняет приёмку и один аудит")
    void receptionRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        deliver(org, requestId, DEFAULT_SEAL);
        List<Integer> quantities = manifestQuantities(org, requestId);
        Map<String, Object> reception = receptionBody(quantities, true, DEFAULT_SEAL, "");
        doThrow(new InjectedFailure("аудит приёмки после вставки")).when(requestAudit)
                .record(eq("TRIP_RECEPTION_COMPLETED"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(org.as("WAREHOUSE_KEEPER"), receptionUrl(requestId), reception));

        assertThat(count("select count(*) from trip_reception where request_id = ?", requestId)).isZero();
        assertThat(auditCount(org, "TRIP_RECEPTION_COMPLETED")).isZero();
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/operations")
                .andExpect(status().isOk())).get("reception").isNull()).isTrue();
        assertThat(dbStatus(requestId)).isEqualTo("DELIVERED");

        reset(requestAudit);
        JsonNode saved = body(postJson(org.as("WAREHOUSE_KEEPER"), receptionUrl(requestId), reception)
                .andExpect(status().isOk()));
        assertThat(saved.get("matches").asBoolean()).isTrue();
        assertThat(count("select count(*) from trip_reception where request_id = ?", requestId)).isEqualTo(1);
        assertThat(auditCount(org, "TRIP_RECEPTION_COMPLETED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-250 / UC-13, FR-8 — приход на склад POST /supplies/receipts: отказ на последнем шаге (после "
            + "upsert supply_stock) откатывает приход: остаток склада прежний (0), аудита SUPPLY_STOCK_RECEIVED нет; "
            + "повтор увеличивает остаток WATER до 7 и пишет один аудит")
    void supplyReceiptRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        assertThat(count("select count(*) from supply_stock where organization_id = ?", org.id())).isZero();
        doThrow(new InjectedFailure("аудит прихода на склад после upsert остатка")).when(requestAudit)
                .record(eq("SUPPLY_STOCK_RECEIVED"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(org.as("WAREHOUSE_KEEPER"),
                "/api/requests/" + requestId + "/supplies/receipts", Map.of("kind", "WATER", "quantity", 7)));

        assertThat(count("select count(*) from supply_stock where organization_id = ?", org.id())).isZero();
        assertThat(count("select coalesce(sum(quantity), 0) from supply_stock where organization_id = ?", org.id()))
                .isZero();
        assertThat(auditCount(org, "SUPPLY_STOCK_RECEIVED")).isZero();

        reset(requestAudit);
        JsonNode balances = body(postJson(org.as("WAREHOUSE_KEEPER"),
                "/api/requests/" + requestId + "/supplies/receipts", Map.of("kind", "WATER", "quantity", 7))
                .andExpect(status().isOk()));
        assertThat(jdbc.queryForObject("select quantity from supply_stock where organization_id = ? and kind = 'WATER'",
                Integer.class, org.id())).isEqualTo(7);
        assertThat(balances).anySatisfy(balance -> {
            if ("WATER".equals(balance.get("kind").asText())) {
                assertThat(balance.get("reserved").asInt()).isZero();
                assertThat(balance.get("available").asInt()).isEqualTo(7);
            }
        });
        assertThat(auditCount(org, "SUPPLY_STOCK_RECEIVED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-251 / UC-12, UC-7, FR-7 — смена ценности груза PUT /cargo-value: отказ на последнем шаге (после "
            + "saveAndFlush заявки и регистрации снимка риска) откатывает ценность, risk_score и снимок: в PostgreSQL "
            + "прежние 1000/52, снимков 1, аудита CARGO_VALUE_CHANGED нет; повтор даёт 5000, риск 62 и второй снимок")
    void cargoValueRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        Map<String, Object> before = riskRow(requestId);
        assertThat(before.get("cargo_value_caps")).isEqualTo(1000);
        assertThat(before.get("risk_score")).isEqualTo(52);
        long snapshotsBefore = riskSnapshots(requestId);
        assertThat(snapshotsBefore).isEqualTo(1);

        doThrow(new InjectedFailure("аудит смены ценности груза после записи заявки и регистрации снимка")).when(requestAudit)
                .record(eq("CARGO_VALUE_CHANGED"), any(), any(), anyMap());

        expectInjectedFailure(() -> putJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/cargo-value",
                Map.of("cargoValueCaps", 5000)));

        assertThat(riskRow(requestId)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select cargo_value_caps from caravan_request where id = ?", Integer.class,
                requestId)).isEqualTo(1000);
        assertThat(riskSnapshots(requestId)).isEqualTo(snapshotsBefore);
        assertThat(auditCount(org, "CARGO_VALUE_CHANGED")).isZero();

        reset(requestAudit);
        JsonNode updated = body(putJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/cargo-value",
                Map.of("cargoValueCaps", 5000)).andExpect(status().isOk()));
        assertThat(updated.get("cargoValueCaps").asInt()).isEqualTo(5000);
        assertThat(updated.get("riskScore").asInt()).isEqualTo(62);
        assertThat(updated.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(riskRow(requestId).get("cargo_value_caps")).isEqualTo(5000);
        assertThat(riskRow(requestId).get("risk_score")).isEqualTo(62);
        assertThat(riskSnapshots(requestId)).isEqualTo(snapshotsBefore + 1);
        assertThat(latestSnapshot(requestId).getScore()).isEqualTo(62);
        assertThat(auditCount(org, "CARGO_VALUE_CHANGED")).isEqualTo(1);
    }

    // ================================================================== п. 10: финансовый отчёт

    @Test
    @DisplayName("INT-252 / UC-21, FR-22 — POST /finance-report: отказ на последнем шаге (после upsert "
            + "trip_finance_report) откатывает отчёт: строки нет, аудита FINANCE_REPORT_GENERATED нет; повтор "
            + "сохраняет отчёт и один аудит")
    void financeReportRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = receivedTripWithRates(org);
        doThrow(new InjectedFailure("аудит формирования отчёта после upsert")).when(requestAudit)
                .record(eq("FINANCE_REPORT_GENERATED"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), financeUrl(requestId), financeInput(5000, false)));

        assertThat(count("select count(*) from trip_finance_report where request_id = ?", requestId)).isZero();
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isZero();
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isZero();
        assertThat(body(getJson(org.as("DISPATCHER"), financeUrl(requestId)).andExpect(status().isOk()))
                .get("report").isNull()).isTrue();
        getJson(org.as("DISPATCHER"), financeUrl(requestId) + "/holotape").andExpect(status().isNotFound());

        reset(requestAudit);
        JsonNode generated = body(postJson(org.as("DISPATCHER"), financeUrl(requestId), financeInput(5000, false))
                .andExpect(status().isOk()));
        BigDecimal expectedTotal = BigDecimal.valueOf(5000 - 40 - 100L * crewUserIds(requestId).size());
        assertThat(generated.get("report").get("totalCaps").decimalValue()).isEqualByComparingTo(expectedTotal);
        assertThat(count("select count(*) from trip_finance_report where request_id = ?", requestId)).isEqualTo(1);
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isZero();
    }

    @Test
    @DisplayName("INT-253 / UC-21, FR-22 — POST /finance-report с replace=true: отказ на последнем шаге после upsert "
            + "оставляет прежний документ trip_finance_report без изменений, замена не подтверждена и события "
            + "FINANCE_REPORT_REPLACED нет; повтор заменяет отчёт и пишет ровно одно событие замены")
    void financeReportReplacementRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = receivedTripWithRates(org);
        JsonNode first = body(postJson(org.as("DISPATCHER"), financeUrl(requestId), financeInput(5000, false))
                .andExpect(status().isOk()));
        BigDecimal firstTotal = first.get("report").get("totalCaps").decimalValue();
        String storedBefore = jdbc.queryForObject("select document::text from trip_finance_report where request_id = ?",
                String.class, requestId);
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);

        doThrow(new InjectedFailure("аудит замены отчёта после upsert")).when(requestAudit)
                .record(eq("FINANCE_REPORT_REPLACED"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), financeUrl(requestId), financeInput(6000, true)));

        String storedAfterFailure = jdbc.queryForObject(
                "select document::text from trip_finance_report where request_id = ?", String.class, requestId);
        assertThat(storedAfterFailure).as("прежний документ отчёта не изменён").isEqualTo(storedBefore);
        assertThat(jdbc.queryForObject("select (document->>'totalCaps')::numeric from trip_finance_report "
                + "where request_id = ?", BigDecimal.class, requestId)).isEqualByComparingTo(firstTotal);
        assertThat(count("select count(*) from trip_finance_report where request_id = ?", requestId)).isEqualTo(1);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isZero();
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);

        reset(requestAudit);
        JsonNode replaced = body(postJson(org.as("DISPATCHER"), financeUrl(requestId), financeInput(6000, true))
                .andExpect(status().isOk()));
        BigDecimal expectedTotal = firstTotal.add(BigDecimal.valueOf(1000));
        assertThat(replaced.get("report").get("totalCaps").decimalValue()).isEqualByComparingTo(expectedTotal);
        assertThat(jdbc.queryForObject("select (document->>'totalCaps')::numeric from trip_finance_report "
                + "where request_id = ?", BigDecimal.class, requestId)).isEqualByComparingTo(expectedTotal);
        assertThat(jdbc.queryForObject("select document::text from trip_finance_report where request_id = ?",
                String.class, requestId)).isNotEqualTo(storedBefore);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isEqualTo(1);
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);
    }

    // ================================================================== п. 11: организации и пользователи

    @Test
    @DisplayName("INT-254 / UC-33, FR-25 — POST /organizations/{id}/first-dispatcher: отказ на последнем шаге (после "
            + "save пользователя) откатывает назначение: пользователя нет, организация без диспетчера, аудита "
            + "FIRST_DISPATCHER_ASSIGNED нет; повтор создаёт диспетчера и один аудит")
    void firstDispatcherRolledBackOnLastStep() throws Exception {
        MockHttpSession admin = superuser();
        String name = unique("Орг-первый");
        JsonNode created = body(postJson(admin, "/api/organizations",
                Map.of("name", name, "subscriptionTier", "STANDARD")).andExpect(status().isCreated()));
        UUID organizationId = UUID.fromString(created.get("id").asText());
        assertThat(created.get("hasDispatcher").asBoolean()).isFalse();
        String login = unique("firstdisp");
        Map<String, Object> dispatcher = Map.of("fullName", "Первый Диспетчер", "login", login,
                "initialPassword", PASSWORD, "contactChannel", "tg");
        doThrow(new InjectedFailure("аудит назначения первого диспетчера после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "FIRST_DISPATCHER_ASSIGNED".equals(e.getType())));

        expectInjectedFailure(() -> postJson(admin,
                "/api/organizations/" + organizationId + "/first-dispatcher", dispatcher));

        assertThat(count("select count(*) from app_user where organization_id = ?", organizationId)).isZero();
        assertThat(count("select count(*) from app_user where lower(login) = lower(?)", login)).isZero();
        assertThat(auditCountByOrganization(organizationId, "FIRST_DISPATCHER_ASSIGNED")).isZero();

        reset(auditLog);
        JsonNode assigned = body(postJson(admin, "/api/organizations/" + organizationId + "/first-dispatcher",
                dispatcher).andExpect(status().isCreated()));
        assertThat(assigned.get("hasDispatcher").asBoolean()).isTrue();
        assertThat(assigned.get("firstDispatcher").get("login").asText()).isEqualTo(login);
        assertThat(count("select count(*) from app_user where organization_id = ?", organizationId)).isEqualTo(1);
        assertThat(auditCountByOrganization(organizationId, "FIRST_DISPATCHER_ASSIGNED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-255 / UC-34, FR-25 — PATCH /subscription (BLOCK): отказ на последнем шаге (после save "
            + "организации) откатывает изменение: подписка остаётся ACTIVE, аудита SUBSCRIPTION_BLOCK нет; повтор "
            + "блокирует подписку и пишет один аудит")
    void subscriptionChangeRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        MockHttpSession admin = superuser();
        Map<String, Object> before = jdbc.queryForMap("select subscription_status, subscription_tier, "
                + "subscription_period_end from organization where id = ?", org.id());
        assertThat(before.get("subscription_status")).isEqualTo("ACTIVE");
        doThrow(new InjectedFailure("аудит блокировки подписки после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "SUBSCRIPTION_BLOCK".equals(e.getType())));

        expectInjectedFailure(() -> patchJson(admin, "/api/organizations/" + org.id() + "/subscription",
                Map.of("action", "BLOCK")));

        assertThat(jdbc.queryForMap("select subscription_status, subscription_tier, subscription_period_end "
                + "from organization where id = ?", org.id())).isEqualTo(before);
        assertThat(auditCount(org, "SUBSCRIPTION_BLOCK")).isZero();

        reset(auditLog);
        JsonNode blocked = body(patchJson(admin, "/api/organizations/" + org.id() + "/subscription",
                Map.of("action", "BLOCK")).andExpect(status().isOk()));
        assertThat(blocked.get("status").asText()).isEqualTo("BLOCKED");
        assertThat(jdbc.queryForObject("select subscription_status from organization where id = ?", String.class,
                org.id())).isEqualTo("BLOCKED");
        assertThat(auditCount(org, "SUBSCRIPTION_BLOCK")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-256 / UC-26, FR-28 — POST /api/users: отказ на последнем шаге (после save пользователя) "
            + "откатывает создание: учётной записи нет, аудита USER_CREATED нет; повтор создаёт сотрудника и один аудит")
    void userCreationRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        String login = unique("newguard");
        long createdAuditsBefore = auditCount(org, "USER_CREATED");
        Map<String, Object> user = Map.of("fullName", "Новый Охранник", "role", "GUARD", "login", login,
                "initialPassword", PASSWORD);
        doThrow(new InjectedFailure("аудит создания пользователя после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null && "USER_CREATED".equals(e.getType())));

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), "/api/users", user));

        assertThat(count("select count(*) from app_user where lower(login) = lower(?)", login)).isZero();
        assertThat(count("select count(*) from app_user where organization_id = ?", org.id()))
                .isEqualTo(FIELD_ROLES.size());
        assertThat(auditCount(org, "USER_CREATED")).isEqualTo(createdAuditsBefore);

        reset(auditLog);
        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/users", user).andExpect(status().isCreated()));
        assertThat(created.get("login").asText()).isEqualTo(login);
        assertThat(count("select count(*) from app_user where lower(login) = lower(?)", login)).isEqualTo(1);
        assertThat(auditCount(org, "USER_CREATED")).isEqualTo(createdAuditsBefore + 1);
    }

    @Test
    @DisplayName("INT-257 / UC-27, FR-29 — PATCH /users/{id}/role: отказ на последнем шаге (после save пользователя) "
            + "откатывает смену роли: у охранника прежняя роль GUARD, аудита USER_ROLE_CHANGED нет; повтор меняет роль "
            + "на MEDIC и пишет один аудит")
    void roleChangeRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");
        doThrow(new InjectedFailure("аудит смены роли после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "USER_ROLE_CHANGED".equals(e.getType())));

        expectInjectedFailure(() -> patchJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/role",
                Map.of("role", "MEDIC")));

        assertThat(jdbc.queryForObject("select role from app_user where id = ?", String.class, guardId))
                .isEqualTo("GUARD");
        assertThat(auditCount(org, "USER_ROLE_CHANGED")).isZero();

        reset(auditLog);
        JsonNode changed = body(patchJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/role",
                Map.of("role", "MEDIC")).andExpect(status().isOk()));
        assertThat(changed.get("role").asText()).isEqualTo("MEDIC");
        assertThat(jdbc.queryForObject("select role from app_user where id = ?", String.class, guardId))
                .isEqualTo("MEDIC");
        assertThat(auditCount(org, "USER_ROLE_CHANGED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-258 / UC-28, FR-30 — POST /users/{id}/deactivate: отказ на последнем шаге (после save "
            + "пользователя) откатывает деактивацию: охранник остаётся active=true, сессия работает, аудита "
            + "USER_DEACTIVATED нет; повтор деактивирует и пишет один аудит")
    void deactivationRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");
        MockHttpSession guardSession = org.as("GUARD");
        doThrow(new InjectedFailure("аудит деактивации после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "USER_DEACTIVATED".equals(e.getType())));

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/deactivate", Map.of()));

        assertThat(jdbc.queryForObject("select active from app_user where id = ?", Boolean.class, guardId)).isTrue();
        assertThat(auditCount(org, "USER_DEACTIVATED")).isZero();
        getJson(guardSession, "/api/auth/me").andExpect(status().isOk());

        reset(auditLog);
        JsonNode deactivated = body(postJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/deactivate",
                Map.of()).andExpect(status().isOk()));
        assertThat(deactivated.get("active").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("select active from app_user where id = ?", Boolean.class, guardId)).isFalse();
        assertThat(auditCount(org, "USER_DEACTIVATED")).isEqualTo(1);
        getJson(guardSession, "/api/auth/me").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("INT-259 / UC-28, FR-30 — POST /users/{id}/activate: отказ на последнем шаге (после save пользователя) "
            + "откатывает восстановление: охранник остаётся active=false, войти нельзя, аудита USER_ACTIVATED нет; повтор "
            + "восстанавливает доступ и пишет один аудит")
    void activationRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");
        postJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/deactivate", Map.of())
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select active from app_user where id = ?", Boolean.class, guardId)).isFalse();
        doThrow(new InjectedFailure("аудит активации после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "USER_ACTIVATED".equals(e.getType())));

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/activate", Map.of()));

        assertThat(jdbc.queryForObject("select active from app_user where id = ?", Boolean.class, guardId)).isFalse();
        assertThat(auditCount(org, "USER_ACTIVATED")).isZero();
        postJson(null, "/api/auth/login", Map.of("login", org.login("GUARD"), "password", PASSWORD))
                .andExpect(status().isForbidden());

        reset(auditLog);
        JsonNode activated = body(postJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/activate",
                Map.of()).andExpect(status().isOk()));
        assertThat(activated.get("active").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("select active from app_user where id = ?", Boolean.class, guardId)).isTrue();
        assertThat(auditCount(org, "USER_ACTIVATED")).isEqualTo(1);
        login(org.login("GUARD"), PASSWORD);
    }

    @Test
    @DisplayName("INT-260 / UC-30, FR-33 — POST /users/{id}/reset-credentials: отказ на последнем шаге (после save "
            + "пользователя) откатывает сброс: логин, хэш пароля и must_change_password прежние, аудита "
            + "USER_CREDENTIALS_RESET нет; повтор сбрасывает пароль и пишет один аудит")
    void credentialsResetRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");
        Map<String, Object> before = jdbc.queryForMap("select login, password_hash, must_change_password "
                + "from app_user where id = ?", guardId);
        String tempPassword = "Reset-Passw0rd-1";
        doThrow(new InjectedFailure("аудит сброса учётных данных после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "USER_CREDENTIALS_RESET".equals(e.getType())));

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"),
                "/api/users/" + guardId + "/reset-credentials", Map.of("newPassword", tempPassword)));

        assertThat(jdbc.queryForMap("select login, password_hash, must_change_password from app_user where id = ?",
                guardId)).isEqualTo(before);
        assertThat(auditCount(org, "USER_CREDENTIALS_RESET")).isZero();
        login(org.login("GUARD"), PASSWORD);

        reset(auditLog);
        JsonNode after = body(postJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/reset-credentials",
                Map.of("newPassword", tempPassword)).andExpect(status().isOk()));
        assertThat(after.get("mustChangePassword").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("select password_hash from app_user where id = ?", String.class, guardId))
                .startsWith("$2").isNotEqualTo(before.get("password_hash"));
        assertThat(jdbc.queryForObject("select must_change_password from app_user where id = ?", Boolean.class,
                guardId)).isTrue();
        assertThat(auditCount(org, "USER_CREDENTIALS_RESET")).isEqualTo(1);
        login(org.login("GUARD"), tempPassword);
    }

    @Test
    @DisplayName("INT-261 / UC-29, FR-32 — PATCH /users/me: отказ на последнем шаге (после save пользователя) "
            + "откатывает смену своих логина и пароля: прежние логин и хэш, старый вход работает, аудита "
            + "USER_CREDENTIALS_CHANGED нет; повтор меняет данные и пишет один аудит")
    void ownCredentialsChangeRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");
        MockHttpSession guardSession = login(org.login("GUARD"), PASSWORD);
        Map<String, Object> before = jdbc.queryForMap("select login, password_hash, must_change_password "
                + "from app_user where id = ?", guardId);
        String newLogin = unique("guardnew");
        String newPassword = "N3w-Passw0rd";
        Map<String, Object> change = Map.of("currentPassword", PASSWORD, "newLogin", newLogin,
                "newPassword", newPassword);
        doThrow(new InjectedFailure("аудит смены своих учётных данных после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "USER_CREDENTIALS_CHANGED".equals(e.getType())));

        expectInjectedFailure(() -> patchJson(guardSession, "/api/users/me", change));

        assertThat(jdbc.queryForMap("select login, password_hash, must_change_password from app_user where id = ?",
                guardId)).isEqualTo(before);
        assertThat(auditCount(org, "USER_CREDENTIALS_CHANGED")).isZero();
        login(org.login("GUARD"), PASSWORD);

        reset(auditLog);
        JsonNode updated = body(patchJson(guardSession, "/api/users/me", change).andExpect(status().isOk()));
        assertThat(updated.get("login").asText()).isEqualTo(newLogin);
        assertThat(jdbc.queryForObject("select login from app_user where id = ?", String.class, guardId))
                .isEqualTo(newLogin);
        assertThat(jdbc.queryForObject("select password_hash from app_user where id = ?", String.class, guardId))
                .isNotEqualTo(before.get("password_hash"));
        assertThat(auditCount(org, "USER_CREDENTIALS_CHANGED")).isEqualTo(1);
        login(newLogin, newPassword);
    }

    @Test
    @DisplayName("INT-262 / UC-31, FR-34 — PATCH /users/{id}/rate: отказ на последнем шаге (после save пользователя) "
            + "откатывает ставку: rate_caps остаётся пустой, аудита USER_RATE_CHANGED нет; повтор устанавливает ставку "
            + "321 и пишет один аудит")
    void rateChangeRolledBackOnLastStep() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");
        assertThat(jdbc.queryForObject("select rate_caps from app_user where id = ?", Integer.class, guardId)).isNull();
        doThrow(new InjectedFailure("аудит ставки после save")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "USER_RATE_CHANGED".equals(e.getType())));

        expectInjectedFailure(() -> patchJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/rate",
                Map.of("rateCaps", 321)));

        assertThat(jdbc.queryForObject("select rate_caps from app_user where id = ?", Integer.class, guardId)).isNull();
        assertThat(auditCount(org, "USER_RATE_CHANGED")).isZero();

        reset(auditLog);
        JsonNode updated = body(patchJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/rate",
                Map.of("rateCaps", 321)).andExpect(status().isOk()));
        assertThat(updated.get("rateCaps").asInt()).isEqualTo(321);
        assertThat(jdbc.queryForObject("select rate_caps from app_user where id = ?", Integer.class, guardId))
                .isEqualTo(321);
        assertThat(auditCount(org, "USER_RATE_CHANGED")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ помощники

    /** Фактические количества манифеста (порядок позиций) для тела приёмки. */
    private List<Integer> manifestQuantities(TestOrg org, UUID requestId) throws Exception {
        List<Integer> quantities = new ArrayList<>();
        preparation(org, requestId).get("manifest").get("items")
                .forEach(item -> quantities.add(item.get("quantity").asInt()));
        assertThat(quantities).isNotEmpty();
        return quantities;
    }

    /** Рейс «Primm → Novac» до DELIVERED с приёмкой и ставками 100 крышек/сутки всем членам команды. */
    private UUID receivedTripWithRates(TestOrg org) throws Exception {
        UUID requestId = newRequest(org, 1000);
        makeReady(org, requestId);
        depart(org, requestId);
        deliver(org, requestId, DEFAULT_SEAL);
        receive(org, requestId, DEFAULT_SEAL);
        for (UUID userId : crewUserIds(requestId)) {
            setRate(org, userId, 100);
        }
        return requestId;
    }

    /**
     * Ввод диспетчера для POST /finance-report: перевозка fee CAPS, цены всех зарезервированных припасов по 1,
     * курсы не нужны (пошлин нет), replace — явный признак замены сохранённого отчёта.
     */
    private static Map<String, Object> financeInput(int fee, boolean replace) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deliveryFee", Map.of("amount", fee, "currency", "CAPS"));
        body.put("supplyPrices", Map.of("WATER", 1, "FOOD", 1, "AMMUNITION", 1, "MEDICAL", 1));
        body.put("rates", Map.of());
        body.put("replace", replace);
        return body;
    }
}

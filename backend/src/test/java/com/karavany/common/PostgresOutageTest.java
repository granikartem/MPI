package com.karavany.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import com.karavany.integration.IntegrationTestBase;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.repository.CaravanRequestRepository;
import com.karavany.risk.RiskAssessment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OUT-01…OUT-04: отказ обязательной зависимости PostgreSQL (TestPlan 5.2.10, RL-1, RL-2; REC-03, REC-04) — класс
 * {@code *OutageTest} из команды плана. PostgreSQL — обязательное хранилище оперативных данных (SAD, 3.2): при его
 * недоступности операция не выполняется и не подтверждается клиенту, частичных изменений в PostgreSQL и записей
 * аудита в MongoDB не остаётся, а {@code /api/health} отвечает 200 и показывает {@code postgres: down} и
 * {@code status: degraded}, различая обязательную и вспомогательную зависимости.
 *
 * <p>Отказ внедряется заглушками {@code @SpyBean} JdbcTemplate (проверка health) и CaravanRequestRepository
 * (операции чтения/записи). Это воспроизводит ошибку соединения с PostgreSQL, не останавливая общий контейнер
 * Testcontainers; реальная остановка и возврат PostgreSQL описаны сценариями REC-03/REC-04.
 */
class PostgresOutageTest extends IntegrationTestBase {

    @SpyBean
    private JdbcTemplate jdbcSpy;
    @SpyBean
    private CaravanRequestRepository requests;

    @Autowired
    private MongoTemplate mongo;

    /** Внедрённый сбой зависимости; ошибка не перехватывается обработчиками контроллеров. */
    static final class InjectedFailure extends RuntimeException {
        InjectedFailure(String step) {
            super("Внедрённый отказ: " + step);
        }
    }

    @FunctionalInterface
    interface Call {
        ResultActions perform() throws Exception;
    }

    // ================================================================== OUT-01

    @Test
    @DisplayName("OUT-01 / RL-2, RL-4, UC-25: /api/health при недоступном PostgreSQL отвечает 200 — postgres=down, "
            + "mongo=up, status=degraded, зависимости помечены required/auxiliary, разделы audit и riskSnapshots — ok; "
            + "после восстановления — postgres=up, status=ok")
    void healthReportsPostgresDownAndRecovers() throws Exception {
        newOrganization();
        doThrow(new InjectedFailure("проверка соединения SELECT 1"))
                .when(jdbcSpy).queryForObject(eq("SELECT 1"), eq(Integer.class));

        JsonNode degraded = body(getJson(null, "/api/health").andExpect(status().isOk()));
        assertThat(degraded.get("postgres").asText()).isEqualTo("down");
        assertThat(degraded.get("mongo").asText()).as("MongoDB при этом доступна").isEqualTo("up");
        assertThat(degraded.get("status").asText()).isEqualTo("degraded");
        assertThat(degraded.get("dependencies").get("postgres").asText()).isEqualTo("required");
        assertThat(degraded.get("dependencies").get("mongo").asText()).isEqualTo("auxiliary");
        assertThat(degraded.get("audit").get("status").asText()).isEqualTo("ok");
        assertThat(degraded.get("riskSnapshots").get("status").asText()).isEqualTo("ok");
        assertThat(degraded.get("audit").get("failures").asLong()).isZero();
        assertThat(degraded.get("riskSnapshots").get("failures").asLong()).isZero();

        reset(jdbcSpy);
        JsonNode recovered = body(getJson(null, "/api/health").andExpect(status().isOk()));
        assertThat(recovered.get("postgres").asText()).isEqualTo("up");
        assertThat(recovered.get("mongo").asText()).isEqualTo("up");
        assertThat(recovered.get("status").asText()).isEqualTo("ok");
    }

    // ================================================================== OUT-02

    @Test
    @DisplayName("OUT-02 / RL-1, RL-2, UC-2: смена статуса при недоступном PostgreSQL не подтверждается — ошибка "
            + "сервера, статус DRAFT и история [DRAFT] не изменены, аудита REQUEST_STATUS_CHANGED нет; после "
            + "восстановления тот же запрос проходит 200 и переводит в CANCELLED")
    void statusChangeIsNotConfirmedWhilePostgresIsDown() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        doThrow(new DataAccessResourceFailureException("PostgreSQL недоступна: lockForUpdate"))
                .when(requests).lockForUpdate(eq(requestId), eq(org.id()));

        expectFailure(() -> postJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/status",
                Map.of("targetStatus", "CANCELLED", "reason", "Клиент отказался")));

        assertThat(dbStatus(requestId)).as("статус не изменён").isEqualTo("DRAFT");
        assertThat(history(requestId)).as("история не изменена").containsExactly("DRAFT");
        assertThat(auditCount(org, "REQUEST_STATUS_CHANGED")).as("аудита смены статуса нет").isZero();

        reset(requests);
        JsonNode changed = body(postJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/status",
                Map.of("targetStatus", "CANCELLED", "reason", "Клиент отказался")).andExpect(status().isOk()));
        assertThat(changed.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(dbStatus(requestId)).isEqualTo("CANCELLED");
        assertThat(history(requestId)).containsExactly("DRAFT", "CANCELLED");
        assertThat(auditCount(org, "REQUEST_STATUS_CHANGED")).isEqualTo(1);
    }

    // ================================================================== OUT-03

    @Test
    @DisplayName("OUT-03 / RL-1, RL-2, UC-3: чтение заявки, статуса, истории и реестра при недоступном PostgreSQL "
            + "завершается ошибкой сервера, а не пустым успешным ответом; данные в PostgreSQL не изменены, после "
            + "восстановления чтение снова отвечает 200")
    void readsFailInsteadOfReturningEmptySuccessWhilePostgresIsDown() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        MockHttpSession dispatcher = org.as("DISPATCHER");
        doThrow(new DataAccessResourceFailureException("PostgreSQL недоступна: чтение заявки"))
                .when(requests).findByIdAndOrganization_Id(eq(requestId), eq(org.id()));
        doThrow(new DataAccessResourceFailureException("PostgreSQL недоступна: реестр"))
                .when(requests).findByOrganization_IdOrderByCreatedAtDesc(eq(org.id()));

        // Ни один из читающих запросов не должен вернуть 200 с пустым/ложным результатом.
        expectFailure(() -> getJson(dispatcher, "/api/requests/" + requestId));
        expectFailure(() -> getJson(dispatcher, "/api/requests/" + requestId + "/status"));
        expectFailure(() -> getJson(dispatcher, "/api/requests/" + requestId + "/status-history"));
        expectFailure(() -> getJson(dispatcher, "/api/requests"));
        assertThat(dbStatus(requestId)).isEqualTo("DRAFT");
        assertThat(history(requestId)).containsExactly("DRAFT");

        reset(requests);
        getJson(dispatcher, "/api/requests/" + requestId).andExpect(status().isOk())
                .andExpect(jsonPath("$.request.id").value(requestId.toString()))
                .andExpect(jsonPath("$.request.status").value("DRAFT"));
        getJson(dispatcher, "/api/requests/" + requestId + "/status").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"));
        JsonNode list = body(getJson(dispatcher, "/api/requests").andExpect(status().isOk()));
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("id").asText()).isEqualTo(requestId.toString());
    }

    // ================================================================== OUT-04

    @Test
    @DisplayName("OUT-04 / RL-1, RL-2, UC-1: создание заявки при недоступном PostgreSQL не подтверждается — ошибка "
            + "сервера, ни заявки, ни истории, ни снимка риска, ни аудита REQUEST_CREATED; после восстановления "
            + "заявка создаётся 201")
    void requestCreationIsNotConfirmedWhilePostgresIsDown() throws Exception {
        TestOrg org = newOrganization();
        long snapshotsBefore = mongo.count(new Query(), RiskAssessment.class);
        doThrow(new DataAccessResourceFailureException("PostgreSQL недоступна: saveAndFlush заявки"))
                .when(requests).saveAndFlush(any(CaravanRequest.class));

        expectFailure(() -> postJson(org.as("DISPATCHER"), "/api/requests", requestPayload()));

        assertThat(jdbc.queryForObject("select count(*) from caravan_request where organization_id = ?",
                Integer.class, org.id())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from request_status_history h join caravan_request r "
                + "on r.id = h.request_id where r.organization_id = ?", Integer.class, org.id())).isZero();
        assertThat(mongo.count(new Query(), RiskAssessment.class)).as("снимок риска не записан").isEqualTo(snapshotsBefore);
        assertThat(auditCount(org, "REQUEST_CREATED")).isZero();

        reset(requests);
        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", requestPayload())
                .andExpect(status().isCreated()));
        UUID requestId = UUID.fromString(created.get("id").asText());
        assertThat(dbStatus(requestId)).isEqualTo("DRAFT");
        assertThat(history(requestId)).containsExactly("DRAFT");
        assertThat(mongo.count(new Query(), RiskAssessment.class)).isEqualTo(snapshotsBefore + 1);
        assertThat(auditCount(org, "REQUEST_CREATED")).isEqualTo(1);
    }

    // ================================================================== помощники

    /** Тело CreateRequest: шаблон «Primm → Novac», груз 1000 крышек, выезд 08:00. */
    private static Map<String, Object> requestPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("origin", "Primm");
        payload.put("destination", "Novac");
        payload.put("departureDate", LocalDate.now().plusDays(3).toString());
        payload.put("cargoDescription", "Ящики");
        payload.put("cargoValueCaps", 1000);
        payload.put("routeId", TEMPLATE_PRIMM_NOVAC.toString());
        payload.put("departureTime", "08:00");
        return payload;
    }

    /**
     * Ожидает отказ операции при недоступном PostgreSQL: MockMvc пробрасывает необработанное исключение
     * (ServletException с причиной DataAccessResourceFailureException); если бы его перевели в ответ, он должен
     * быть 5xx. Успешный 2xx — провал теста.
     */
    private void expectFailure(Call call) {
        ResultActions[] holder = new ResultActions[1];
        Throwable thrown = catchThrowable(() -> holder[0] = call.perform());
        if (thrown == null) {
            assertThat(holder[0].andReturn().getResponse().getStatus())
                    .as("отказ PostgreSQL должен завершиться ошибкой сервера, а не успешным ответом")
                    .isGreaterThanOrEqualTo(500);
            return;
        }
        assertThat(Stream.iterate(thrown, Objects::nonNull, Throwable::getCause).toList())
                .as("причина ошибки — отказ PostgreSQL").anyMatch(DataAccessResourceFailureException.class::isInstance);
    }

    private String dbStatus(UUID requestId) {
        return jdbc.queryForObject("select status from caravan_request where id = ?", String.class, requestId);
    }

    private List<String> history(UUID requestId) {
        return jdbc.queryForList("select to_status from request_status_history where request_id = ? order by occurred_at",
                String.class, requestId);
    }

    private long auditCount(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }
}

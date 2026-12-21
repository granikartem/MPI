package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditLog;
import com.karavany.audit.RequestAudit;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.domain.RequestStatusHistory;
import com.karavany.request.repository.RequestStatusHistoryRepository;
import com.karavany.risk.RiskAssessment;
import com.karavany.risk.RiskAssessmentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Основа новых интеграционных тестов, закрывающих «Известные пробелы покрытия» пп. 7–20 (INT-238…).
 * <p>
 * Наследует {@link TripIntegrationTestBase} (и {@link IntegrationTestBase}) и добавляет общие для новых классов
 * помощники: внедрение отказа через {@code @SpyBean} (RequestAudit, AuditLog, история статусов, снимки риска),
 * чтение контрольных выборок PostgreSQL/MongoDB и ожидание внедрённого исключения. Набор {@code @SpyBean}
 * одинаков во всех новых классах, поэтому они разделяют один контекст Spring (контейнеры общие).
 */
abstract class IntegrationGapsTestBase extends TripIntegrationTestBase {

    /** Внедрённый сбой зависимости; ни один обработчик контроллеров его не перехватывает. */
    static final class InjectedFailure extends RuntimeException {
        InjectedFailure(String step) {
            super("Внедрённый отказ: " + step);
        }
    }

    @FunctionalInterface
    interface Call {
        ResultActions perform() throws Exception;
    }

    /** Отказ ПОСЛЕ фактической записи в PostgreSQL (последний шаг транзакции) или на записи аудита. */
    @SpyBean
    protected RequestAudit requestAudit;
    @SpyBean
    protected AuditLog auditLog;
    @SpyBean
    protected RequestStatusHistoryRepository statusHistory;
    @SpyBean
    protected RiskAssessmentRepository riskAssessments;
    @Autowired
    protected MongoTemplate mongo;

    /** КПП маршрута «Primm → Novac» (контрольная точка NOVAC); тариф заглушки NCR — 120 CAPS. */
    protected static final String ROUTE_GATE = "CAMP_SEARCHLIGHT";
    protected static final String EVENT_ID_TAKEN = "Идентификатор события уже используется";
    protected static final String NCR_UNAVAILABLE = "Данные NCR о пошлине недоступны";
    protected static final String NO_REPORT = "Финансовый отчёт ещё не сформирован";

    // ------------------------------------------------------------------ адреса

    protected static String statusUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/status";
    }

    protected static String eventsUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/events";
    }

    protected static String deliveryUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/delivery";
    }

    protected static String confirmTollUrl(UUID requestId, UUID eventId) {
        return "/api/requests/" + requestId + "/events/" + eventId + "/toll";
    }

    protected static String recoveryUrl(UUID requestId, UUID incidentId) {
        return "/api/requests/" + requestId + "/incidents/" + incidentId + "/recovery";
    }

    protected static String receptionUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/reception";
    }

    protected static String financeUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/finance-report";
    }

    // ------------------------------------------------------------------ тела событий

    protected static Map<String, Object> gateBody(UUID eventId, OffsetDateTime at) {
        return eventBody(eventId, "GATE", at, Map.of("gate", Map.of("code", ROUTE_GATE)));
    }

    /** Тело GATE с суммой пошлины (сверяется с тарифом NCR 120 CAPS). */
    protected static Map<String, Object> gateWithAmountBody(UUID eventId, OffsetDateTime at, int amount) {
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("code", ROUTE_GATE);
        gate.put("amount", amount);
        gate.put("currency", "CAPS");
        gate.put("receipt", "");
        return eventBody(eventId, "GATE", at, Map.of("gate", gate));
    }

    /** Тело GATE с пошлиной в иностранной валюте и квитанцией (расхождение с тарифом NCR допустимо). */
    protected static Map<String, Object> gateWithReceiptBody(UUID eventId, OffsetDateTime at) {
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("code", ROUTE_GATE);
        gate.put("amount", 60);
        gate.put("currency", "NCRD");
        gate.put("receipt", "R-77");
        return eventBody(eventId, "GATE", at, Map.of("gate", gate));
    }

    protected static Map<String, Object> incidentBody(UUID eventId, String severity, OffsetDateTime at) {
        return incidentBody(eventId, severity, at, "Инцидент интеграционного теста");
    }

    protected static Map<String, Object> incidentBody(UUID eventId, String severity, OffsetDateTime at,
                                                      String description) {
        Map<String, Object> incident = new LinkedHashMap<>();
        incident.put("type", "ATTACK");
        incident.put("severity", severity);
        incident.put("description", description);
        incident.put("participants", List.of());
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("incident", incident);
        return eventBody(eventId, "INCIDENT", at, extra);
    }

    // ------------------------------------------------------------------ ожидание отказа и повторы

    protected JsonNode sendEvent(MockHttpSession session, UUID requestId, Map<String, Object> event) throws Exception {
        return body(postJson(session, eventsUrl(requestId), event).andExpect(status().isOk()));
    }

    /**
     * Ожидает отказ, внедрённый заглушкой: MockMvc пробрасывает необработанное исключение (ServletException
     * с причиной InjectedFailure); если бы его перевели в ответ, он должен быть 5xx.
     */
    protected void expectInjectedFailure(Call call) {
        ResultActions[] holder = new ResultActions[1];
        Throwable thrown = catchThrowable(() -> holder[0] = call.perform());
        if (thrown == null) {
            assertThat(holder[0].andReturn().getResponse().getStatus())
                    .as("отказ внутри операции должен завершиться ошибкой сервера").isGreaterThanOrEqualTo(500);
            return;
        }
        assertThat(Stream.iterate(thrown, Objects::nonNull, Throwable::getCause).toList())
                .as("причина ошибки — внедрённый отказ").anyMatch(InjectedFailure.class::isInstance);
    }

    /**
     * Ответ на повтор совпадает с первым: все поля равны, а время (timeField) — тот же момент
     * (повтор читается из PostgreSQL, где смещение может быть нормализовано).
     */
    protected static void assertSameResponse(JsonNode first, JsonNode repeated, String timeField) {
        assertThat(OffsetDateTime.parse(repeated.get(timeField).asText()).toInstant())
                .isEqualTo(OffsetDateTime.parse(first.get(timeField).asText()).toInstant());
        ObjectNode expected = first.deepCopy();
        ObjectNode actual = repeated.deepCopy();
        expected.remove(timeField);
        actual.remove(timeField);
        assertThat(actual).isEqualTo(expected);
    }

    /** Запускает вызовы одновременно (общий старт по CountDownLatch) и возвращает результаты в исходном порядке. */
    protected static List<MvcResult> concurrently(List<Callable<MvcResult>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CountDownLatch ready = new CountDownLatch(calls.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Callable<MvcResult> call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return call.call();
                }));
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).as("все потоки готовы").isTrue();
            start.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ контрольные выборки PostgreSQL

    protected int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    protected String dbStatus(UUID requestId) {
        return jdbc.queryForObject("select status from caravan_request where id = ?", String.class, requestId);
    }

    protected List<String> historyStatuses(UUID requestId) {
        return jdbc.queryForList("select to_status from request_status_history where request_id = ? order by occurred_at",
                String.class, requestId);
    }

    protected int historyCount(UUID requestId, String toStatus) {
        return count("select count(*) from request_status_history where request_id = ? and to_status = ?",
                requestId, toStatus);
    }

    protected List<String> eventKinds(UUID requestId) {
        return jdbc.queryForList("select kind from trip_field_event where request_id = ? order by sequence_no",
                String.class, requestId);
    }

    protected int eventCount(UUID requestId, String kind) {
        return count("select count(*) from trip_field_event where request_id = ? and kind = ?", requestId, kind);
    }

    /** Сумма пошлины из сохранённого документа события КПП (null — пошлина не подтверждена или события нет). */
    protected BigDecimal gateAmount(UUID eventId) {
        List<String> amounts = jdbc.queryForList(
                "select document->'gate'->>'amount' from trip_field_event where event_id = ?", String.class, eventId);
        return amounts.isEmpty() || amounts.get(0) == null ? null : new BigDecimal(amounts.get(0));
    }

    protected String gateTariffAsOf(UUID eventId) {
        List<String> values = jdbc.queryForList(
                "select document->'gate'->>'tariffAsOf' from trip_field_event where event_id = ?", String.class, eventId);
        return values.isEmpty() ? null : values.get(0);
    }

    protected long riskSnapshots(UUID requestId) {
        return mongo.count(Query.query(Criteria.where("requestId").is(requestId)), RiskAssessment.class);
    }

    protected RiskAssessment latestSnapshot(UUID requestId) {
        return riskAssessments.findFirstByRequestIdOrderByComputedAtDesc(requestId)
                .orElseThrow(() -> new AssertionError("Нет снимка оценки риска для заявки " + requestId));
    }

    /** Сохранённые в PostgreSQL итоги риска и ценность груза заявки. */
    protected Map<String, Object> riskRow(UUID requestId) {
        return jdbc.queryForMap("select cargo_value_caps, risk_score, risk_status, recommendation "
                + "from caravan_request where id = ?", requestId);
    }

    protected List<UUID> crewUserIds(UUID requestId) {
        return jdbc.queryForList("select user_id from trip_crew_member where request_id = ?", UUID.class, requestId);
    }

    // ------------------------------------------------------------------ контрольные выборки MongoDB

    protected long auditCount(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }

    /** Записи аудита REQUEST_STATUS_CHANGED организации с целевым статусом to. */
    protected long statusAuditCount(TestOrg org, String to) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id())
                .and("type").is("REQUEST_STATUS_CHANGED").and("details.to").is(to)), AuditEvent.class);
    }

    protected long auditCountByOrganization(UUID organizationId, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(organizationId).and("type").is(type)),
                AuditEvent.class);
    }

    // ------------------------------------------------------------------ /api/health и время

    /** Ответ /api/health: доступен без сессии. */
    protected JsonNode health() throws Exception {
        return body(getJson(null, "/api/health").andExpect(status().isOk()));
    }

    /** Накопленное число отказов записи в MongoDB по разделу health (audit или riskSnapshots). */
    protected long failures(String section) throws Exception {
        return health().get(section).get("failures").asLong();
    }

    protected static String isoHoursAgo(long hours) {
        return OffsetDateTime.now(ZoneOffset.UTC).minusHours(hours).truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    // ------------------------------------------------------------------ мелкие операции REST

    protected ResultActions patchJson(MockHttpSession session, String url, Object payload) throws Exception {
        var request = patch(url).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload));
        return mvc.perform(session == null ? request : request.session(session));
    }

    /** PATCH /api/users/{id}/rate под диспетчером организации; проверяет ответ и app_user.rate_caps. */
    protected void setRate(TestOrg org, UUID userId, int rate) throws Exception {
        patchJson(org.as("DISPATCHER"), "/api/users/" + userId + "/rate", Map.of("rateCaps", rate))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select rate_caps from app_user where id = ?", Integer.class, userId))
                .isEqualTo(rate);
    }

    /** Две независимые сессии одного и того же мастера (для параллельной отправки дублей). */
    protected MockHttpSession newMasterSession(TestOrg org) throws Exception {
        return login(org.login("CARAVAN_MASTER"), PASSWORD);
    }
}

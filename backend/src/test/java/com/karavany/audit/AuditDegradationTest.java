package com.karavany.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.integration.TripIntegrationTestBase;
import com.karavany.risk.RiskAssessment;
import com.karavany.risk.RiskAssessmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEG-01…DEG-03: деградация вспомогательной MongoDB (TestPlan 5.2.10, RL-1, RL-4; REC-01, REC-02) — класс
 * {@code *DegradationTest} из команды плана. Отказ записи/удаления аудита или снимка риска не отменяет основную
 * операцию в PostgreSQL: заявка создаётся, статус меняется, данные сохранены; ложного подтверждения записи нет,
 * а {@code /api/health} показывает деградацию раздела (audit / riskSnapshots), не выдавая её за успех.
 *
 * <p>Отказы внедряются заглушками {@code @SpyBean} репозиториев MongoDB (AuditEventRepository,
 * RiskAssessmentRepository); PostgreSQL и MongoDB настоящие (Testcontainers). Набор {@code @SpyBean} создаёт
 * отдельный контекст Spring со своим учётом отказов {@link AuxiliaryWrites}, поэтому счётчик отказов читается
 * как «было + 1». Основные сценарии отката PostgreSQL и аудита уже покрыты INT-210…INT-237
 * (TransactionIntegrityIntegrationTest) — здесь сосредоточены именованные тесты деградации и восстановления.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@TestPropertySource(properties = "karavany.audit.retry-delay-ms=3600000")
class AuditDegradationTest extends TripIntegrationTestBase {

    @SpyBean
    private AuditEventRepository auditEvents;
    @SpyBean
    private RiskAssessmentRepository riskAssessments;

    @Autowired
    private MongoTemplate mongo;

    @Autowired
    private AuditOutbox outbox;

    /** Внедрённый сбой зависимости; ошибка не перехватывается обработчиками контроллеров. */
    static final class InjectedFailure extends RuntimeException {
        InjectedFailure(String step) {
            super("Внедрённый отказ: " + step);
        }
    }

    // ================================================================== DEG-01

    @Test
    @DisplayName("DEG-01 / UC-1, RL-1, RL-4: отказ записи аудита в MongoDB при создании заявки не отменяет операцию — "
            + "201, заявка, история и снимок риска сохранены, записи REQUEST_CREATED нет, /api/health: status=degraded, "
            + "audit.status=degraded, postgres и mongo = up; после восстановления новые записи аудита идут, счётчик не растёт")
    void requestCreationSurvivesAuditFailureAndHealthShowsDegradation() throws Exception {
        TestOrg org = newOrganization();
        outbox.retryPending();
        long failuresBefore = failures("audit");

        doThrow(new InjectedFailure("аудит создания заявки")).when(auditEvents)
                .save(argThat(e -> e != null
                        && "REQUEST_CREATED".equals(e.getType()) && org.id().equals(e.getOrganizationId())));

        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", requestPayload())
                .andExpect(status().isCreated()));
        String requestId = created.get("id").asText();
        assertThat(created.get("status").asText()).isEqualTo("DRAFT");

        // Основная операция выполнена, аудит ожидает повторной доставки в PostgreSQL.
        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class,
                java.util.UUID.fromString(requestId))).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("select count(*) from request_status_history where request_id = ?",
                Integer.class, java.util.UUID.fromString(requestId))).isEqualTo(1);
        assertThat(riskSnapshots(java.util.UUID.fromString(requestId))).isEqualTo(1);
        assertThat(auditCount(org, "REQUEST_CREATED")).isZero();
        String pendingId = jdbc.queryForObject("select event_id from audit_outbox "
                + "where payload::jsonb ->> 'type' = 'REQUEST_CREATED'", String.class);
        assertThat(pendingId).isNotBlank();

        // /api/health различает виды зависимостей: сама MongoDB доступна, деградировала только запись аудита.
        JsonNode health = health();
        assertThat(health.get("postgres").asText()).isEqualTo("up");
        assertThat(health.get("mongo").asText()).isEqualTo("up");
        assertThat(health.get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("dependencies").get("postgres").asText()).isEqualTo("required");
        assertThat(health.get("dependencies").get("mongo").asText()).isEqualTo("auxiliary");
        assertThat(health.get("audit").get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("audit").get("failures").asLong()).isEqualTo(failuresBefore + 1);
        assertThat(health.get("audit").get("lastFailureAt").isNull()).isFalse();
        assertThat(health.get("audit").get("lastError").asText()).isEqualTo("InjectedFailure");
        assertThat(health.get("riskSnapshots").get("status").asText()).isEqualTo("ok");
        assertThat(health.get("riskSnapshots").get("failures").asLong()).isZero();

        // Возврат MongoDB: заглушка снята, следующие операции снова пишут аудит; счётчик отказов не растёт,
        // а признак degraded по правилу AuxiliaryWrites держится окно 15 минут после последнего отказа.
        reset(auditEvents);
        outbox.retryPending();
        assertThat(auditCount(org, "REQUEST_CREATED")).isEqualTo(1);
        assertThat(auditEvents.findById(pendingId)).isPresent();
        assertThat(jdbc.queryForObject("select count(*) from audit_outbox where event_id = ?",
                Long.class, pendingId)).isZero();
        outbox.retryPending();
        assertThat(auditCount(org, "REQUEST_CREATED")).isEqualTo(1);
        makeReady(org, java.util.UUID.fromString(requestId));
        assertThat(auditCount(org, "TRIP_CREW_CHANGED")).isEqualTo(1);
        assertThat(auditCount(org, "REQUEST_STATUS_CHANGED")).isEqualTo(1);
        assertThat(auditCount(org, "SUPPLY_STOCK_RECEIVED")).isEqualTo(4);
        JsonNode afterRecovery = health();
        assertThat(afterRecovery.get("audit").get("failures").asLong()).isEqualTo(failuresBefore + 1);
        assertThat(afterRecovery.get("audit").get("status").asText()).isEqualTo("degraded");
        assertThat(afterRecovery.get("status").asText()).isEqualTo("degraded");
    }

    // ================================================================== DEG-02

    @Test
    @DisplayName("DEG-02 / UC-1, UC-7, RL-1, RL-4: отказ записи снимка риска в MongoDB не отменяет создание заявки — "
            + "201, risk_score в PostgreSQL и рекомендация сохранены, снимка нет (GET /risk → 400), /api/health: "
            + "riskSnapshots.status=degraded, audit.status=ok; после восстановления POST /risk-score сохраняет снимок")
    void requestCreationSurvivesRiskSnapshotFailureAndRecovers() throws Exception {
        TestOrg org = newOrganization();
        long snapshotsBefore = failures("riskSnapshots");
        long auditBefore = failures("audit");

        doThrow(new InjectedFailure("снимок риска заявки")).when(riskAssessments).save(any(RiskAssessment.class));

        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", requestPayload())
                .andExpect(status().isCreated()));
        java.util.UUID requestId = java.util.UUID.fromString(created.get("id").asText());

        // Расчёт риска и его итоги в PostgreSQL сохранены — отказ MongoDB затронул только вспомогательный снимок.
        Map<String, Object> row = jdbc.queryForMap("select risk_score, risk_status, recommendation "
                + "from caravan_request where id = ?", requestId);
        assertThat(row.get("risk_score")).isEqualTo(52);
        assertThat(row.get("risk_status")).as("статус риска из ответа Intel").isNotNull();
        assertThat(row.get("recommendation")).isNotNull();
        assertThat(riskSnapshots(requestId)).isZero();
        getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/risk")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Оценка риска не найдена для заявки: " + requestId));

        JsonNode health = health();
        assertThat(health.get("postgres").asText()).isEqualTo("up");
        assertThat(health.get("mongo").asText()).isEqualTo("up");
        assertThat(health.get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("riskSnapshots").get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("riskSnapshots").get("failures").asLong()).isEqualTo(snapshotsBefore + 1);
        assertThat(health.get("riskSnapshots").get("lastError").asText()).isEqualTo("InjectedFailure");
        assertThat(health.get("audit").get("status").asText()).as("аудит не затронут").isEqualTo("ok");
        assertThat(health.get("audit").get("failures").asLong()).isEqualTo(auditBefore);

        // Восстановление: повторный расчёт риска (UC-7) снова сохраняет снимок; счётчик отказов не растёт.
        reset(riskAssessments);
        JsonNode recalculated = body(postJson(org.as("DISPATCHER"),
                "/api/requests/" + requestId + "/risk-score", Map.of()).andExpect(status().isOk()));
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(52);
        assertThat(riskSnapshots(requestId)).isEqualTo(1);
        getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/risk").andExpect(status().isOk());
        assertThat(failures("riskSnapshots")).isEqualTo(snapshotsBefore + 1);
    }

    // ================================================================== DEG-03

    @Test
    @DisplayName("DEG-03 / UC-7, UC-23, RL-1, RL-4: отказ удаления снимка риска в MongoDB не отменяет сброс риска — "
            + "200, в PostgreSQL «Н/Д», снимок остался, /api/health: riskSnapshots degraded; после восстановления "
            + "POST /risk-score снова считает риск и сохраняет новый снимок")
    void riskResetSurvivesSnapshotDeleteFailure() throws Exception {
        TestOrg org = newOrganization();
        java.util.UUID requestId = newRequest(org, 1000);
        assertThat(riskSnapshots(requestId)).isEqualTo(1);
        long snapshotsBefore = failures("riskSnapshots");
        long auditBefore = failures("audit");

        doThrow(new InjectedFailure("удаление снимков риска")).when(riskAssessments).deleteByRequestId(eq(requestId));

        JsonNode cleared = body(mvc.perform(delete("/api/requests/" + requestId + "/risk")
                        .session(org.as("DISPATCHER")))
                .andExpect(status().isOk()));
        assertThat(cleared.get("riskScore").isNull()).isTrue();
        assertThat(cleared.get("riskStatus").asText()).isEqualTo("NA");
        assertThat(cleared.get("recommendation").isNull()).isTrue();

        Map<String, Object> row = jdbc.queryForMap("select risk_score, risk_status, recommendation "
                + "from caravan_request where id = ?", requestId);
        assertThat(row.get("risk_score")).isNull();
        assertThat(row.get("risk_status")).isEqualTo("NA");
        assertThat(row.get("recommendation")).isNull();
        // Удаление снимка не прошло: старый снимок остался в MongoDB, отказ учтён и виден в health.
        assertThat(riskSnapshots(requestId)).isEqualTo(1);
        JsonNode health = health();
        assertThat(health.get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("riskSnapshots").get("status").asText()).isEqualTo("degraded");
        assertThat(health.get("riskSnapshots").get("failures").asLong()).isEqualTo(snapshotsBefore + 1);
        assertThat(health.get("audit").get("status").asText()).isEqualTo("ok");
        assertThat(health.get("audit").get("failures").asLong()).isEqualTo(auditBefore);

        // Восстановление: новый расчёт сохраняет снимок, разбор риска снова доступен.
        reset(riskAssessments);
        JsonNode recalculated = body(postJson(org.as("DISPATCHER"),
                "/api/requests/" + requestId + "/risk-score", Map.of()).andExpect(status().isOk()));
        assertThat(recalculated.get("riskScore").asInt()).isEqualTo(52);
        assertThat(riskSnapshots(requestId)).as("старый снимок + новый после восстановления").isEqualTo(2);
        getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/risk").andExpect(status().isOk());
        assertThat(failures("riskSnapshots")).isEqualTo(snapshotsBefore + 1);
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

    /** Ответ /api/health: доступен без сессии. */
    private JsonNode health() throws Exception {
        return body(getJson(null, "/api/health").andExpect(status().isOk()));
    }

    /** Накопленное число отказов записи в MongoDB по разделу health (audit или riskSnapshots). */
    private long failures(String section) throws Exception {
        return health().get(section).get("failures").asLong();
    }

    private long riskSnapshots(java.util.UUID requestId) {
        return mongo.count(Query.query(Criteria.where("requestId").is(requestId)), RiskAssessment.class);
    }

    private long auditCount(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }
}

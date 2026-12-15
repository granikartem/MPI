package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.audit.AuditLog;
import com.karavany.audit.RequestAudit;
import com.karavany.preparation.TripPreparationStore;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.domain.RequestStatusHistory;
import com.karavany.request.repository.RequestStatusHistoryRepository;
import com.karavany.risk.RiskAssessment;
import com.karavany.risk.RiskAssessmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-210…INT-237: границы транзакций и повторная передача (TestPlan 5.2.8, шаги 5 и 6; протокол 7.4.8, INT-02 и INT-03).
 * <p>
 * Откат: отказ внедряется через {@link SpyBean} в зависимость PostgreSQL, вызываемую на последнем (или промежуточном)
 * шаге операции, — историю статусов, JdbcClient-хранилище подготовки рейса, репозитории заявок и пользователей
 * (часто после реального вызова: строки уже записаны и должны откатиться); ожидание — ошибка сервера и состояние
 * PostgreSQL, равное исходному. Аудит и снимки риска пишутся в MongoDB только после коммита (SAD, разделы 9 и 10),
 * поэтому при откате их нет — INT-217 проверяет это для аудита смены статуса, зарегистрированного до отказа.
 * <p>
 * Отказ вспомогательной MongoDB (заглушка {@code AuditEventRepository.save} / {@code RiskAssessmentRepository.save})
 * операцию не отменяет (RL-1): ответ успешный, PostgreSQL изменён, записи аудита или снимка нет, а {@code /api/health}
 * показывает деградацию ({@code audit}/{@code riskSnapshots}: status = degraded, счётчик отказов вырос) — пропуск аудита
 * не скрывается (RL-4, TestPlan 5.2.10).
 * <p>
 * Идемпотентность: повтор события рейса и подтверждения доставки с тем же идентификатором — тот же ответ и один
 * бизнес-эффект (строка PostgreSQL, переход статуса, запись аудита), в том числе при повторе накопленного пакета
 * и при параллельной отправке; тот же идентификатор с другим автором, типом или рейсом — 409.
 * <p>
 * Набор {@code @SpyBean} создаёт отдельный контекст Spring (контейнеры общие) со своим учётом отказов MongoDB;
 * заглушки сбрасываются после каждого теста (MockReset.AFTER), внутри теста — явным {@code reset} перед повтором.
 */
class TransactionIntegrityIntegrationTest extends TripIntegrationTestBase {

    /** КПП маршрута «Primm → Novac» (контрольная точка NOVAC). */
    private static final String ROUTE_GATE = "CAMP_SEARCHLIGHT";
    private static final String EVENT_ID_TAKEN = "Идентификатор события уже используется";

    @SpyBean
    private RequestAudit requestAudit;
    @SpyBean
    private AuditEventRepository auditEvents;
    @SpyBean
    private RequestStatusHistoryRepository statusHistory;
    @SpyBean
    private TripPreparationStore preparationStore;
    @SpyBean
    private RiskAssessmentRepository riskAssessments;
    @SpyBean
    private AuditLog auditLog;

    @Autowired
    private MongoTemplate mongo;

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

    // ================================================================== откат при отказе

    @Test
    @DisplayName("INT-210 / UC-2, FR-2, FR-3 — сбой записи истории при смене статуса DRAFT → CANCELLED: ошибка сервера, "
            + "заявка остаётся DRAFT, в истории только запись создания, аудита смены нет; повтор без сбоя проходит")
    void statusChangeRolledBackWhenHistoryFails() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        doThrow(new InjectedFailure("запись истории статуса")).when(statusHistory)
                .saveAndFlush(ArgumentMatchers.<RequestStatusHistory>argThat(h -> h != null
                        && h.getToStatus() == RequestStatus.CANCELLED && h.getRequest() != null
                        && requestId.equals(h.getRequest().getId())));

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), statusUrl(requestId),
                Map.of("targetStatus", "CANCELLED", "reason", "Клиент отказался")));

        assertThat(dbStatus(requestId)).isEqualTo("DRAFT");
        assertThat(statusOf(org, requestId)).isEqualTo("DRAFT");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT");
        assertThat(statusAudits(org, "CANCELLED")).isZero();

        reset(statusHistory);
        changeStatus(org.as("DISPATCHER"), requestId, "CANCELLED", "Клиент отказался");
        assertThat(dbStatus(requestId)).isEqualTo("CANCELLED");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "CANCELLED");
        assertThat(statusAudits(org, "CANCELLED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-211 / UC-2, FR-2, FR-3, RL-1, RL-4 — отказ журнала аудита MongoDB при смене статуса DRAFT → CANCELLED "
            + "не откатывает операцию: 200, статус и история PostgreSQL сохранены, записи аудита нет, /api/health "
            + "показывает деградацию аудита (откат при сбое последнего шага PostgreSQL — INT-210)")
    void statusChangeSurvivesAuditFailure() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        long failuresBefore = failures("audit");
        doThrow(new InjectedFailure("аудит смены статуса")).when(auditEvents)
                .save(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "REQUEST_STATUS_CHANGED".equals(e.getType()) && e.getDetails() != null
                        && requestId.equals(e.getDetails().get("requestId"))));

        JsonNode changed = body(postJson(org.as("DISPATCHER"), statusUrl(requestId),
                Map.of("targetStatus", "CANCELLED", "reason", "Клиент отказался")).andExpect(status().isOk()));

        assertThat(changed.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(dbStatus(requestId)).isEqualTo("CANCELLED");
        assertThat(statusOf(org, requestId)).isEqualTo("CANCELLED");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "CANCELLED");
        assertThat(statusAudits(org, "CANCELLED")).isZero();
        assertAuxiliaryDegraded("audit", failuresBefore + 1);
    }
    @Test
    @DisplayName("INT-212 / UC-1, UC-5, UC-7, FR-1, RL-1, RL-4 — создание заявки с ручным маршрутом: сбой записи истории "
            + "(последний шаг PostgreSQL, заявка и маршрут уже записаны saveAndFlush) не оставляет ни маршрута, ни "
            + "участков, ни заявки, ни истории; повтор при отказе MongoDB (аудит и снимок риска) создаёт заявку с "
            + "итогами риска в PostgreSQL, без записи аудита и снимка, health показывает деградацию audit и riskSnapshots")
    void requestCreationRollsBackOnHistoryFailureAndSurvivesMongoFailure() throws Exception {
        TestOrg org = newOrganization();
        String routeName = unique("Ручной маршрут");
        Map<String, Object> payload = Map.of("origin", "Primm", "destination", "Novac",
                "departureDate", LocalDate.now().plusDays(3).toString(), "cargoDescription", "Ящики",
                "cargoValueCaps", 1000, "routeName", routeName, "departureTime", "08:00",
                "segments", List.of(
                        Map.of("fromCode", "PRIMM", "toCode", "NIPTON", "distanceKm", 40.0),
                        Map.of("fromCode", "NIPTON", "toCode", "NOVAC", "distanceKm", 55.0)));
        doThrow(new InjectedFailure("после записи заявки, маршрута и истории")).when(requestAudit)
                .record(eq("REQUEST_CREATED"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(org.as("DISPATCHER"), "/api/requests", payload));

        assertThat(count("select count(*) from caravan_request where organization_id = ?", org.id())).isZero();
        assertThat(count("select count(*) from route where organization_id = ?", org.id())).isZero();
        assertThat(count("select count(*) from route where name = ?", routeName)).isZero();
        assertThat(count("select count(*) from route_segment s join route r on r.id = s.route_id where r.name = ?",
                routeName)).isZero();
        assertThat(count("""
                select count(*) from request_status_history h join caravan_request r on r.id = h.request_id
                where r.organization_id = ?""", org.id())).isZero();
        assertThat(audits(org, "REQUEST_CREATED")).isZero();

        reset(requestAudit);
        long auditFailuresBefore = failures("audit");
        long snapshotFailuresBefore = failures("riskSnapshots");
        doThrow(new InjectedFailure("аудит создания заявки")).when(auditEvents)
                .save(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "REQUEST_CREATED".equals(e.getType()) && org.id().equals(e.getOrganizationId())));
        doThrow(new InjectedFailure("снимок риска")).when(riskAssessments).save(any(RiskAssessment.class));

        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", payload)
                .andExpect(status().isCreated()));

        UUID requestId = UUID.fromString(created.get("id").asText());
        assertThat(created.get("routeName").asText()).isEqualTo(routeName);
        assertThat(count("select count(*) from route where name = ?", routeName)).isEqualTo(1);
        assertThat(count("select count(*) from route_segment s join route r on r.id = s.route_id where r.name = ?",
                routeName)).isEqualTo(2);
        assertThat(count("select count(*) from caravan_request where organization_id = ?", org.id())).isEqualTo(1);
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT");
        Map<String, Object> risk = jdbc.queryForMap("select risk_score, risk_status from caravan_request where id = ?",
                requestId);
        assertThat(risk.get("risk_status")).isEqualTo("OK");
        assertThat(risk.get("risk_score")).isNotNull();
        assertThat(audits(org, "REQUEST_CREATED")).isZero();
        assertThat(riskSnapshots(requestId)).isZero();
        getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/risk").andExpect(status().isBadRequest());
        assertAuxiliaryDegraded("audit", auditFailuresBefore + 1);
        assertAuxiliaryDegraded("riskSnapshots", snapshotFailuresBefore + 1);
    }
    @Test
    @DisplayName("INT-213 / UC-32, FR-23, FR-25, RL-1, RL-4 — создание организации с первым диспетчером: отказ сразу после "
            + "записи диспетчера (последний шаг PostgreSQL) не сохраняет ни организацию, ни диспетчера; повтор с теми же "
            + "данными при отказе аудита MongoDB проходит (201) без записи ORGANIZATION_CREATED, health — деградация аудита")
    void organizationCreationRollsBackOnUserFailureAndSurvivesAuditFailure() throws Exception {
        MockHttpSession admin = superuser();
        String name = unique("Орг-откат");
        String login = unique("disp");
        Map<String, Object> payload = Map.of("name", name, "subscriptionTier", "STANDARD",
                "firstDispatcher", Map.of("fullName", "Диспетчер " + name, "login", login,
                        "initialPassword", PASSWORD, "contactChannel", "tg"));
        doThrow(new InjectedFailure("после записи организации и первого диспетчера")).when(auditLog)
                .record(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "ORGANIZATION_CREATED".equals(e.getType())));

        expectInjectedFailure(() -> postJson(admin, "/api/organizations", payload));

        assertThat(count("select count(*) from organization where name = ?", name)).isZero();
        assertThat(count("select count(*) from app_user where lower(login) = lower(?)", login)).isZero();
        assertThat(organizationAudits(name)).isZero();

        reset(auditLog);
        long failuresBefore = failures("audit");
        doThrow(new InjectedFailure("аудит создания организации")).when(auditEvents)
                .save(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "ORGANIZATION_CREATED".equals(e.getType()) && e.getDetails() != null
                        && name.equals(e.getDetails().get("organizationName"))));

        JsonNode created = body(postJson(admin, "/api/organizations", payload).andExpect(status().isCreated()));

        assertThat(created.get("name").asText()).isEqualTo(name);
        assertThat(count("select count(*) from organization where name = ?", name)).isEqualTo(1);
        assertThat(count("select count(*) from app_user where lower(login) = lower(?) and role = 'DISPATCHER'", login))
                .isEqualTo(1);
        assertThat(organizationAudits(name)).isZero();
        assertAuxiliaryDegraded("audit", failuresBefore + 1);
    }
    @Test
    @DisplayName("INT-214 / UC-9, FR-9 — отказ сразу после перезаписи команды (удаление и вставка строк уже выполнены): "
            + "прежний состав команды восстановлен, аудит изменения не записан")
    void teamReplacementRolledBackAfterStoreWrite() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        prepareTeam(org, requestId);
        List<String> crewBefore = crew(requestId);
        long crewAuditsBefore = audits(org, "TRIP_CREW_CHANGED");
        UUID newGuard = createStaff(org, "GUARD", unique("guar"));
        List<Map<String, Object>> replacement = List.of(
                Map.of("role", "CARAVAN_MASTER", "userId", org.userId("CARAVAN_MASTER").toString(), "extraGuard", false),
                Map.of("role", "GUARD", "userId", newGuard.toString(), "extraGuard", false));
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new InjectedFailure("после записи команды");
        }).when(preparationStore).saveCrew(eq(requestId), anyList());

        expectInjectedFailure(() -> putJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/team", replacement));

        assertThat(crew(requestId)).isEqualTo(crewBefore);
        assertThat(count("select count(*) from trip_crew_member where request_id = ? and user_id = ?", requestId, newGuard))
                .isZero();
        assertThat(audits(org, "TRIP_CREW_CHANGED")).isEqualTo(crewAuditsBefore);
    }

    @Test
    @DisplayName("INT-215 / UC-11, FR-12, RL-1, RL-4 — замена груз-манифеста: отказ сразу после перезаписи позиций "
            + "(последний шаг PostgreSQL) сохраняет прежние примечание, позиции и пломбу; повтор при отказе аудита MongoDB "
            + "заменяет манифест (200) без записи CARGO_MANIFEST_SAVED, health — деградация аудита")
    void manifestReplacementRollsBackOnStoreFailureAndSurvivesAuditFailure() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        prepareManifest(org, requestId, DEFAULT_SEAL);
        List<String> itemsBefore = manifestItems(requestId);
        long manifestAuditsBefore = audits(org, "CARGO_MANIFEST_SAVED");
        Map<String, Object> replacement = Map.of("note", "Новый манифест", "items", List.of(
                Map.of("name", "Бочки с топливом", "quantity", 3, "unit", "шт", "packaging", "бочка",
                        "sealCode", "SEAL-NEW")));
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new InjectedFailure("после записи манифеста");
        }).when(preparationStore).saveManifest(eq(requestId), any());

        expectInjectedFailure(() -> putJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + requestId + "/manifest",
                replacement));

        assertThat(jdbc.queryForObject("select note from cargo_manifest where request_id = ?", String.class, requestId))
                .isEqualTo("Манифест интеграционного теста");
        assertThat(manifestItems(requestId)).isEqualTo(itemsBefore).hasSize(2);
        assertThat(count("select count(*) from cargo_manifest_item where request_id = ? and seal_code = 'SEAL-NEW'",
                requestId)).isZero();
        assertThat(preparation(org, requestId).get("manifest").get("items")).hasSize(2);
        assertThat(audits(org, "CARGO_MANIFEST_SAVED")).isEqualTo(manifestAuditsBefore);

        reset(preparationStore);
        long failuresBefore = failures("audit");
        doThrow(new InjectedFailure("аудит манифеста")).when(auditEvents)
                .save(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "CARGO_MANIFEST_SAVED".equals(e.getType()) && org.id().equals(e.getOrganizationId())));

        putJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + requestId + "/manifest", replacement)
                .andExpect(status().isOk());

        assertThat(jdbc.queryForObject("select note from cargo_manifest where request_id = ?", String.class, requestId))
                .isEqualTo("Новый манифест");
        assertThat(count("select count(*) from cargo_manifest_item where request_id = ? and seal_code = 'SEAL-NEW'",
                requestId)).isEqualTo(1);
        assertThat(manifestItems(requestId)).hasSize(1);
        assertThat(audits(org, "CARGO_MANIFEST_SAVED")).isEqualTo(manifestAuditsBefore);
        assertAuxiliaryDegraded("audit", failuresBefore + 1);
    }
    @Test
    @DisplayName("INT-216 / UC-13, FR-8 — отказ сразу после перезаписи резерва припасов (строки уже удалены и вставлены): "
            + "прежний резерв и складские остатки не изменились")
    void supplyReservationRolledBackAfterStoreWrite() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        prepareSupplies(org, requestId);
        List<String> reservedBefore = reservations(requestId);
        List<String> stockBefore = stock(org);
        long reserveAuditsBefore = audits(org, "TRIP_SUPPLIES_RESERVED");
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new InjectedFailure("после записи резерва");
        }).when(preparationStore).saveSupplies(eq(requestId), anyList());

        expectInjectedFailure(() -> putJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + requestId + "/supplies",
                List.of(Map.of("kind", "WATER", "quantity", 20))));

        assertThat(reservations(requestId)).isEqualTo(reservedBefore)
                .containsExactly("AMMUNITION:10", "FOOD:10", "MEDICAL:10", "WATER:10");
        assertThat(stock(org)).isEqualTo(stockBefore);
        assertThat(audits(org, "TRIP_SUPPLIES_RESERVED")).isEqualTo(reserveAuditsBefore);
    }

    @Test
    @DisplayName("INT-217 / UC-16, FR-18, FR-2, FR-3, RL-4 — событие DEPARTED: отказ на последнем шаге (после перехода "
            + "READY → EN_ROUTE и регистрации его аудита) откатывает событие, переход и историю, и ни аудит смены статуса, "
            + "ни аудит выхода не пишутся; повтор с тем же eventId при отказе аудита MongoDB проходит без TRIP_DEPARTED")
    void departureRollsBackWithoutAuditAndSurvivesAuditFailure() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();
        sendEvent(master, requestId, eventBody(UUID.randomUUID(), "LOADED", at.minusMinutes(2), Map.of()));
        UUID departedId = UUID.randomUUID();
        Map<String, Object> departed = eventBody(departedId, "DEPARTED", at.minusMinutes(1), Map.of());
        doThrow(new InjectedFailure("последний шаг выхода")).when(requestAudit)
                .record(eq("TRIP_DEPARTED"), any(), any(), anyMap());

        expectInjectedFailure(() -> postJson(master, eventsUrl(requestId), departed));

        assertThat(dbStatus(requestId)).isEqualTo("READY");
        assertThat(eventKinds(requestId)).containsExactly("LOADED");
        assertThat(count("select count(*) from trip_field_event where event_id = ?", departedId)).isZero();
        assertThat(historyCount(requestId, "EN_ROUTE")).isZero();
        // Аудит смены статуса был зарегистрирован до отказа, но откат транзакции его отменил.
        assertThat(statusAudits(org, "EN_ROUTE")).isZero();
        assertThat(audits(org, "TRIP_DEPARTED")).isZero();

        reset(requestAudit);
        long failuresBefore = failures("audit");
        doThrow(new InjectedFailure("аудит выхода")).when(auditEvents)
                .save(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "TRIP_DEPARTED".equals(e.getType()) && org.id().equals(e.getOrganizationId())));

        JsonNode retried = sendEvent(master, requestId, departed);

        assertThat(retried.get("eventId").asText()).isEqualTo(departedId.toString());
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(historyCount(requestId, "EN_ROUTE")).isEqualTo(1);
        assertThat(statusAudits(org, "EN_ROUTE")).isEqualTo(1);
        assertThat(audits(org, "TRIP_DEPARTED")).isZero();
        assertAuxiliaryDegraded("audit", failuresBefore + 1);
    }
    @Test
    @DisplayName("INT-218 / UC-19, FR-19, FR-20, RL-1, RL-4 — инцидент высокой тяжести: сбой записи истории перехода "
            + "EN_ROUTE → DELAYED (последний шаг PostgreSQL) откатывает карточку инцидента и переход; повтор при отказе "
            + "аудита MongoDB регистрирует инцидент и задержку без записи TRIP_INCIDENT, health — деградация аудита")
    void incidentRollsBackOnHistoryFailureAndSurvivesAuditFailure() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID incidentId = UUID.randomUUID();
        Map<String, Object> incident = incidentBody(incidentId, "HIGH", now());
        doThrow(new InjectedFailure("запись истории задержки")).when(statusHistory)
                .saveAndFlush(ArgumentMatchers.<RequestStatusHistory>argThat(h -> h != null
                        && h.getToStatus() == RequestStatus.DELAYED && h.getRequest() != null
                        && requestId.equals(h.getRequest().getId())));

        expectInjectedFailure(() -> postJson(master, eventsUrl(requestId), incident));

        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventCount(requestId, "INCIDENT")).isZero();
        assertThat(historyCount(requestId, "DELAYED")).isZero();
        assertThat(body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices").andExpect(status().isOk())))
                .isEmpty();
        assertThat(audits(org, "TRIP_INCIDENT")).isZero();

        reset(statusHistory);
        long failuresBefore = failures("audit");
        doThrow(new InjectedFailure("аудит инцидента")).when(auditEvents)
                .save(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "TRIP_INCIDENT".equals(e.getType()) && org.id().equals(e.getOrganizationId())));

        sendEvent(master, requestId, incident);

        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(1);
        assertThat(historyCount(requestId, "DELAYED")).isEqualTo(1);
        assertThat(statusAudits(org, "DELAYED")).isEqualTo(1);
        assertThat(audits(org, "TRIP_INCIDENT")).isZero();
        assertAuxiliaryDegraded("audit", failuresBefore + 1);
    }
    @Test
    @DisplayName("INT-219 / UC-14, FR-15, FR-3 — сбой записи истории при подтверждении доставки: уже вставленное "
            + "подтверждение (JdbcClient) откатывается вместе со статусом в общей транзакции; повтор с тем же eventId проходит")
    void deliveryRolledBackWhenHistoryFails() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        UUID deliveryId = UUID.randomUUID();
        Map<String, Object> delivery = deliveryBody(deliveryId, DEFAULT_SEAL, true);
        doThrow(new InjectedFailure("запись истории доставки")).when(statusHistory)
                .saveAndFlush(ArgumentMatchers.<RequestStatusHistory>argThat(h -> h != null
                        && h.getToStatus() == RequestStatus.DELIVERED && h.getRequest() != null
                        && requestId.equals(h.getRequest().getId())));

        expectInjectedFailure(() -> postJson(master(org, requestId), deliveryUrl(requestId), delivery));

        assertDeliveryNotRegistered(org, requestId);

        reset(statusHistory);
        JsonNode retried = body(postJson(master(org, requestId), deliveryUrl(requestId), delivery)
                .andExpect(status().isOk()));
        assertThat(retried.get("eventId").asText()).isEqualTo(deliveryId.toString());
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ? and event_id = ?",
                requestId, deliveryId)).isEqualTo(1);
        assertThat(historyCount(requestId, "DELIVERED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-220 / UC-14, FR-15, RL-1, RL-4 — отказ аудита MongoDB при подтверждении доставки не откатывает "
            + "операцию: 200, подтверждение, статус DELIVERED и запись истории сохранены, записи DELIVERY_CONFIRMED нет, "
            + "health — деградация аудита (откат при сбое последнего шага PostgreSQL — INT-219)")
    void deliverySurvivesAuditFailure() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        UUID deliveryId = UUID.randomUUID();
        long failuresBefore = failures("audit");
        doThrow(new InjectedFailure("аудит доставки")).when(auditEvents)
                .save(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "DELIVERY_CONFIRMED".equals(e.getType()) && org.id().equals(e.getOrganizationId())));

        JsonNode delivered = body(postJson(master(org, requestId), deliveryUrl(requestId),
                deliveryBody(deliveryId, DEFAULT_SEAL, true)).andExpect(status().isOk()));

        assertThat(delivered.get("eventId").asText()).isEqualTo(deliveryId.toString());
        assertThat(dbStatus(requestId)).isEqualTo("DELIVERED");
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ? and event_id = ?",
                requestId, deliveryId)).isEqualTo(1);
        assertThat(historyCount(requestId, "DELIVERED")).isEqualTo(1);
        assertThat(audits(org, "DELIVERY_CONFIRMED")).isZero();
        assertAuxiliaryDegraded("audit", failuresBefore + 1);
    }
    // ================================================================== идемпотентность событий рейса

    @Test
    @DisplayName("INT-221 / UC-16, FR-18 — повтор LOADED с тем же eventId тем же караван-мастером: тот же ответ, одна "
            + "строка trip_field_event, статус READY, один аудит TRIP_LOADED")
    void repeatedLoadedHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        UUID loadedId = UUID.randomUUID();
        Map<String, Object> loaded = eventBody(loadedId, "LOADED", now().minusMinutes(1), Map.of());

        JsonNode first = sendEvent(master, requestId, loaded);
        JsonNode repeated = sendEvent(master, requestId, loaded);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(count("select count(*) from trip_field_event where event_id = ?", loadedId)).isEqualTo(1);
        assertThat(eventKinds(requestId)).containsExactly("LOADED");
        assertThat(dbStatus(requestId)).isEqualTo("READY");
        assertThat(audits(org, "TRIP_LOADED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-222 / UC-16, FR-18, FR-2, FR-3 — повтор DEPARTED с тем же eventId: тот же ответ, одно событие, "
            + "один переход READY → EN_ROUTE в истории и в аудите, один аудит TRIP_DEPARTED")
    void repeatedDepartedHasSingleTransition() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();
        sendEvent(master, requestId, eventBody(UUID.randomUUID(), "LOADED", at.minusMinutes(2), Map.of()));
        Map<String, Object> departed = eventBody(UUID.randomUUID(), "DEPARTED", at.minusMinutes(1), Map.of());

        JsonNode first = sendEvent(master, requestId, departed);
        JsonNode repeated = sendEvent(master, requestId, departed);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE");
        assertThat(statusAudits(org, "EN_ROUTE")).isEqualTo(1);
        assertThat(audits(org, "TRIP_DEPARTED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-223 / UC-17, FR-18 — повтор CHECKPOINT с тем же eventId: тот же ответ, одна отметка точки Nipton; "
            + "следующей точкой маршрута остаётся вторая (Novac)")
    void repeatedCheckpointDoesNotAdvanceRoute() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID checkpointId = UUID.randomUUID();
        Map<String, Object> checkpoint = eventBody(checkpointId, "CHECKPOINT", now(), Map.of("position", 1));

        JsonNode first = sendEvent(master, requestId, checkpoint);
        JsonNode repeated = sendEvent(master, requestId, checkpoint);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(first.get("point").get("code").asText()).isEqualTo("NIPTON");
        assertThat(eventCount(requestId, "CHECKPOINT")).isEqualTo(1);
        assertThat(audits(org, "TRIP_CHECKPOINT")).isEqualTo(1);

        JsonNode next = sendEvent(master, requestId,
                eventBody(UUID.randomUUID(), "CHECKPOINT", now(), Map.of("position", 2)));
        assertThat(next.get("point").get("position").asInt()).isEqualTo(2);
        assertThat(next.get("point").get("code").asText()).isEqualTo("NOVAC");
        assertThat(eventCount(requestId, "CHECKPOINT")).isEqualTo(2);
    }

    @Test
    @DisplayName("INT-224 / UC-18, FR-18 — повтор GATE с тем же eventId: тот же ответ, одна отметка КПП; новое событие "
            + "по тому же КПП с другим eventId — 409")
    void repeatedGateHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        Map<String, Object> gate = gateBody(UUID.randomUUID(), now());

        JsonNode first = sendEvent(master, requestId, gate);
        JsonNode repeated = sendEvent(master, requestId, gate);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(first.get("gate").get("code").asText()).isEqualTo(ROUTE_GATE);
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
        assertThat(audits(org, "TRIP_GATE")).isEqualTo(1);

        postJson(master, eventsUrl(requestId), gateBody(UUID.randomUUID(), now()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Прохождение этого КПП уже отмечено"));
        assertThat(eventCount(requestId, "GATE")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-225 / UC-19, FR-19, FR-20 — повтор инцидента высокой тяжести с тем же eventId: тот же ответ, одна "
            + "карточка, одно уведомление диспетчеру, один переход EN_ROUTE → DELAYED, один аудит")
    void repeatedIncidentHasSingleDelay() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        UUID incidentId = UUID.randomUUID();
        Map<String, Object> incident = incidentBody(incidentId, "HIGH", now());

        JsonNode first = sendEvent(master, requestId, incident);
        JsonNode repeated = sendEvent(master, requestId, incident);

        assertSameResponse(first, repeated, "occurredAt");
        assertThat(eventCount(requestId, "INCIDENT")).isEqualTo(1);
        assertThat(statusOf(org, requestId)).isEqualTo("DELAYED");
        assertThat(historyCount(requestId, "DELAYED")).isEqualTo(1);
        assertThat(audits(org, "TRIP_INCIDENT")).isEqualTo(1);
        assertThat(statusAudits(org, "DELAYED")).isEqualTo(1);
        JsonNode notices = body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()));
        assertThat(notices).hasSize(1);
        assertThat(notices.get(0).get("eventId").asText()).isEqualTo(incidentId.toString());
    }

    @Test
    @DisplayName("INT-226 / UC-16, UC-14, FR-18 — дубликат этапа после смены статуса рейса (EN_ROUTE, затем DELIVERED) "
            + "возвращает прежний результат до повторной проверки порядка этапов и статуса, а не 409")
    void duplicateAfterStatusChangeReturnsPreviousResult() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();
        Map<String, Object> loaded = eventBody(UUID.randomUUID(), "LOADED", at.minusMinutes(2), Map.of());
        Map<String, Object> departed = eventBody(UUID.randomUUID(), "DEPARTED", at.minusMinutes(1), Map.of());
        JsonNode loadedFirst = sendEvent(master, requestId, loaded);
        JsonNode departedFirst = sendEvent(master, requestId, departed);

        // LOADED допустим только в READY, но дубликат распознаётся раньше проверки статуса.
        assertSameResponse(loadedFirst, sendEvent(master, requestId, loaded), "occurredAt");
        deliver(org, requestId, DEFAULT_SEAL);
        assertSameResponse(loadedFirst, sendEvent(master, requestId, loaded), "occurredAt");
        assertSameResponse(departedFirst, sendEvent(master, requestId, departed), "occurredAt");

        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(historyCount(requestId, "EN_ROUTE")).isEqualTo(1);
        assertThat(historyCount(requestId, "DELIVERED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-227 / UC-19, FR-19 — тот же eventId другим автором (охранник повторяет идентификатор инцидента "
            + "караван-мастера): 409, сохранено только первое событие с первым автором")
    void sameEventIdFromAnotherAuthorConflicts() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        UUID incidentId = UUID.randomUUID();
        sendEvent(master(org, requestId), requestId, incidentBody(incidentId, "LOW", now()));

        postJson(org.as("GUARD"), eventsUrl(requestId), incidentBody(incidentId, "LOW", now()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(EVENT_ID_TAKEN));

        assertThat(count("select count(*) from trip_field_event where event_id = ?", incidentId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select actor_id from trip_field_event where event_id = ?", UUID.class,
                incidentId)).isEqualTo(org.userId("CARAVAN_MASTER"));
        assertThat(audits(org, "TRIP_INCIDENT")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-228 / UC-16, FR-18 — тот же eventId с другим типом события (DEPARTED с идентификатором LOADED): 409, "
            + "выход не зарегистрирован, рейс остаётся READY")
    void sameEventIdWithAnotherKindConflicts() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        UUID loadedId = UUID.randomUUID();
        sendEvent(master, requestId, eventBody(loadedId, "LOADED", now().minusMinutes(2), Map.of()));

        postJson(master, eventsUrl(requestId), eventBody(loadedId, "DEPARTED", now().minusMinutes(1), Map.of()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(EVENT_ID_TAKEN));

        assertThat(eventKinds(requestId)).containsExactly("LOADED");
        assertThat(dbStatus(requestId)).isEqualTo("READY");
        assertThat(historyCount(requestId, "EN_ROUTE")).isZero();
        assertThat(audits(org, "TRIP_DEPARTED")).isZero();
    }

    @Test
    @DisplayName("INT-229 / UC-16, FR-18, FR-24 — eventId, уже принятый в рейсе другой организации: 409, событие не "
            + "привязано ко второму рейсу, первое событие не изменено")
    void sameEventIdInAnotherTripConflicts() throws Exception {
        TestOrg first = newOrganization();
        UUID firstRequest = readyRequest(first);
        TestOrg second = newOrganization();
        UUID secondRequest = readyRequest(second);
        UUID eventId = UUID.randomUUID();
        sendEvent(master(first, firstRequest), firstRequest, eventBody(eventId, "LOADED", now().minusMinutes(1), Map.of()));

        postJson(master(second, secondRequest), eventsUrl(secondRequest),
                eventBody(eventId, "LOADED", now().minusMinutes(1), Map.of()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(EVENT_ID_TAKEN));

        assertThat(jdbc.queryForObject("select request_id from trip_field_event where event_id = ?", UUID.class, eventId))
                .isEqualTo(firstRequest);
        assertThat(eventKinds(secondRequest)).isEmpty();
        assertThat(audits(second, "TRIP_LOADED")).isZero();
        assertThat(dbStatus(secondRequest)).isEqualTo("READY");
    }

    @Test
    @DisplayName("INT-230 / UC-16, UC-17, UC-18, UC-19, FR-18, FR-19 — повтор всего накопленного пакета (LOADED, DEPARTED, "
            + "CHECKPOINT, GATE, INCIDENT) в том же порядке после разрыва связи: те же ответы, по одному эффекту на идентификатор")
    void replayedBatchHasSingleEffectPerEvent() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        List<Map<String, Object>> batch = tripBatch(now());

        List<JsonNode> firstPass = new ArrayList<>();
        for (Map<String, Object> event : batch) {
            firstPass.add(sendEvent(master, requestId, event));
        }
        // Разрыв соединения: клиент не получил подтверждений и передаёт весь пакет повторно.
        for (int i = 0; i < batch.size(); i++) {
            assertSameResponse(firstPass.get(i), sendEvent(master, requestId, batch.get(i)), "occurredAt");
        }

        assertBatchApplied(org, requestId);
    }

    @Test
    @DisplayName("INT-231 / UC-16, UC-17, UC-18, UC-19, FR-18 — разрыв после частичной передачи пакета: повтор пакета целиком "
            + "возвращает прежние ответы для уже принятых событий и регистрирует только недостающие")
    void partiallyDeliveredBatchIsCompletedOnReplay() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        List<Map<String, Object>> batch = tripBatch(now());

        List<JsonNode> accepted = new ArrayList<>();
        for (Map<String, Object> event : batch.subList(0, 3)) {
            accepted.add(sendEvent(master, requestId, event));
        }
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED", "CHECKPOINT");

        for (int i = 0; i < batch.size(); i++) {
            JsonNode response = sendEvent(master, requestId, batch.get(i));
            assertThat(response.get("eventId").asText()).isEqualTo(batch.get(i).get("eventId"));
            if (i < accepted.size()) {
                assertSameResponse(accepted.get(i), response, "occurredAt");
            }
        }

        assertBatchApplied(org, requestId);
    }

    // ================================================================== идемпотентность подтверждения доставки

    @Test
    @DisplayName("INT-232 / UC-14, FR-15 — повтор подтверждения доставки с тем же eventId тем же мастером: тот же ответ, "
            + "одна запись delivery_confirmation, один переход в DELIVERED, один аудит")
    void repeatedDeliveryHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        UUID deliveryId = UUID.randomUUID();
        Map<String, Object> delivery = deliveryBody(deliveryId, DEFAULT_SEAL, true);

        JsonNode first = body(postJson(master(org, requestId), deliveryUrl(requestId), delivery)
                .andExpect(status().isOk()));
        JsonNode repeated = body(postJson(master(org, requestId), deliveryUrl(requestId), delivery)
                .andExpect(status().isOk()));

        assertSameResponse(first, repeated, "deliveredAt");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select event_id from delivery_confirmation where request_id = ?", UUID.class,
                requestId)).isEqualTo(deliveryId);
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(historyCount(requestId, "DELIVERED")).isEqualTo(1);
        assertThat(audits(org, "DELIVERY_CONFIRMED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-233 / UC-14, FR-15 — повторная доставка с другим eventId: 409, сохранено первое подтверждение, "
            + "переход в DELIVERED один")
    void deliveryWithAnotherEventIdConflicts() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        UUID deliveryId = UUID.randomUUID();
        postJson(master(org, requestId), deliveryUrl(requestId), deliveryBody(deliveryId, DEFAULT_SEAL, true))
                .andExpect(status().isOk());

        postJson(master(org, requestId), deliveryUrl(requestId), deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Для рейса уже зарегистрирована доставка"));

        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select event_id from delivery_confirmation where request_id = ?", UUID.class,
                requestId)).isEqualTo(deliveryId);
        assertThat(historyCount(requestId, "DELIVERED")).isEqualTo(1);
        assertThat(audits(org, "DELIVERY_CONFIRMED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-234 / UC-14, UC-15, FR-15, FR-16 — повтор подтверждения доставки после приёмки и закрытия рейса "
            + "возвращает прежний результат; статус CLOSED и история не меняются")
    void repeatedDeliveryAfterCloseReturnsPreviousResult() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        Map<String, Object> delivery = deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true);
        JsonNode first = body(postJson(master(org, requestId), deliveryUrl(requestId), delivery)
                .andExpect(status().isOk()));
        receive(org, requestId, DEFAULT_SEAL);
        closeTrip(org, requestId);

        JsonNode repeated = body(postJson(master(org, requestId), deliveryUrl(requestId), delivery)
                .andExpect(status().isOk()));

        assertSameResponse(first, repeated, "deliveredAt");
        assertThat(dbStatus(requestId)).isEqualTo("CLOSED");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELIVERED", "CLOSED");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isEqualTo(1);
        assertThat(audits(org, "DELIVERY_CONFIRMED")).isEqualTo(1);
    }

    // ================================================================== параллельная передача

    @Test
    @DisplayName("INT-235 / UC-16, FR-18 — параллельная отправка одинакового DEPARTED из двух потоков (две сессии одного "
            + "мастера): оба ответа 200 и совпадают, одно событие, один переход в EN_ROUTE, один аудит")
    void concurrentDuplicateDepartureHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        assertThat(master(org, requestId)).as("рейс ведёт караван-мастер организации").isSameAs(org.as("CARAVAN_MASTER"));
        OffsetDateTime at = now();
        sendEvent(master(org, requestId), requestId, eventBody(UUID.randomUUID(), "LOADED", at.minusMinutes(2), Map.of()));
        UUID departedId = UUID.randomUUID();
        Map<String, Object> departed = eventBody(departedId, "DEPARTED", at.minusMinutes(1), Map.of());
        MockHttpSession first = login(org.login("CARAVAN_MASTER"), PASSWORD);
        MockHttpSession second = login(org.login("CARAVAN_MASTER"), PASSWORD);

        List<MvcResult> results = concurrently(List.of(
                () -> postJson(first, eventsUrl(requestId), departed).andReturn(),
                () -> postJson(second, eventsUrl(requestId), departed).andReturn()));

        assertThat(results).allSatisfy(result -> assertThat(result.getResponse().getStatus()).isEqualTo(200));
        assertSameResponse(body(results.get(0)), body(results.get(1)), "occurredAt");
        assertThat(count("select count(*) from trip_field_event where event_id = ?", departedId)).isEqualTo(1);
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(historyCount(requestId, "EN_ROUTE")).isEqualTo(1);
        assertThat(audits(org, "TRIP_DEPARTED")).isEqualTo(1);
        assertThat(statusAudits(org, "EN_ROUTE")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-236 / UC-14, FR-15 — параллельная отправка одинакового подтверждения доставки из двух потоков: оба "
            + "ответа 200 и совпадают, одна запись delivery_confirmation, один переход в DELIVERED")
    void concurrentDuplicateDeliveryHasSingleEffect() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        assertThat(master(org, requestId)).as("рейс ведёт караван-мастер организации").isSameAs(org.as("CARAVAN_MASTER"));
        depart(org, requestId);
        UUID deliveryId = UUID.randomUUID();
        Map<String, Object> delivery = deliveryBody(deliveryId, DEFAULT_SEAL, true);
        MockHttpSession first = login(org.login("CARAVAN_MASTER"), PASSWORD);
        MockHttpSession second = login(org.login("CARAVAN_MASTER"), PASSWORD);

        List<MvcResult> results = concurrently(List.of(
                () -> postJson(first, deliveryUrl(requestId), delivery).andReturn(),
                () -> postJson(second, deliveryUrl(requestId), delivery).andReturn()));

        assertThat(results).allSatisfy(result -> assertThat(result.getResponse().getStatus()).isEqualTo(200));
        assertSameResponse(body(results.get(0)), body(results.get(1)), "deliveredAt");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select event_id from delivery_confirmation where request_id = ?", UUID.class,
                requestId)).isEqualTo(deliveryId);
        assertThat(dbStatus(requestId)).isEqualTo("DELIVERED");
        assertThat(historyCount(requestId, "DELIVERED")).isEqualTo(1);
        assertThat(audits(org, "DELIVERY_CONFIRMED")).isEqualTo(1);
    }

    // ================================================================== откат: смена маршрута

    @Test
    @DisplayName("INT-237 / UC-5, UC-6, UC-7, FR-1, FR-5, RL-1, RL-4 — смена маршрута на ручной: отказ сразу после записи "
            + "заявки (saveAndFlush, последний шаг PostgreSQL) не сохраняет новый маршрут и участки, у заявки прежние "
            + "маршрут, время выхода, ETA и риск; повтор при отказе MongoDB (аудит и снимок риска) меняет маршрут без "
            + "записи REQUEST_ROUTE_CHANGED и нового снимка, health — деградация audit и riskSnapshots")
    void routeChangeRollsBackOnRequestWriteFailureAndSurvivesMongoFailure() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        String routeName = unique("Новый маршрут");
        Map<String, Object> selection = Map.of("routeName", routeName, "departureTime", "09:30",
                "segments", List.of(
                        Map.of("fromCode", "PRIMM", "toCode", "NIPTON", "distanceKm", 60.0),
                        Map.of("fromCode", "NIPTON", "toCode", "NOVAC", "distanceKm", 70.0)));
        String select = """
                select route_id, departure_time, eta_hours, risk_score, risk_status
                from caravan_request where id = ?""";
        Map<String, Object> before = jdbc.queryForMap(select, requestId);
        assertThat(before.get("route_id")).isEqualTo(TEMPLATE_PRIMM_NOVAC);
        long snapshotsBefore = riskSnapshots(requestId);
        doThrow(new InjectedFailure("после записи заявки и снимка риска")).when(requestAudit)
                .record(eq("REQUEST_ROUTE_CHANGED"), any(), any(), anyMap());

        expectInjectedFailure(() -> putJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/route", selection));

        assertThat(jdbc.queryForMap(select, requestId)).isEqualTo(before);
        assertThat(count("select count(*) from route where organization_id = ?", org.id())).isZero();
        assertThat(count("select count(*) from route_segment s join route r on r.id = s.route_id where r.name = ?",
                routeName)).isZero();
        assertThat(audits(org, "REQUEST_ROUTE_CHANGED")).isZero();
        assertThat(riskSnapshots(requestId)).isEqualTo(snapshotsBefore);

        reset(requestAudit);
        long auditFailuresBefore = failures("audit");
        long snapshotFailuresBefore = failures("riskSnapshots");
        doThrow(new InjectedFailure("аудит смены маршрута")).when(auditEvents)
                .save(ArgumentMatchers.<AuditEvent>argThat(e -> e != null
                        && "REQUEST_ROUTE_CHANGED".equals(e.getType()) && org.id().equals(e.getOrganizationId())));
        doThrow(new InjectedFailure("снимок риска")).when(riskAssessments)
                .save(ArgumentMatchers.<RiskAssessment>argThat(a -> a != null && requestId.equals(a.getRequestId())));

        JsonNode updated = body(putJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/route", selection)
                .andExpect(status().isOk()));

        assertThat(updated.get("routeName").asText()).isEqualTo(routeName);
        assertThat(updated.get("departureTime").asText()).startsWith("09:30");
        assertThat(jdbc.queryForObject("select r.name from caravan_request c join route r on r.id = c.route_id "
                + "where c.id = ?", String.class, requestId)).isEqualTo(routeName);
        assertThat(count("select count(*) from route_segment s join route r on r.id = s.route_id where r.name = ?",
                routeName)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select risk_status from caravan_request where id = ?", String.class, requestId))
                .isEqualTo("OK");
        assertThat(audits(org, "REQUEST_ROUTE_CHANGED")).isZero();
        assertThat(riskSnapshots(requestId)).isEqualTo(snapshotsBefore);
        assertAuxiliaryDegraded("audit", auditFailuresBefore + 1);
        assertAuxiliaryDegraded("riskSnapshots", snapshotFailuresBefore + 1);
    }
    // ------------------------------------------------------------------ помощники

    private static String statusUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/status";
    }

    private static String eventsUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/events";
    }

    private static String deliveryUrl(UUID requestId) {
        return "/api/requests/" + requestId + "/delivery";
    }

    private static Map<String, Object> gateBody(UUID eventId, OffsetDateTime at) {
        return eventBody(eventId, "GATE", at, Map.of("gate", Map.of("code", ROUTE_GATE)));
    }

    private static Map<String, Object> incidentBody(UUID eventId, String severity, OffsetDateTime at) {
        return eventBody(eventId, "INCIDENT", at, Map.of("incident", Map.of("type", "ATTACK", "severity", severity,
                "description", "Налёт рейдеров у Nipton", "participants", List.of())));
    }

    /** Пакет полевых событий одного рейса в порядке накопления на клиенте; INCIDENT средней тяжести не меняет статус. */
    private static List<Map<String, Object>> tripBatch(OffsetDateTime at) {
        return List.of(
                eventBody(UUID.randomUUID(), "LOADED", at.minusMinutes(4), Map.of()),
                eventBody(UUID.randomUUID(), "DEPARTED", at.minusMinutes(3), Map.of()),
                eventBody(UUID.randomUUID(), "CHECKPOINT", at.minusMinutes(2), Map.of("position", 1)),
                gateBody(UUID.randomUUID(), at.minusMinutes(1)),
                incidentBody(UUID.randomUUID(), "MEDIUM", at));
    }

    private void assertBatchApplied(TestOrg org, UUID requestId) throws Exception {
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED", "CHECKPOINT", "GATE", "INCIDENT");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE");
        assertThat(statusAudits(org, "EN_ROUTE")).isEqualTo(1);
        for (String type : List.of("TRIP_LOADED", "TRIP_DEPARTED", "TRIP_CHECKPOINT", "TRIP_GATE", "TRIP_INCIDENT")) {
            assertThat(audits(org, type)).as("аудит %s", type).isEqualTo(1);
        }
    }

    private void assertDeliveryNotRegistered(TestOrg org, UUID requestId) throws Exception {
        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();
        assertThat(historyCount(requestId, "DELIVERED")).isZero();
        assertThat(preparation(org, requestId).get("delivery").isNull()).isTrue();
    }

    private JsonNode sendEvent(MockHttpSession session, UUID requestId, Map<String, Object> event) throws Exception {
        return body(postJson(session, eventsUrl(requestId), event).andExpect(status().isOk()));
    }

    /**
     * Ответ на повтор совпадает с первым: все поля равны, а время (timeField) — тот же момент
     * (повтор читается из PostgreSQL, где смещение может быть нормализовано).
     */
    private static void assertSameResponse(JsonNode first, JsonNode repeated, String timeField) {
        assertThat(OffsetDateTime.parse(repeated.get(timeField).asText()).toInstant())
                .isEqualTo(OffsetDateTime.parse(first.get(timeField).asText()).toInstant());
        ObjectNode expected = first.deepCopy();
        ObjectNode actual = repeated.deepCopy();
        expected.remove(timeField);
        actual.remove(timeField);
        assertThat(actual).isEqualTo(expected);
    }

    /**
     * Ожидает отказ, внедрённый заглушкой: MockMvc пробрасывает необработанное исключение (ServletException с причиной
     * InjectedFailure); если бы его перевели в ответ, он должен быть 5xx.
     */
    private void expectInjectedFailure(Call call) {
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

    /** Запускает вызовы одновременно (общий старт по CountDownLatch) и возвращает результаты в исходном порядке. */
    private static List<MvcResult> concurrently(List<Callable<MvcResult>> calls) throws Exception {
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

    /** Ответ /api/health: доступен без сессии. */
    private JsonNode health() throws Exception {
        return body(getJson(null, "/api/health").andExpect(status().isOk()));
    }

    /** Накопленное число отказов записи в MongoDB по разделу health (audit или riskSnapshots). */
    private long failures(String section) throws Exception {
        return health().get(section).get("failures").asLong();
    }

    /** Отказ записи учтён: раздел и общий статус health — degraded, счётчик равен ожидаемому, время отказа заполнено. */
    private void assertAuxiliaryDegraded(String section, long expectedFailures) throws Exception {
        JsonNode health = health();
        assertThat(health.get("postgres").asText()).isEqualTo("up");
        assertThat(health.get("status").asText()).isEqualTo("degraded");
        assertThat(health.get(section).get("status").asText()).isEqualTo("degraded");
        assertThat(health.get(section).get("failures").asLong()).isEqualTo(expectedFailures);
        assertThat(health.get(section).get("lastFailureAt").isNull()).isFalse();
        assertThat(health.get(section).get("lastError").asText()).isEqualTo("InjectedFailure");
    }

    private long riskSnapshots(UUID requestId) {
        return mongo.count(Query.query(Criteria.where("requestId").is(requestId)), RiskAssessment.class);
    }

    private long organizationAudits(String name) {
        return mongo.count(Query.query(Criteria.where("type").is("ORGANIZATION_CREATED")
                .and("details.organizationName").is(name)), AuditEvent.class);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private String dbStatus(UUID requestId) {
        return jdbc.queryForObject("select status from caravan_request where id = ?", String.class, requestId);
    }

    private List<String> historyStatuses(UUID requestId) {
        return jdbc.queryForList("select to_status from request_status_history where request_id = ? order by occurred_at",
                String.class, requestId);
    }

    private int historyCount(UUID requestId, String toStatus) {
        return count("select count(*) from request_status_history where request_id = ? and to_status = ?",
                requestId, toStatus);
    }

    private List<String> eventKinds(UUID requestId) {
        return jdbc.queryForList("select kind from trip_field_event where request_id = ? order by sequence_no",
                String.class, requestId);
    }

    private int eventCount(UUID requestId, String kind) {
        return count("select count(*) from trip_field_event where request_id = ? and kind = ?", requestId, kind);
    }

    private List<String> crew(UUID requestId) {
        return jdbc.queryForList("""
                select role || ':' || cast(user_id as text) || ':' || cast(extra_guard as text)
                from trip_crew_member where request_id = ? order by 1""", String.class, requestId);
    }

    private List<String> manifestItems(UUID requestId) {
        return jdbc.queryForList("""
                select cast(position as text) || ':' || name || ':' || cast(quantity as text) || ':' || seal_code
                from cargo_manifest_item where request_id = ? order by position""", String.class, requestId);
    }

    private List<String> reservations(UUID requestId) {
        return jdbc.queryForList("""
                select kind || ':' || cast(quantity as text) from trip_supply_reservation
                where request_id = ? order by kind""", String.class, requestId);
    }

    private List<String> stock(TestOrg org) {
        return jdbc.queryForList("""
                select kind || ':' || cast(quantity as text) from supply_stock
                where organization_id = ? order by kind""", String.class, org.id());
    }

    private long audits(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }

    /** Записи аудита REQUEST_STATUS_CHANGED организации с целевым статусом to. */
    private long statusAudits(TestOrg org, String to) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id())
                .and("type").is("REQUEST_STATUS_CHANGED").and("details.to").is(to)), AuditEvent.class);
    }
}

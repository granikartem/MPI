package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Основа рейсовых интеграционных тестов: проводит заявку по бизнес-циклу только через REST
 * (UC-2, UC-9…UC-15): команда → манифест → припасы → READY → загрузка и выход (EN_ROUTE) → доставка (DELIVERED)
 * → приёмка → закрытие (CLOSED). Каждый шаг проверяет ответ 2xx; прямых вставок в БД нет.
 */
public abstract class TripIntegrationTestBase extends IntegrationTestBase {

    /** Номер пломбы по умолчанию для манифеста, доставки и приёмки. */
    protected static final String DEFAULT_SEAL = "SEAL-001";
    /** Координаты Primm — место загрузки и выхода. */
    protected static final double PRIMM_LAT = 35.6100;
    protected static final double PRIMM_LON = -115.3900;
    /** Координаты Novac — место доставки. */
    protected static final double NOVAC_LAT = 35.9700;
    protected static final double NOVAC_LON = -115.0700;

    /** Караван-мастер, назначенный на рейс помощником, если это не мастер из TestOrg (тот был занят). */
    private final Map<UUID, MockHttpSession> assignedMasters = new HashMap<>();

    // ------------------------------------------------------------------ время и тела запросов

    /** Текущее время с точностью до миллисекунд в UTC (не фиксированная дата). */
    protected static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    }

    /** Тело события рейса (TripOperations.EventInput) с новым eventId в Primm. */
    protected static Map<String, Object> eventBody(String kind, OffsetDateTime occurredAt) {
        return eventBody(UUID.randomUUID(), kind, occurredAt, Map.of());
    }

    /**
     * Тело события рейса: eventId, kind, occurredAt (ISO с offset), latitude/longitude Primm;
     * extra дописывает/переопределяет поля (position, note, gate, incident, latitude, longitude ...).
     */
    protected static Map<String, Object> eventBody(UUID eventId, String kind, OffsetDateTime occurredAt,
                                                   Map<String, Object> extra) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", eventId.toString());
        body.put("kind", kind);
        body.put("occurredAt", occurredAt.toString());
        body.put("latitude", PRIMM_LAT);
        body.put("longitude", PRIMM_LON);
        body.putAll(extra);
        return body;
    }

    /** Тело подтверждения доставки (TripPreparation.DeliveryInput): пломба цела, Novac, сейчас. */
    protected static Map<String, Object> deliveryBody(UUID eventId, String sealCode, boolean sealIntact) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", eventId.toString());
        body.put("sealCode", sealCode);
        body.put("sealIntact", sealIntact);
        body.put("recipient", "Склад Novac");
        body.put("note", "");
        body.put("deliveredAt", now().toString());
        body.put("latitude", NOVAC_LAT);
        body.put("longitude", NOVAC_LON);
        return body;
    }

    /** Тело приёмки (TripOperations.ReceptionInput). */
    protected static Map<String, Object> receptionBody(List<Integer> quantities, boolean sealIntact, String sealCode,
                                                       String note) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("quantities", quantities);
        body.put("sealIntact", sealIntact);
        body.put("sealCode", sealCode);
        body.put("note", note);
        body.put("noReceivingWarehouseKeeper", false);
        return body;
    }

    protected ResultActions putJson(MockHttpSession session, String url, Object payload) throws Exception {
        var request = put(url).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload));
        return mvc.perform(session == null ? request : request.session(session));
    }

    // ------------------------------------------------------------------ чтение состояния через REST

    /** Текущий статус заявки (GET /api/requests/{id}/status под диспетчером). */
    protected String statusOf(TestOrg org, UUID requestId) throws Exception {
        return body(getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/status")
                .andExpect(status().isOk())).get("status").asText();
    }

    /** Обзор подготовки (GET /api/requests/{id}/preparation под диспетчером). */
    protected JsonNode preparation(TestOrg org, UUID requestId) throws Exception {
        return body(getJson(org.as("DISPATCHER"), "/api/requests/" + requestId + "/preparation")
                .andExpect(status().isOk()));
    }

    /** Сессия караван-мастера, назначенного на рейс помощником (по умолчанию — мастер TestOrg). */
    protected MockHttpSession master(TestOrg org, UUID requestId) {
        return assignedMasters.getOrDefault(requestId, org.as("CARAVAN_MASTER"));
    }

    // ------------------------------------------------------------------ шаги бизнес-цикла

    /**
     * UC-9: назначает команду (PUT /team под диспетчером): караван-мастер, ведущий охранник и доп. охрана до
     * minimumGuards рекомендации, медик — если его требует рекомендация или он в missingRoles. Свободные сотрудники
     * берутся из GET /staff; недостающие (или занятые на другом рейсе) создаются через POST /api/users под
     * суперпользователем. Возвращает ответ Team; проверяет, что missingRoles пуст.
     */
    protected JsonNode prepareTeam(TestOrg org, UUID requestId) throws Exception {
        String base = "/api/requests/" + requestId;
        JsonNode overview = preparation(org, requestId);
        JsonNode recommendation = overview.path("recommendation");
        boolean hasAdvice = !recommendation.isNull() && !recommendation.isMissingNode();
        int guardsNeeded = Math.max(1, hasAdvice ? recommendation.get("minimumGuards").asInt() : 1);
        Set<String> missing = new HashSet<>();
        overview.get("team").get("missingRoles").forEach(role -> missing.add(role.asText()));
        boolean medicNeeded = missing.contains("MEDIC") || (hasAdvice && recommendation.get("requiresMedic").asBoolean());

        JsonNode staff = body(getJson(org.as("DISPATCHER"), base + "/staff").andExpect(status().isOk()));
        Map<String, List<UUID>> free = new HashMap<>();
        for (JsonNode member : staff) {
            if (member.get("active").asBoolean() && (member.path("busyRequestId").isNull() || member.path("busyRequestId").isMissingNode())) {
                free.computeIfAbsent(member.get("role").asText(), r -> new ArrayList<>())
                        .add(UUID.fromString(member.get("id").asText()));
            }
        }

        List<Map<String, Object>> team = new ArrayList<>();
        UUID masterId = pick(free, "CARAVAN_MASTER", org.userId("CARAVAN_MASTER"));
        if (masterId == null) {
            String login = unique("mast");
            masterId = createStaff(org, "CARAVAN_MASTER", login);
            assignedMasters.put(requestId, login(login, PASSWORD));
        }
        team.add(assignment("CARAVAN_MASTER", masterId, false));
        for (int i = 0; i < guardsNeeded; i++) {
            UUID guard = pick(free, "GUARD", i == 0 ? org.userId("GUARD") : null);
            if (guard == null) {
                guard = createStaff(org, "GUARD", unique("guar"));
            }
            team.add(assignment("GUARD", guard, i > 0));
        }
        if (medicNeeded) {
            UUID medic = pick(free, "MEDIC", org.userId("MEDIC"));
            if (medic == null) {
                medic = createStaff(org, "MEDIC", unique("medi"));
            }
            team.add(assignment("MEDIC", medic, false));
        }

        JsonNode saved = body(putJson(org.as("DISPATCHER"), base + "/team", team).andExpect(status().isOk()));
        assertThat(saved.get("missingRoles")).as("после назначения команды не должно остаться ролей").isEmpty();
        assertThat(saved.get("crew")).hasSize(team.size());
        return saved;
    }

    /** UC-11: груз-манифест из двух позиций с пломбой sealCode (PUT /manifest под кладовщиком). */
    protected JsonNode prepareManifest(TestOrg org, UUID requestId, String sealCode) throws Exception {
        Map<String, Object> manifest = Map.of("note", "Манифест интеграционного теста", "items", List.of(
                Map.of("name", "Ящики с консервами", "quantity", 10, "unit", "шт", "packaging", "ящик", "sealCode", sealCode),
                Map.of("name", "Канистры с водой", "quantity", 5, "unit", "шт", "packaging", "канистра", "sealCode", sealCode)));
        JsonNode saved = body(putJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + requestId + "/manifest", manifest)
                .andExpect(status().isOk()));
        assertThat(saved.get("items")).hasSize(2);
        return saved;
    }

    /**
     * Припасы, FR-8: приём на склад (POST /supplies/receipts) и резерв (PUT /supplies) под кладовщиком:
     * вода, еда, боеприпасы и медприпасы — по 50 на склад, по 10 в резерв.
     */
    protected JsonNode prepareSupplies(TestOrg org, UUID requestId) throws Exception {
        String base = "/api/requests/" + requestId;
        List<String> kinds = List.of("WATER", "FOOD", "AMMUNITION", "MEDICAL");
        for (String kind : kinds) {
            postJson(org.as("WAREHOUSE_KEEPER"), base + "/supplies/receipts", Map.of("kind", kind, "quantity", 50))
                    .andExpect(status().isOk());
        }
        List<Map<String, Object>> reserve = kinds.stream()
                .map(kind -> Map.<String, Object>of("kind", kind, "quantity", 10)).toList();
        return body(putJson(org.as("WAREHOUSE_KEEPER"), base + "/supplies", reserve).andExpect(status().isOk()));
    }

    /** Смена статуса через POST /status; проверяет 200 и целевой статус в ответе. */
    protected JsonNode changeStatus(MockHttpSession session, UUID requestId, String target, String reason)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetStatus", target);
        payload.put("reason", reason);
        JsonNode updated = body(postJson(session, "/api/requests/" + requestId + "/status", payload)
                .andExpect(status().isOk()));
        assertThat(updated.get("status").asText()).isEqualTo(target);
        return updated;
    }

    /** Команда, манифест (DEFAULT_SEAL), припасы и перевод DRAFT → READY диспетчером. */
    protected void makeReady(TestOrg org, UUID requestId) throws Exception {
        makeReady(org, requestId, DEFAULT_SEAL);
    }

    protected void makeReady(TestOrg org, UUID requestId, String sealCode) throws Exception {
        prepareTeam(org, requestId);
        prepareManifest(org, requestId, sealCode);
        prepareSupplies(org, requestId);
        changeStatus(org.as("DISPATCHER"), requestId, "READY", "Рейс укомплектован");
        assertThat(statusOf(org, requestId)).isEqualTo("READY");
    }

    /** Новая заявка «Primm → Novac» (1000 крышек), доведённая до READY. */
    protected UUID readyRequest(TestOrg org) throws Exception {
        UUID requestId = newRequest(org, 1000);
        makeReady(org, requestId);
        return requestId;
    }

    /**
     * UC-14, FR-18: события LOADED (сейчас − 2 мин) и DEPARTED (сейчас − 1 мин) под назначенным мастером;
     * после — статус EN_ROUTE. Возвращает ответ события DEPARTED.
     */
    protected JsonNode depart(TestOrg org, UUID requestId) throws Exception {
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now();
        String url = "/api/requests/" + requestId + "/events";
        postJson(master, url, eventBody("LOADED", at.minusMinutes(2))).andExpect(status().isOk());
        JsonNode departed = body(postJson(master, url, eventBody("DEPARTED", at.minusMinutes(1)))
                .andExpect(status().isOk()));
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        return departed;
    }

    /** UC-14: подтверждение доставки мастером (пломба цела и совпадает) → DELIVERED. Возвращает Delivery. */
    protected JsonNode deliver(TestOrg org, UUID requestId, String sealCode) throws Exception {
        JsonNode delivery = body(postJson(master(org, requestId), "/api/requests/" + requestId + "/delivery",
                deliveryBody(UUID.randomUUID(), sealCode, true)).andExpect(status().isOk()));
        assertThat(delivery.get("sealMatches").asBoolean()).isTrue();
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        return delivery;
    }

    /**
     * UC-15: приёмка кладовщиком с фактическими количествами, равными манифесту, и той же пломбой.
     * Статус остаётся DELIVERED (закрытие — отдельное действие диспетчера, см. {@link #closeTrip}). Возвращает Reception.
     */
    protected JsonNode receive(TestOrg org, UUID requestId, String sealCode) throws Exception {
        JsonNode manifest = preparation(org, requestId).get("manifest");
        List<Integer> quantities = new ArrayList<>();
        manifest.get("items").forEach(item -> quantities.add(item.get("quantity").asInt()));
        JsonNode reception = body(postJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + requestId + "/reception",
                receptionBody(quantities, true, sealCode, "")).andExpect(status().isOk()));
        assertThat(reception.get("matches").asBoolean()).isTrue();
        return reception;
    }

    /** Закрытие рейса диспетчером DELIVERED → CLOSED (возможно только после приёмки). */
    protected void closeTrip(TestOrg org, UUID requestId) throws Exception {
        changeStatus(org.as("DISPATCHER"), requestId, "CLOSED", "Рейс завершён");
        assertThat(statusOf(org, requestId)).isEqualTo("CLOSED");
    }

    /** Полный цикл из DRAFT: READY → EN_ROUTE → DELIVERED → приёмка → CLOSED, пломба DEFAULT_SEAL. */
    protected void completeTrip(TestOrg org, UUID requestId) throws Exception {
        makeReady(org, requestId, DEFAULT_SEAL);
        depart(org, requestId);
        deliver(org, requestId, DEFAULT_SEAL);
        receive(org, requestId, DEFAULT_SEAL);
        closeTrip(org, requestId);
    }

    // ------------------------------------------------------------------ внутреннее

    /** Сотрудник полевой роли в организации TestOrg, созданный суперпользователем; возвращает id. */
    protected UUID createStaff(TestOrg org, String role, String login) throws Exception {
        JsonNode user = body(postJson(superuser(), "/api/users", Map.of("organizationId", org.id(),
                "fullName", role + " " + login, "role", role, "login", login, "initialPassword", PASSWORD))
                .andExpect(status().isCreated()));
        return UUID.fromString(user.get("id").asText());
    }

    private static UUID pick(Map<String, List<UUID>> free, String role, UUID preferred) {
        List<UUID> candidates = free.getOrDefault(role, new ArrayList<>());
        if (preferred != null && candidates.remove(preferred)) {
            return preferred;
        }
        if (preferred != null && role.equals("CARAVAN_MASTER")) {
            return null;
        }
        return candidates.isEmpty() ? null : candidates.remove(0);
    }

    private static Map<String, Object> assignment(String role, UUID userId, boolean extraGuard) {
        return Map.of("role", role, "userId", userId.toString(), "extraGuard", extraGuard);
    }
}

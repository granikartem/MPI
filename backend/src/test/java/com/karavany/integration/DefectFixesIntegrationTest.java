package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Регрессия по backend-дефектам аудита docs/TestPlanAudit.md (docs/DefectFixes.md):
 * <ul>
 *   <li>дефект 3 — доставка с {@code deliveredAt} раньше выхода (события {@code DEPARTED} или ручного перехода
 *       {@code READY → EN_ROUTE}) отклоняется 400 без побочных эффектов; сравнение идёт по мгновению, а не по
 *       локальному времени строки, поэтому разные смещения не мешают корректной доставке;</li>
 *   <li>дефект 1 — ручной переход {@code READY → EN_ROUTE} не создаёт событие {@code DEPARTED}, но после доставки,
 *       приёмки и закрытия финансовый отчёт формируется: сутки берутся из времени перехода в истории статусов.</li>
 * </ul>
 * Коллизии {@code eventId} между {@code trip_field_event} и {@code delivery_confirmation} (дефект 2) и повтор
 * INCIDENT с изменённым телом закрыты тестами INT-270, INT-274…INT-276 в
 * {@link RiskSnapshotIdempotencyIntegrationTest}.
 */
class DefectFixesIntegrationTest extends IntegrationGapsTestBase {

    private static final BigDecimal FEE = new BigDecimal("5000");
    private static final Map<String, BigDecimal> SUPPLY_PRICES = supplyPrices();
    private static final String DELIVERY_TOO_EARLY = "Время доставки не может быть раньше времени выхода рейса";

    // ------------------------------------------------------- дефект 3: deliveredAt раньше выхода

    @Test
    @DisplayName("DEF-03 / UC-14, UC-16, FR-13, FR-15 — доставка с deliveredAt раньше occurredAt события DEPARTED "
            + "отклоняется 400 с понятным сообщением: статус EN_ROUTE, доставки, истории DELIVERED и аудита нет")
    void deliveryEarlierThanDepartedEventIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        JsonNode departed = depart(org, requestId);
        OffsetDateTime departedAt = OffsetDateTime.parse(departed.get("occurredAt").asText());
        MockHttpSession master = master(org, requestId);

        Map<String, Object> delivery = deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true);
        delivery.put("deliveredAt", departedAt.minusSeconds(1).withOffsetSameInstant(ZoneOffset.ofHours(5)).toString());

        JsonNode error = body(postJson(master, deliveryUrl(requestId), delivery)
                .andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).isEqualTo(DELIVERY_TOO_EARLY);
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(dbStatus(requestId)).isEqualTo("EN_ROUTE");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();
        assertThat(historyCount(requestId, "DELIVERED")).isZero();
        assertThat(auditCount(org, "DELIVERY_CONFIRMED")).isZero();
        assertThat(eventKinds(requestId)).containsExactly("LOADED", "DEPARTED");
    }

    @Test
    @DisplayName("DEF-03 / UC-2, UC-14, UC-16 — доставка с deliveredAt раньше времени ручного перехода "
            + "READY → EN_ROUTE (события DEPARTED нет) отклоняется 400 без побочных эффектов")
    void deliveryEarlierThanManualDepartureIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        changeStatus(master, requestId, "EN_ROUTE", "Караван вышел на маршрут");
        OffsetDateTime departedAt = enRouteAt(requestId);
        assertThat(eventKinds(requestId)).isEmpty();

        Map<String, Object> delivery = deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true);
        delivery.put("deliveredAt", departedAt.minusMinutes(5).withOffsetSameInstant(ZoneOffset.ofHours(-7)).toString());

        JsonNode error = body(postJson(master, deliveryUrl(requestId), delivery)
                .andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).isEqualTo(DELIVERY_TOO_EARLY);
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();
        assertThat(historyCount(requestId, "DELIVERED")).isZero();
        assertThat(auditCount(org, "DELIVERY_CONFIRMED")).isZero();
    }

    @Test
    @DisplayName("DEF-03 / UC-14, UC-16, FR-15 — deliveredAt сравнивается с DEPARTED по мгновению: более поздний "
            + "момент в другом часовом поясе (локально «раньше») принимается, рейс переходит в DELIVERED")
    void deliveryComparedByInstantAcrossOffsetsIsAccepted() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now().minusMinutes(10);
        sendEvent(master, requestId, eventBody(UUID.randomUUID(), "LOADED", at.minusMinutes(5), Map.of()));
        sendEvent(master, requestId, eventBody(UUID.randomUUID(), "DEPARTED",
                at.withOffsetSameInstant(ZoneOffset.ofHours(3)), Map.of()));
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");

        Map<String, Object> delivery = deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true);
        // 10:00Z против 13:00+03 (тот же момент выхода): по мгновению доставка позже на 30 секунд,
        // хотя локальное время строки (10:00) выглядит раньше локального времени выхода (13:00).
        delivery.put("deliveredAt", at.plusSeconds(30).withOffsetSameInstant(ZoneOffset.UTC).toString());
        JsonNode saved = body(postJson(master, deliveryUrl(requestId), delivery).andExpect(status().isOk()));

        assertThat(saved.get("sealMatches").asBoolean()).isTrue();
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isEqualTo(1);
        assertThat(auditCount(org, "DELIVERY_CONFIRMED")).isEqualTo(1);
    }

    @Test
    @DisplayName("DEF-03 / UC-14, UC-16, FR-15 — deliveredAt, равный мгновению DEPARTED (другое смещение), не "
            + "считается «раньше» и принимается: граница «не раньше» включительна")
    void deliveryAtDepartureInstantIsAccepted() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        OffsetDateTime at = now().minusMinutes(10);
        sendEvent(master, requestId, eventBody(UUID.randomUUID(), "LOADED", at.minusMinutes(5), Map.of()));
        sendEvent(master, requestId, eventBody(UUID.randomUUID(), "DEPARTED", at, Map.of()));

        Map<String, Object> delivery = deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true);
        delivery.put("deliveredAt", at.withOffsetSameInstant(ZoneOffset.ofHours(-5)).toString());
        postJson(master, deliveryUrl(requestId), delivery).andExpect(status().isOk());

        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isEqualTo(1);
    }

    // ------------------------------------------------------- дефект 1: ручной выход и финансовый отчёт

    @Test
    @DisplayName("DEF-01 / UC-2, UC-16, UC-21, UC-22, FR-22 — ручной переход READY → EN_ROUTE без события DEPARTED: "
            + "после доставки, приёмки и закрытия отчёт формируется (report != null), totalCaps равен независимому "
            + "расчёту по суткам из истории статусов, отчёт сохранён и аудит записан")
    void manualEnRouteTripGetsFinanceReport() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        MockHttpSession master = master(org, requestId);
        assertThat(eventKinds(requestId)).isEmpty();

        changeStatus(master, requestId, "EN_ROUTE", "Караван вышел на маршрут");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(eventKinds(requestId)).as("ручной переход не создаёт полевых событий").doesNotContain("DEPARTED");

        JsonNode delivery = body(postJson(master, deliveryUrl(requestId),
                deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true)).andExpect(status().isOk()));
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        receive(org, requestId, DEFAULT_SEAL);
        closeTrip(org, requestId);

        List<UUID> crew = crewUserIds(requestId);
        List<Integer> rates = new ArrayList<>();
        for (int i = 0; i < crew.size(); i++) {
            int rate = 100 + 10 * i;
            setRate(org, crew.get(i), rate);
            rates.add(rate);
        }
        Map<String, Integer> reserved = reservedSupplies(requestId);

        OffsetDateTime departedAt = enRouteAt(requestId);
        OffsetDateTime deliveredAt = OffsetDateTime.parse(delivery.get("deliveredAt").asText());
        int days = tripDays(departedAt, deliveredAt);
        assertThat(days).as("ручной выход и доставка в те же сутки — один оплачиваемый день").isGreaterThanOrEqualTo(1);

        BigDecimal expected = FEE;
        for (int rate : rates) {
            expected = expected.subtract(BigDecimal.valueOf((long) rate * days));
        }
        for (Map.Entry<String, Integer> supply : reserved.entrySet()) {
            expected = expected.subtract(SUPPLY_PRICES.get(supply.getKey())
                    .multiply(BigDecimal.valueOf(supply.getValue())));
        }
        expected = expected.setScale(2, RoundingMode.HALF_UP);

        JsonNode result = body(postJson(org.as("DISPATCHER"), financeUrl(requestId), financeInput())
                .andExpect(status().isOk()));

        JsonNode report = result.get("report");
        assertThat(report == null || report.isNull()).as("отчёт должен быть сформирован").isFalse();
        assertThat(result.get("missing")).isEmpty();
        assertThat(decimal(report.get("totalCaps"))).isEqualByComparingTo(expected);
        assertThat(count("select count(*) from trip_finance_report where request_id = ?", requestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select (document->>'totalCaps')::numeric from trip_finance_report "
                + "where request_id = ?", BigDecimal.class, requestId)).isEqualByComparingTo(expected);
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);
        assertThat(historyStatuses(requestId)).containsExactly("DRAFT", "READY", "EN_ROUTE", "DELIVERED", "CLOSED");
    }

    // ------------------------------------------------------- помощники

    private static Map<String, BigDecimal> supplyPrices() {
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        prices.put("WATER", new BigDecimal("2.50"));
        prices.put("FOOD", new BigDecimal("3"));
        prices.put("AMMUNITION", new BigDecimal("7.25"));
        prices.put("REPAIR_KIT", new BigDecimal("4.10"));
        prices.put("MEDICAL", new BigDecimal("12"));
        return prices;
    }

    private static Map<String, Object> financeInput() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deliveryFee", Map.of("amount", FEE, "currency", "CAPS"));
        body.put("supplyPrices", SUPPLY_PRICES);
        body.put("rates", Map.of());
        body.put("replace", false);
        return body;
    }

    /** Момент первого перехода в EN_ROUTE из истории статусов (для ручного выхода). */
    private OffsetDateTime enRouteAt(UUID requestId) {
        OffsetDateTime value = jdbc.queryForObject("select occurred_at from request_status_history "
                        + "where request_id = ? and to_status = 'EN_ROUTE' order by occurred_at limit 1",
                (rs, row) -> rs.getObject("occurred_at", OffsetDateTime.class), requestId);
        assertThat(value).as("переход в EN_ROUTE в истории статусов").isNotNull();
        return value;
    }

    private Map<String, Integer> reservedSupplies(UUID requestId) {
        Map<String, Integer> result = new LinkedHashMap<>();
        jdbc.queryForList("select kind, quantity from trip_supply_reservation where request_id = ?", requestId)
                .forEach(row -> result.put((String) row.get("kind"), ((Number) row.get("quantity")).intValue()));
        assertThat(result).as("резерв припасов рейса").isNotEmpty();
        return result;
    }

    /** Сутки рейса: от календарной даты выхода до даты доставки (в смещении выхода) включительно, не меньше 1. */
    private static int tripDays(OffsetDateTime departedAt, OffsetDateTime deliveredAt) {
        LocalDate from = departedAt.toLocalDate();
        LocalDate to = deliveredAt.withOffsetSameInstant(departedAt.getOffset()).toLocalDate();
        return (int) Math.max(1, ChronoUnit.DAYS.between(from, to) + 1);
    }

    private static BigDecimal decimal(JsonNode node) {
        assertThat(node == null || node.isNull() || node.isMissingNode()).as("ожидалось числовое значение").isFalse();
        return new BigDecimal(node.asText());
    }
}

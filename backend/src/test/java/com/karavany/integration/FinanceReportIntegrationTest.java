package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-190…INT-209: финансовый отчёт рейса (UC-21, UC-22, FR-22) — GET/POST /api/requests/{id}/finance-report и
 * выгрузка /finance-report/holotape. Исходные данные отчёта готовятся только через REST: команда и резерв припасов
 * (UC-9, UC-13), выход и КПП с пошлиной NCR (UC-14, UC-18), доставка и приёмка (UC-14, UC-15), ставки сотрудников
 * (UC-31, PATCH /api/users/{id}/rate). Ожидаемый итог считается в тесте независимо от FinanceCalculator:
 * доход «+», расходы «−», оплата команды = ставка × сутки рейса (дата выхода … дата доставки включительно).
 */
class FinanceReportIntegrationTest extends TripIntegrationTestBase {

    /** КПП маршрута «Primm → Novac» (контрольная точка NOVAC); стаб NCR котирует 120 CAPS. */
    private static final String GATE_CODE = "CAMP_SEARCHLIGHT";
    private static final String GATE_NAME = "Camp Searchlight";
    /** Пошлина, исправленная мастером по квитанции, в иностранной валюте. */
    private static final String TOLL_CURRENCY = "NCRD";
    private static final BigDecimal TOLL_AMOUNT = new BigDecimal("60");
    private static final String TOLL_RECEIPT = "R-77";
    private static final BigDecimal TOLL_RATE = new BigDecimal("1.5");
    /** Стоимость перевозки в крышках, вводимая диспетчером. */
    private static final BigDecimal FEE = new BigDecimal("5000");
    private static final Map<String, BigDecimal> SUPPLY_PRICES = supplyPrices();
    private static final String NOT_DELIVERED = "Финансовый отчёт доступен после доставки";
    private static final String ALREADY_GENERATED =
            "Финансовый отчёт уже сформирован; для пересчёта подтвердите замену сохранённого отчёта";
    private static final String NO_REPORT = "Финансовый отчёт ещё не сформирован";

    @Autowired
    private MongoTemplate mongo;

    /** Как отметить прохождение КПП на рейсе. */
    private enum TollMode { NONE, FOREIGN, UNCONFIRMED }

    private record CrewRow(UUID userId, String name, int rate) {
    }

    private record Trip(TestOrg org, UUID id, OffsetDateTime departedAt, OffsetDateTime deliveredAt) {
        String url() {
            return "/api/requests/" + id + "/finance-report";
        }
    }

    // ------------------------------------------------------------------ GET /finance-report

    @Test
    @DisplayName("INT-190 / UC-21, FR-22 — обзор отчёта до доставки (DRAFT, EN_ROUTE) недоступен: 409 с причиной, отчёт не создаётся")
    void overviewBeforeDeliveryIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        String url = "/api/requests/" + id + "/finance-report";

        getJson(org.as("DISPATCHER"), url).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NOT_DELIVERED));

        makeReady(org, id);
        departAt(org, id, now().minusHours(2));
        getJson(org.as("DISPATCHER"), url).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NOT_DELIVERED));

        assertThat(reportRows(id)).isZero();
    }

    @Test
    @DisplayName("INT-191 / UC-21 альт. 2а, UC-15, FR-22 — после доставки без приёмки обзор открыт (200, приёмки нет), "
            + "а формирование даже с полным вводом не даёт итога: в пробелах только «Результат приёмки», отчёт не сохранён")
    void deliveredWithoutReceptionHasNoTotal() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = deliveredTrip(org, now().minusDays(1), TollMode.NONE);
        assignRates(trip, null);

        JsonNode overview = body(getJson(org.as("DISPATCHER"), trip.url()).andExpect(status().isOk()));
        assertThat(absent(overview.get("report"))).isTrue();
        assertThat(overview.get("receptionRecorded").asBoolean()).isFalse();
        assertThat(texts(overview.get("missing"))).contains("Результат приёмки", "Стоимость перевозки");

        JsonNode result = generate(trip, fullInput(false));
        assertThat(absent(result.get("report"))).as("неподтверждённый итог не выдаётся").isTrue();
        assertThat(texts(result.get("missing"))).containsExactly("Результат приёмки");

        assertThat(reportRows(trip.id())).isZero();
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isZero();
    }

    @Test
    @DisplayName("INT-192 / UC-21 шаги 1–2, альт. 2а, 3а, UC-13, UC-18, UC-31, FR-22 — после приёмки без ввода диспетчера обзор "
            + "перечисляет все пробелы (стоимость перевозки, ставки каждого члена команды, цены каждого вида резерва, курс валюты пошлины), "
            + "показывает пошлины и виды припасов; отчёта нет")
    void overviewAfterReceptionListsMissingData() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.FOREIGN);
        List<CrewRow> crew = crew(trip.id());
        Map<String, Integer> reserved = reserved(trip.id());
        assertThat(jdbc.queryForObject("select count(*) from trip_crew_member c join app_user u on u.id = c.user_id "
                + "where c.request_id = ? and u.rate_caps is not null", Integer.class, trip.id()))
                .as("у новых сотрудников ставка не назначена").isZero();

        JsonNode overview = body(getJson(org.as("DISPATCHER"), trip.url()).andExpect(status().isOk()));

        assertThat(absent(overview.get("report"))).isTrue();
        assertThat(overview.get("receptionRecorded").asBoolean()).isTrue();
        List<String> expectedMissing = new ArrayList<>();
        expectedMissing.add("Стоимость перевозки");
        crew.forEach(member -> expectedMissing.add("Ставка сотрудника: " + member.name() + " (UC-31)"));
        reserved.keySet().forEach(kind -> expectedMissing.add("Цена припаса: " + kind));
        expectedMissing.add("Курс " + TOLL_CURRENCY + " к крышкам");
        assertThat(texts(overview.get("missing"))).containsExactlyInAnyOrderElementsOf(expectedMissing);
        assertThat(texts(overview.get("supplyKinds"))).containsExactlyInAnyOrderElementsOf(reserved.keySet());
        assertThat(texts(overview.get("tollCurrencies"))).containsExactly(TOLL_CURRENCY);
        JsonNode tolls = overview.get("tolls");
        assertThat(tolls).hasSize(1);
        assertThat(tolls.get(0).get("code").asText()).isEqualTo(GATE_CODE);
        assertThat(tolls.get(0).get("name").asText()).isEqualTo(GATE_NAME);
        assertThat(decimal(tolls.get(0).get("amount"))).isEqualByComparingTo(TOLL_AMOUNT);
        assertThat(tolls.get(0).get("currency").asText()).isEqualTo(TOLL_CURRENCY);
        assertThat(tolls.get(0).get("receipt").asText()).isEqualTo(TOLL_RECEIPT);

        assertThat(reportRows(trip.id())).isZero();
    }

    @Test
    @DisplayName("INT-193 / UC-21, UC-22, UC-25, FR-22, FR-26 — кладовщик, караван-мастер, охранник и медик не читают, не формируют и "
            + "не выгружают отчёт: 403 ACCESS_DENIED, сохранённый отчёт не изменён")
    void fieldRolesCannotAccessFinanceReport() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.NONE);
        assignRates(trip, null);
        generate(trip, fullInput(false));
        String before = storedDocument(trip.id());

        for (String role : List.of("WAREHOUSE_KEEPER", "CARAVAN_MASTER", "GUARD", "MEDIC")) {
            MockHttpSession session = role.equals("CARAVAN_MASTER") ? master(org, trip.id()) : org.as(role);
            getJson(session, trip.url()).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
            postJson(session, trip.url(), input(new BigDecimal("9000"), "CAPS", SUPPLY_PRICES, tollRates(), true))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
            getJson(session, trip.url() + "/holotape").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }

        assertThat(storedDocument(trip.id())).isEqualTo(before);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isZero();
    }

    @Test
    @DisplayName("INT-194 / UC-21, UC-22, UC-25, FR-22, FR-24 — диспетчер чужой организации не видит, не пересчитывает и не выгружает отчёт: "
            + "404 без данных рейса, отчёт владельца не изменён; несуществующий рейс — тоже 404")
    void foreignDispatcherCannotAccessFinanceReport() throws Exception {
        TestOrg owner = newOrganization();
        TestOrg stranger = newOrganization();
        Trip trip = receivedTrip(owner, now().minusDays(1), TollMode.NONE);
        assignRates(trip, null);
        BigDecimal total = decimal(generate(trip, fullInput(false)).get("report").get("totalCaps"));
        String before = storedDocument(trip.id());

        MvcResult read = getJson(stranger.as("DISPATCHER"), trip.url()).andExpect(status().isNotFound()).andReturn();
        assertThat(read.getResponse().getContentAsString()).doesNotContain(trip.id().toString());
        postJson(stranger.as("DISPATCHER"), trip.url(), input(new BigDecimal("9000"), "CAPS", SUPPLY_PRICES, tollRates(), true))
                .andExpect(status().isNotFound());
        MvcResult tape = getJson(stranger.as("DISPATCHER"), trip.url() + "/holotape").andExpect(status().isNotFound())
                .andReturn();
        assertThat(tape.getResponse().getHeader("Content-Disposition")).isNull();

        assertThat(storedDocument(trip.id())).isEqualTo(before);
        assertThat(storedTotal(trip.id())).isEqualByComparingTo(total);
        assertThat(mongo.count(Query.query(Criteria.where("organizationId").is(stranger.id())
                .and("type").regex("^FINANCE_REPORT_")), AuditEvent.class)).isZero();

        // Несуществующий рейс: тот же ответ, что и для чужого, отчёт не создаётся.
        UUID missing = UUID.randomUUID();
        String missingUrl = "/api/requests/" + missing + "/finance-report";
        getJson(owner.as("DISPATCHER"), missingUrl).andExpect(status().isNotFound());
        postJson(owner.as("DISPATCHER"), missingUrl, fullInput(false)).andExpect(status().isNotFound());
        getJson(owner.as("DISPATCHER"), missingUrl + "/holotape").andExpect(status().isNotFound());
        assertThat(reportRows(missing)).isZero();
    }

    @ParameterizedTest(name = "INT-195 / UC-21, UC-25, FR-22, FR-26 — {0} {1} без сессии → 401 UNAUTHENTICATED")
    @CsvSource({
            "GET, /finance-report",
            "POST, /finance-report",
            "GET, /finance-report/holotape"
    })
    @DisplayName("INT-195 / UC-21, UC-25, FR-22, FR-26 — обращение к финансовому отчёту без сессии отклоняется 401 UNAUTHENTICATED, отчёт не создаётся")
    void financeReportRequiresSession(String method, String suffix) throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);

        mvc.perform(request(HttpMethod.valueOf(method), "/api/requests/" + id + suffix)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(fullInput(false))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        assertThat(reportRows(id)).isZero();
    }

    // ------------------------------------------------------------------ POST /finance-report

    @Test
    @DisplayName("INT-196 / UC-21 шаги 3–5, UC-13, UC-18, UC-31, FR-22 — формирование с полным вводом на закрытом многодневном рейсе: "
            + "итог равен независимому расчёту (перевозка − ставка × сутки − пошлина по курсу − припасы), отчёт записан в "
            + "trip_finance_report, событие аудита FINANCE_REPORT_GENERATED, обзор показывает отчёт без пробелов")
    void generatesReportWithIndependentlyCalculatedTotal() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(2), TollMode.FOREIGN);
        closeTrip(org, trip.id());
        List<CrewRow> crew = assignRates(trip, null);
        Map<String, Integer> reserved = reserved(trip.id());
        assertThat(tripDays(trip)).as("рейс длится несколько суток").isGreaterThanOrEqualTo(3);
        BigDecimal expected = expectedTotal(trip, FEE, crew, SUPPLY_PRICES, TOLL_AMOUNT.multiply(TOLL_RATE));

        JsonNode result = generate(trip, fullInput(false));

        JsonNode report = result.get("report");
        assertThat(absent(report)).isFalse();
        assertThat(decimal(report.get("totalCaps"))).isEqualByComparingTo(expected);
        assertThat(report.get("generatedAt").asText()).isNotBlank();
        int expectedEntries = 1 + crew.size() + reserved.size() + 1;
        assertThat(report.get("entries")).hasSize(expectedEntries);
        assertThat(texts(result.get("missing"))).isEmpty();
        assertThat(result.get("receptionRecorded").asBoolean()).isTrue();

        // Контрольное чтение PostgreSQL и журнала аудита MongoDB.
        assertThat(reportRows(trip.id())).isEqualTo(1);
        assertThat(storedTotal(trip.id())).isEqualByComparingTo(expected);
        assertThat(jdbc.queryForObject("select jsonb_array_length(document->'entries') from trip_finance_report "
                + "where request_id = ?", Integer.class, trip.id())).isEqualTo(expectedEntries);
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isZero();

        JsonNode overview = body(getJson(org.as("DISPATCHER"), trip.url()).andExpect(status().isOk()));
        assertThat(decimal(overview.get("report").get("totalCaps"))).isEqualByComparingTo(expected);
        assertThat(texts(overview.get("missing"))).isEmpty();
    }

    @Test
    @DisplayName("INT-197 / UC-21 шаги 2–3, FR-22 — расшифровка отчёта: доход за перевозку со знаком «+», оплата каждого члена команды "
            + "−ставка × сутки, припасы −цена × количество резерва, пошлина хранит исходную сумму, валюту и курс и даёт −сумма × курс")
    void reportEntriesKeepSignsSourceAmountsAndRates() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.FOREIGN);
        List<CrewRow> crew = assignRates(trip, null);
        int days = tripDays(trip);
        assertThat(days).isGreaterThanOrEqualTo(2);

        JsonNode entries = generate(trip, fullInput(false)).get("report").get("entries");

        JsonNode fee = entry(entries, "Доход: стоимость перевозки");
        assertThat(decimal(fee.get("amount"))).isEqualByComparingTo(FEE);
        assertThat(fee.get("currency").asText()).isEqualTo("CAPS");
        assertThat(decimal(fee.get("rate"))).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(decimal(fee.get("caps"))).isEqualByComparingTo(FEE);

        for (CrewRow member : crew) {
            JsonNode pay = entry(entries, "Оплата команды: " + member.name() + " (");
            assertThat(pay.get("label").asText()).endsWith("— " + member.rate() + " кр./сут. × " + days + " сут.");
            assertThat(decimal(pay.get("caps"))).isEqualByComparingTo(BigDecimal.valueOf(-(long) member.rate() * days));
            assertThat(pay.get("currency").asText()).isEqualTo("CAPS");
        }

        reserved(trip.id()).forEach((kind, quantity) -> {
            JsonNode supply = entry(entries, "Припасы: " + kind + " × " + quantity);
            assertThat(decimal(supply.get("caps")))
                    .isEqualByComparingTo(SUPPLY_PRICES.get(kind).multiply(BigDecimal.valueOf(quantity)).negate());
        });

        JsonNode toll = entry(entries, "Пошлина КПП: " + GATE_NAME);
        assertThat(decimal(toll.get("amount"))).isEqualByComparingTo(TOLL_AMOUNT);
        assertThat(toll.get("currency").asText()).isEqualTo(TOLL_CURRENCY);
        assertThat(decimal(toll.get("rate"))).isEqualByComparingTo(TOLL_RATE);
        assertThat(decimal(toll.get("caps"))).isEqualByComparingTo(TOLL_AMOUNT.multiply(TOLL_RATE).negate());

        // Кроме дохода, все строки — расходы.
        for (JsonNode line : entries) {
            if (!line.get("label").asText().startsWith("Доход")) {
                assertThat(decimal(line.get("caps")).signum()).as(line.get("label").asText()).isLessThanOrEqualTo(0);
            }
        }
    }

    @Test
    @DisplayName("INT-198 / UC-21 альт. 2а, UC-31, FR-22 — у члена команды нет ставки: итог не выдан, в пробелах ровно его ставка, "
            + "отчёт не сохранён; после назначения ставки отчёт формируется")
    void missingStaffRateBlocksTotal() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.NONE);
        UUID masterId = jdbc.queryForObject("select user_id from trip_crew_member where request_id = ? "
                + "and role = 'CARAVAN_MASTER'", UUID.class, trip.id());
        String masterName = jdbc.queryForObject("select full_name from app_user where id = ?", String.class, masterId);
        List<CrewRow> others = assignRates(trip, masterId);

        JsonNode result = generate(trip, fullInput(false));

        assertThat(absent(result.get("report"))).isTrue();
        assertThat(texts(result.get("missing"))).containsExactly("Ставка сотрудника: " + masterName + " (UC-31)");
        assertThat(reportRows(trip.id())).isZero();
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isZero();

        setRate(org, masterId, 90);
        List<CrewRow> crew = new ArrayList<>(others);
        crew.add(new CrewRow(masterId, masterName, 90));
        JsonNode completed = generate(trip, fullInput(false));
        assertThat(decimal(completed.get("report").get("totalCaps")))
                .isEqualByComparingTo(expectedTotal(trip, FEE, crew, SUPPLY_PRICES, BigDecimal.ZERO));
        assertThat(reportRows(trip.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-199 / UC-21 альт. 3а, UC-18, FR-22 — для валюты пошлины не указан курс: итог не выдан, в пробелах «Курс NCRD к крышкам», "
            + "отчёт не сохранён")
    void missingExchangeRateBlocksTotal() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.FOREIGN);
        assignRates(trip, null);

        JsonNode result = generate(trip, input(FEE, "CAPS", SUPPLY_PRICES, Map.of(), false));

        assertThat(absent(result.get("report"))).isTrue();
        assertThat(texts(result.get("missing"))).containsExactly("Курс " + TOLL_CURRENCY + " к крышкам");
        assertThat(texts(result.get("tollCurrencies"))).containsExactly(TOLL_CURRENCY);
        assertThat(reportRows(trip.id())).isZero();
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isZero();
    }

    @Test
    @DisplayName("INT-200 / UC-21 альт. 2а, UC-18, FR-22 — пошлина КПП не подтверждена (отметка без суммы): итог не выдан, "
            + "в пробелах «Подтверждённая пошлина: Camp Searchlight», отчёт не сохранён")
    void unconfirmedTollBlocksTotal() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.UNCONFIRMED);
        assignRates(trip, null);

        JsonNode result = generate(trip, fullInput(false));

        assertThat(absent(result.get("report"))).isTrue();
        assertThat(texts(result.get("missing"))).containsExactly("Подтверждённая пошлина: " + GATE_NAME);
        assertThat(texts(result.get("tollCurrencies"))).isEmpty();
        assertThat(reportRows(trip.id())).isZero();
    }

    @Test
    @DisplayName("INT-201 / UC-21, FR-22 — повторное формирование без replace отклоняется 409, сохранённый отчёт и итог не заменены")
    void repeatedGenerationWithoutReplaceIsRejected() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.NONE);
        assignRates(trip, null);
        BigDecimal total = decimal(generate(trip, fullInput(false)).get("report").get("totalCaps"));
        String before = storedDocument(trip.id());

        postJson(org.as("DISPATCHER"), trip.url(), input(new BigDecimal("7000"), "CAPS", SUPPLY_PRICES, tollRates(), false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(ALREADY_GENERATED));

        assertThat(storedDocument(trip.id())).isEqualTo(before);
        assertThat(storedTotal(trip.id())).isEqualByComparingTo(total);
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isZero();
    }

    @Test
    @DisplayName("INT-202 / UC-21, FR-22 — формирование с replace=true заменяет сохранённый отчёт: новый итог в ответе и в "
            + "trip_finance_report (одна запись), событие аудита FINANCE_REPORT_REPLACED")
    void replaceOverwritesStoredReport() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.NONE);
        assignRates(trip, null);
        BigDecimal first = decimal(generate(trip, fullInput(false)).get("report").get("totalCaps"));

        JsonNode replaced = generate(trip, input(new BigDecimal("6000"), "CAPS", SUPPLY_PRICES, tollRates(), true));

        BigDecimal second = decimal(replaced.get("report").get("totalCaps"));
        assertThat(second).isEqualByComparingTo(first.add(new BigDecimal("1000")));
        assertThat(decimal(entry(replaced.get("report").get("entries"), "Доход: стоимость перевозки").get("caps")))
                .isEqualByComparingTo(new BigDecimal("6000"));
        assertThat(reportRows(trip.id())).isEqualTo(1);
        assertThat(storedTotal(trip.id())).isEqualByComparingTo(second);
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isEqualTo(1);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isEqualTo(1);
        JsonNode overview = body(getJson(org.as("DISPATCHER"), trip.url()).andExpect(status().isOk()));
        assertThat(decimal(overview.get("report").get("totalCaps"))).isEqualByComparingTo(second);
    }

    @Test
    @DisplayName("INT-203 / UC-21 альт. 2а, FR-22 — replace=true при нехватке данных не затирает сохранённый отчёт: ответ 200 с прежним "
            + "отчётом и перечнем пробелов, документ в trip_finance_report не изменён, события FINANCE_REPORT_REPLACED нет")
    void incompleteReplaceKeepsStoredReport() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.NONE);
        assignRates(trip, null);
        BigDecimal total = decimal(generate(trip, fullInput(false)).get("report").get("totalCaps"));
        String before = storedDocument(trip.id());

        JsonNode result = generate(trip, input(new BigDecimal("6000"), "CAPS", Map.of(), tollRates(), true));

        List<String> missing = texts(result.get("missing"));
        reserved(trip.id()).keySet().forEach(kind -> assertThat(missing).contains("Цена припаса: " + kind));
        assertThat(decimal(result.get("report").get("totalCaps"))).isEqualByComparingTo(total);
        assertThat(storedDocument(trip.id())).isEqualTo(before);
        assertThat(auditCount(org, "FINANCE_REPORT_REPLACED")).isZero();
    }

    @Test
    @DisplayName("INT-204 / UC-21, FR-22 — недопустимый ввод диспетчера отклоняется 400 с причиной (сумма и валюта перевозки, вид и цена "
            + "припаса, курс валюты), отчёт не сохраняется; корректный ввод затем принимается")
    void invalidInputIsRejected() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.NONE);
        assignRates(trip, null);

        Map<String, BigDecimal> unknownKind = new LinkedHashMap<>(SUPPLY_PRICES);
        unknownKind.put("PLASMA", new BigDecimal("1"));
        Map<String, BigDecimal> negativePrice = new LinkedHashMap<>(SUPPLY_PRICES);
        negativePrice.put("WATER", new BigDecimal("-1"));
        Map<String, BigDecimal> centsPrice = new LinkedHashMap<>(SUPPLY_PRICES);
        centsPrice.put("FOOD", new BigDecimal("1.001"));
        String feeError = "Проверьте стоимость перевозки и валюту";
        String rateError = "Проверьте курс валюты " + TOLL_CURRENCY;

        List<Map.Entry<Map<String, Object>, String>> cases = List.of(
                Map.entry(input(new BigDecimal("-1"), "CAPS", SUPPLY_PRICES, tollRates(), false), feeError),
                Map.entry(input(new BigDecimal("10.001"), "CAPS", SUPPLY_PRICES, tollRates(), false), feeError),
                Map.entry(input(FEE, "caps", SUPPLY_PRICES, tollRates(), false), feeError),
                Map.entry(input(FEE, "CAPS", unknownKind, tollRates(), false), "Неизвестный вид припасов: PLASMA"),
                Map.entry(input(FEE, "CAPS", negativePrice, tollRates(), false), "Проверьте цену припаса: WATER"),
                Map.entry(input(FEE, "CAPS", centsPrice, tollRates(), false), "Проверьте цену припаса: FOOD"),
                Map.entry(input(FEE, "CAPS", SUPPLY_PRICES, Map.of(TOLL_CURRENCY, BigDecimal.ZERO), false), rateError),
                Map.entry(input(FEE, "CAPS", SUPPLY_PRICES, Map.of(TOLL_CURRENCY, new BigDecimal("1.23456")), false), rateError),
                Map.entry(input(FEE, "CAPS", SUPPLY_PRICES, Map.of(TOLL_CURRENCY, new BigDecimal("1000001")), false), rateError));

        for (Map.Entry<Map<String, Object>, String> invalid : cases) {
            postJson(org.as("DISPATCHER"), trip.url(), invalid.getKey())
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(invalid.getValue()));
        }

        assertThat(reportRows(trip.id())).isZero();
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isZero();
        generate(trip, fullInput(false));
        assertThat(reportRows(trip.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-205 / UC-21, FR-22 — формирование отчёта до доставки (DRAFT, EN_ROUTE) отклоняется 409, отчёт не сохраняется, "
            + "статус рейса не меняется")
    void generationBeforeDeliveryIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        postJson(org.as("DISPATCHER"), "/api/requests/" + id + "/finance-report", fullInput(false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NOT_DELIVERED));
        assertThat(statusOf(org, id)).isEqualTo("DRAFT");

        makeReady(org, id);
        departAt(org, id, now().minusHours(2));

        postJson(org.as("DISPATCHER"), "/api/requests/" + id + "/finance-report", fullInput(false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(NOT_DELIVERED));

        assertThat(reportRows(id)).isZero();
        assertThat(auditCount(org, "FINANCE_REPORT_GENERATED")).isZero();
        assertThat(statusOf(org, id)).isEqualTo("EN_ROUTE");
    }

    // ------------------------------------------------------------------ GET /finance-report/holotape

    @Test
    @DisplayName("INT-206 / UC-22, FR-22 — выгрузка на голотейп до формирования отчёта (в т. ч. после неудачной генерации без ставок) — "
            + "404 «Финансовый отчёт ещё не сформирован»")
    void holotapeBeforeReportIsNotFound() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.NONE);
        String tape = trip.url() + "/holotape";

        getJson(org.as("DISPATCHER"), tape).andExpect(status().isNotFound()).andExpect(status().reason(NO_REPORT));

        JsonNode incomplete = generate(trip, fullInput(false));
        assertThat(absent(incomplete.get("report"))).as("ставки не назначены — итога нет").isTrue();
        getJson(org.as("DISPATCHER"), tape).andExpect(status().isNotFound()).andExpect(status().reason(NO_REPORT));
        assertThat(reportRows(trip.id())).isZero();
    }

    @Test
    @DisplayName("INT-207 / UC-22, FR-22 — выгрузка сформированного отчёта: 200, Content-Disposition attachment trip-<id>.holo, "
            + "содержимое совпадает с сохранённым отчётом, выгрузка его не меняет")
    void holotapeExportsStoredReport() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.FOREIGN);
        assignRates(trip, null);
        JsonNode generated = generate(trip, fullInput(false)).get("report");
        String before = storedDocument(trip.id());

        MvcResult result = getJson(org.as("DISPATCHER"), trip.url() + "/holotape")
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"trip-" + trip.id() + ".holo\""))
                .andReturn();
        JsonNode tape = body(result);

        assertThat(decimal(tape.get("totalCaps"))).isEqualByComparingTo(decimal(generated.get("totalCaps")));
        assertThat(decimal(tape.get("totalCaps"))).isEqualByComparingTo(storedTotal(trip.id()));
        assertThat(labels(tape.get("entries"))).containsExactlyElementsOf(labels(generated.get("entries")));
        for (int i = 0; i < generated.get("entries").size(); i++) {
            assertThat(decimal(tape.get("entries").get(i).get("caps")))
                    .isEqualByComparingTo(decimal(generated.get("entries").get(i).get("caps")));
        }
        assertThat(tape.get("generatedAt").asText()).isNotBlank();
        assertThat(storedDocument(trip.id())).isEqualTo(before);
    }

    // ------------------------------------------------------------------ правила расчёта

    @Test
    @DisplayName("INT-208 / UC-21 шаг 3, FR-22 — стоимость перевозки в иностранной валюте приводится к крышкам по введённому курсу "
            + "с сохранением исходной суммы; курс CAPS во вводе игнорируется (крышка — базовая валюта, курс 1)")
    void foreignFeeIsConvertedAndCapsRateIgnored() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = receivedTrip(org, now().minusDays(1), TollMode.NONE);
        List<CrewRow> crew = assignRates(trip, null);
        Map<String, BigDecimal> rates = new LinkedHashMap<>();
        rates.put(TOLL_CURRENCY, new BigDecimal("2"));
        rates.put("CAPS", new BigDecimal("5"));

        JsonNode report = generate(trip, input(new BigDecimal("2500"), TOLL_CURRENCY, SUPPLY_PRICES, rates, false))
                .get("report");

        JsonNode fee = entry(report.get("entries"), "Доход: стоимость перевозки");
        assertThat(decimal(fee.get("amount"))).isEqualByComparingTo(new BigDecimal("2500"));
        assertThat(fee.get("currency").asText()).isEqualTo(TOLL_CURRENCY);
        assertThat(decimal(fee.get("rate"))).isEqualByComparingTo(new BigDecimal("2"));
        assertThat(decimal(fee.get("caps"))).isEqualByComparingTo(new BigDecimal("5000"));
        for (JsonNode line : report.get("entries")) {
            if (line.get("currency").asText().equals("CAPS")) {
                assertThat(decimal(line.get("rate"))).as(line.get("label").asText()).isEqualByComparingTo(BigDecimal.ONE);
            }
        }
        BigDecimal expected = expectedTotal(trip, new BigDecimal("5000"), crew, SUPPLY_PRICES, BigDecimal.ZERO);
        assertThat(decimal(report.get("totalCaps"))).isEqualByComparingTo(expected);
        assertThat(storedTotal(trip.id())).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("INT-209 / UC-21 шаг 2, UC-15, FR-22 — расхождение при приёмке попадает в отчёт отдельной строкой с нулевой суммой "
            + "и не меняет итог")
    void receptionDiscrepancyIsListedWithoutChangingTotal() throws Exception {
        TestOrg org = newOrganization();
        Trip trip = deliveredTrip(org, now().minusDays(1), TollMode.NONE);
        List<Integer> quantities = new ArrayList<>();
        preparation(org, trip.id()).get("manifest").get("items")
                .forEach(item -> quantities.add(item.get("quantity").asInt()));
        quantities.set(0, quantities.get(0) - 1);
        postJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + trip.id() + "/reception",
                receptionBody(quantities, true, DEFAULT_SEAL, "Недостача одного ящика"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.matches").value(false));
        List<CrewRow> crew = assignRates(trip, null);

        JsonNode report = generate(trip, fullInput(false)).get("report");

        JsonNode discrepancy = entry(report.get("entries"), "Расхождения при приёмке: позиций с расхождением — 1");
        assertThat(decimal(discrepancy.get("caps"))).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(discrepancy.get("currency").asText()).isEqualTo("CAPS");
        assertThat(report.get("entries")).hasSize(1 + crew.size() + reserved(trip.id()).size() + 1);
        BigDecimal expected = expectedTotal(trip, FEE, crew, SUPPLY_PRICES, BigDecimal.ZERO);
        assertThat(decimal(report.get("totalCaps"))).isEqualByComparingTo(expected);
        assertThat(storedTotal(trip.id())).isEqualByComparingTo(expected);
    }

    // ------------------------------------------------------------------ подготовка рейса

    /** Рейс «Primm → Novac» через REST до DELIVERED: выход в departedAt, КПП по режиму toll, доставка сейчас. */
    private Trip deliveredTrip(TestOrg org, OffsetDateTime departedAt, TollMode toll) throws Exception {
        UUID id = newRequest(org, 1000);
        makeReady(org, id);
        departAt(org, id, departedAt);
        switch (toll) {
            case FOREIGN -> passGate(org, id, TOLL_AMOUNT, TOLL_CURRENCY, TOLL_RECEIPT);
            case UNCONFIRMED -> passGate(org, id, null, null, null);
            case NONE -> {
            }
        }
        JsonNode delivery = deliver(org, id, DEFAULT_SEAL);
        return new Trip(org, id, departedAt, OffsetDateTime.parse(delivery.get("deliveredAt").asText()));
    }

    /** То же, что {@link #deliveredTrip}, плюс приёмка кладовщиком без расхождений. */
    private Trip receivedTrip(TestOrg org, OffsetDateTime departedAt, TollMode toll) throws Exception {
        Trip trip = deliveredTrip(org, departedAt, toll);
        receive(org, trip.id(), DEFAULT_SEAL);
        return trip;
    }

    /** UC-14: LOADED за 30 минут до выхода и DEPARTED в departedAt под назначенным мастером → EN_ROUTE. */
    private void departAt(TestOrg org, UUID id, OffsetDateTime departedAt) throws Exception {
        MockHttpSession master = master(org, id);
        String url = "/api/requests/" + id + "/events";
        postJson(master, url, eventBody("LOADED", departedAt.minusMinutes(30))).andExpect(status().isOk());
        postJson(master, url, eventBody("DEPARTED", departedAt)).andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("DEPARTED"));
        assertThat(statusOf(org, id)).isEqualTo("EN_ROUTE");
    }

    /**
     * UC-18: отметка КПП Camp Searchlight. С суммой — подтверждённая пошлина (сумма и валюта отличаются от котировки NCR,
     * поэтому указана квитанция); без суммы — прохождение без подтверждённой пошлины.
     */
    private void passGate(TestOrg org, UUID id, BigDecimal amount, String currency, String receipt) throws Exception {
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("code", GATE_CODE);
        if (amount != null) {
            gate.put("amount", amount);
            gate.put("currency", currency);
            gate.put("receipt", receipt);
        }
        JsonNode event = body(postJson(master(org, id), "/api/requests/" + id + "/events",
                eventBody(UUID.randomUUID(), "GATE", now().minusMinutes(30),
                        Map.<String, Object>of("gate", gate, "latitude", NOVAC_LAT, "longitude", NOVAC_LON)))
                .andExpect(status().isOk()));
        assertThat(event.get("gate").get("code").asText()).isEqualTo(GATE_CODE);
        if (amount != null) {
            assertThat(decimal(event.get("gate").get("amount"))).isEqualByComparingTo(amount);
            assertThat(event.get("gate").get("currency").asText()).isEqualTo(currency);
        } else {
            assertThat(absent(event.get("gate").get("amount"))).isTrue();
        }
    }

    /** Команда рейса из trip_crew_member с ФИО (ставка не заполняется). */
    private List<CrewRow> crew(UUID id) {
        return jdbc.query("select c.user_id, u.full_name from trip_crew_member c join app_user u on u.id = c.user_id "
                        + "where c.request_id = ? order by u.full_name",
                (rs, row) -> new CrewRow(rs.getObject("user_id", UUID.class), rs.getString("full_name"), 0), id);
    }

    /** UC-31: назначает ставки всем членам команды, кроме skip (100, 115, 130 … крышек в сутки). */
    private List<CrewRow> assignRates(Trip trip, UUID skip) throws Exception {
        List<CrewRow> result = new ArrayList<>();
        int index = 0;
        for (CrewRow member : crew(trip.id())) {
            if (member.userId().equals(skip)) {
                continue;
            }
            int rate = 100 + 15 * index++;
            setRate(trip.org(), member.userId(), rate);
            result.add(new CrewRow(member.userId(), member.name(), rate));
        }
        return result;
    }

    /** PATCH /api/users/{id}/rate под диспетчером организации; проверяет ответ и app_user.rate_caps. */
    private void setRate(TestOrg org, UUID userId, int rate) throws Exception {
        mvc.perform(patch("/api/users/" + userId + "/rate").session(org.as("DISPATCHER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("rateCaps", rate))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rateCaps").value(rate));
        assertThat(jdbc.queryForObject("select rate_caps from app_user where id = ?", Integer.class, userId))
                .isEqualTo(rate);
    }

    /** Резерв припасов рейса (trip_supply_reservation): вид → количество. */
    private Map<String, Integer> reserved(UUID id) {
        Map<String, Integer> result = new LinkedHashMap<>();
        jdbc.queryForList("select kind, quantity from trip_supply_reservation where request_id = ?", id)
                .forEach(row -> result.put((String) row.get("kind"), ((Number) row.get("quantity")).intValue()));
        assertThat(result).as("резерв припасов UC-13").isNotEmpty();
        return result;
    }

    // ------------------------------------------------------------------ ввод диспетчера и независимый расчёт

    private static Map<String, BigDecimal> supplyPrices() {
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        prices.put("WATER", new BigDecimal("2.50"));
        prices.put("FOOD", new BigDecimal("3"));
        prices.put("AMMUNITION", new BigDecimal("7.25"));
        prices.put("REPAIR_KIT", new BigDecimal("4.10"));
        prices.put("MEDICAL", new BigDecimal("12"));
        return prices;
    }

    private static Map<String, BigDecimal> tollRates() {
        return Map.of(TOLL_CURRENCY, TOLL_RATE);
    }

    /** Тело TripOperations.FinanceInput: deliveryFee {amount, currency}, supplyPrices, rates, replace. */
    private static Map<String, Object> input(BigDecimal fee, String feeCurrency, Map<String, BigDecimal> prices,
                                             Map<String, BigDecimal> rates, boolean replace) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deliveryFee", fee == null ? null : Map.of("amount", fee, "currency", feeCurrency));
        body.put("supplyPrices", prices);
        body.put("rates", rates);
        body.put("replace", replace);
        return body;
    }

    /** Полный ввод: перевозка 5000 CAPS, цены всех видов припасов, курс NCRD 1.5. */
    private static Map<String, Object> fullInput(boolean replace) {
        return input(FEE, "CAPS", SUPPLY_PRICES, tollRates(), replace);
    }

    /** POST /finance-report под диспетчером, ожидается 200; возвращает FinanceOverview. */
    private JsonNode generate(Trip trip, Map<String, Object> input) throws Exception {
        return body(postJson(trip.org().as("DISPATCHER"), trip.url(), input).andExpect(status().isOk()));
    }

    /** Сутки рейса: от календарной даты выхода до даты доставки (UTC) включительно, не меньше 1. */
    private static int tripDays(Trip trip) {
        LocalDate from = trip.departedAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        LocalDate to = trip.deliveredAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        return (int) Math.max(1, ChronoUnit.DAYS.between(from, to) + 1);
    }

    /** Итог в крышках: доход − Σ ставка × сутки − Σ цена × резерв − пошлины (уже в крышках). */
    private BigDecimal expectedTotal(Trip trip, BigDecimal feeCaps, List<CrewRow> crew, Map<String, BigDecimal> prices,
                                     BigDecimal tollCaps) {
        int days = tripDays(trip);
        BigDecimal total = feeCaps;
        for (CrewRow member : crew) {
            total = total.subtract(BigDecimal.valueOf((long) member.rate() * days));
        }
        for (Map.Entry<String, Integer> supply : reserved(trip.id()).entrySet()) {
            total = total.subtract(prices.get(supply.getKey()).multiply(BigDecimal.valueOf(supply.getValue())));
        }
        return total.subtract(tollCaps).setScale(2, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ чтение состояния

    private int reportRows(UUID id) {
        return jdbc.queryForObject("select count(*) from trip_finance_report where request_id = ?", Integer.class, id);
    }

    private BigDecimal storedTotal(UUID id) {
        return jdbc.queryForObject("select (document->>'totalCaps')::numeric from trip_finance_report where request_id = ?",
                BigDecimal.class, id);
    }

    private String storedDocument(UUID id) {
        return jdbc.queryForObject("select document::text from trip_finance_report where request_id = ?", String.class, id);
    }

    private long auditCount(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }

    private static boolean absent(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode();
    }

    private static BigDecimal decimal(JsonNode node) {
        assertThat(absent(node)).as("ожидалось числовое значение").isFalse();
        return new BigDecimal(node.asText());
    }

    private static List<String> texts(JsonNode array) {
        List<String> result = new ArrayList<>();
        if (!absent(array)) {
            array.forEach(node -> result.add(node.asText()));
        }
        return result;
    }

    private static List<String> labels(JsonNode entries) {
        List<String> result = new ArrayList<>();
        entries.forEach(entry -> result.add(entry.get("label").asText()));
        return result;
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

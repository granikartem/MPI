package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-100…INT-129: подготовка рейса (UC-8…UC-14, FR-8…FR-12, FR-15) через REST — обзор подготовки, список
 * сотрудников, команда, груз-манифест, припасы и подтверждение доставки. Каждый тест проверяет HTTP-статус,
 * тело ответа и сохранённое состояние PostgreSQL (миграция V8), для изменяющих операций — журнал аудита MongoDB.
 * Идемпотентность и откат операций проверяет TransactionIntegrityIntegrationTest.
 */
class TripPreparationIntegrationTest extends TripIntegrationTestBase {

    private static final String CREW_SQL = """
            select role || ':' || user_id::text || ':' || extra_guard::text
            from trip_crew_member where request_id = ? order by 1""";
    private static final String MANIFEST_SQL = """
            select position::text || ':' || name || ':' || quantity::text || ':' || seal_code
            from cargo_manifest_item where request_id = ? order by position""";
    private static final String SUPPLIES_SQL = """
            select kind || ':' || quantity::text from trip_supply_reservation where request_id = ? order by kind""";

    /** Случаи, в которых тело не разбирается Jackson-ом: 400 без тела ErrorResponse. */
    private static final Set<String> PARSE_ERRORS = Set.of("UNKNOWN_ROLE", "QUANTITY_OVERFLOW", "FRACTIONAL_QUANTITY",
            "RESERVE_UNKNOWN_KIND", "RESERVE_FRACTIONAL_QUANTITY");

    @Autowired
    private MongoTemplate mongo;

    // ================================================================== обзор подготовки (UC-8, UC-9)

    @Test
    @DisplayName("INT-100 / UC-8, UC-9, FR-8, FR-9 — обзор подготовки новой заявки: команда пуста, обязательные роли "
            + "перечислены по рекомендации, манифеста и доставки нет, припасы не зарезервированы")
    void overviewOfFreshRequest() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);

        JsonNode overview = preparation(org, requestId);

        assertThat(overview.get("team").get("crew")).isEmpty();
        List<String> missing = texts(overview.get("team").get("missingRoles"));
        assertThat(missing).contains("CARAVAN_MASTER", "GUARD");
        JsonNode recommendation = overview.path("recommendation");
        if (isAbsent(recommendation)) {
            assertThat(missing).containsExactlyInAnyOrder("CARAVAN_MASTER", "GUARD");
        } else {
            // FR-8: рекомендация по охране выводится из уровня риска; медик обязателен только при критическом риске.
            assertThat(recommendation.get("minimumGuards").asInt()).isIn(2, 4, 6, 8);
            assertThat(recommendation.get("message").asText()).isNotBlank();
            assertThat(missing.contains("MEDIC")).isEqualTo(recommendation.get("requiresMedic").asBoolean());
        }
        assertThat(isAbsent(overview.path("manifest"))).isTrue();
        assertThat(isAbsent(overview.path("delivery"))).isTrue();
        assertThat(texts(overview.get("supplies"), "kind"))
                .containsExactly("WATER", "FOOD", "AMMUNITION", "REPAIR_KIT", "MEDICAL");
        overview.get("supplies").forEach(line -> assertThat(line.get("reserved").asInt()).isZero());
    }

    @Test
    @DisplayName("INT-101 / UC-9, UC-11, UC-13, FR-24, FR-25 — обзор подготовки доступен участнику рейса, кладовщику "
            + "(с доступным остатком склада) и суперпользователю в выбранной организации; без указания организации "
            + "суперпользователь получает 400")
    void overviewIsAvailableToCrewKeeperAndSuperuser() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        saveTeam(org, requestId, coreTeam(org)).andExpect(status().isOk());
        receipt(org, requestId, "WATER", 50);

        JsonNode asGuard = body(getJson(org.as("GUARD"), url(requestId, "/preparation")).andExpect(status().isOk()));
        assertThat(texts(asGuard.get("team").get("crew"), "userId")).contains(org.userId("GUARD").toString());

        JsonNode asKeeper = body(getJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/preparation"))
                .andExpect(status().isOk()));
        assertThat(balance(asKeeper.get("supplies"), "WATER").get("available").asLong()).isEqualTo(50);

        JsonNode asSuperuser = body(getJson(superuser(), url(requestId, "/preparation") + "?organizationId=" + org.id())
                .andExpect(status().isOk()));
        assertThat(asSuperuser.get("team").get("crew")).hasSize(2);

        // FR-25: суперпользователь работает только в явно выбранной организации.
        JsonNode noOrganization = body(getJson(superuser(), url(requestId, "/preparation"))
                .andExpect(status().isBadRequest()));
        assertThat(noOrganization.get("message").asText()).contains("Суперпользователь должен указать организацию");
    }

    @Test
    @DisplayName("INT-102 / UC-9, FR-24 — полевой сотрудник, не входящий в команду рейса, получает 403 на обзор подготовки")
    void overviewIsForbiddenForOutsider() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        saveTeam(org, requestId, coreTeam(org)).andExpect(status().isOk());

        // Медик организации в команду не назначен.
        JsonNode error = body(getJson(org.as("MEDIC"), url(requestId, "/preparation"))
                .andExpect(status().isForbidden()));

        assertThat(error.get("code").asText()).isEqualTo("ACCESS_DENIED");
        assertThat(error.get("message").asText()).isNotBlank();
    }

    @Test
    @DisplayName("INT-103 / UC-9, FR-24 — заявка чужой организации и несуществующая заявка: 404 на чтение и запись, "
            + "явное указание чужой организации — 403; состав команды не меняется")
    void foreignRequestIsNotVisible() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = newRequest(org, 1000);

        getJson(other.as("DISPATCHER"), url(requestId, "/preparation")).andExpect(status().isNotFound());
        getJson(other.as("DISPATCHER"), url(requestId, "/staff")).andExpect(status().isNotFound());
        putJson(other.as("DISPATCHER"), url(requestId, "/team"), coreTeam(other)).andExpect(status().isNotFound());
        getJson(org.as("DISPATCHER"), url(UUID.randomUUID(), "/preparation")).andExpect(status().isNotFound());
        JsonNode error = body(getJson(other.as("DISPATCHER"), url(requestId, "/preparation") + "?organizationId=" + org.id())
                .andExpect(status().isForbidden()));
        assertThat(error.get("code").asText()).isEqualTo("ACCESS_DENIED");

        assertThat(count("select count(*) from trip_crew_member where request_id = ?", requestId)).isZero();
    }

    // ================================================================== сотрудники (UC-10, FR-11)

    @Test
    @DisplayName("INT-104 / UC-10, FR-11 — список сотрудников рейса: только полевые роли своей организации, занятость "
            + "на другом рейсе (id и статус рейса), собственный рейс занятостью не считается, неактивный помечен active=false")
    void requestStaffShowsBusyAndInactive() throws Exception {
        TestOrg org = newOrganization();
        UUID first = newRequest(org, 1000);
        UUID second = newRequest(org, 1000);
        saveTeam(org, first, coreTeam(org)).andExpect(status().isOk());
        postJson(org.as("DISPATCHER"), "/api/users/" + org.userId("MEDIC") + "/deactivate", Map.of())
                .andExpect(status().isOk());

        JsonNode staff = body(getJson(org.as("DISPATCHER"), url(second, "/staff")).andExpect(status().isOk()));

        assertThat(texts(staff, "id")).containsExactlyInAnyOrder(org.userId("CARAVAN_MASTER").toString(),
                org.userId("GUARD").toString(), org.userId("MEDIC").toString());
        JsonNode master = staffEntry(staff, org.userId("CARAVAN_MASTER"));
        assertThat(master.get("role").asText()).isEqualTo("CARAVAN_MASTER");
        assertThat(master.get("active").asBoolean()).isTrue();
        assertThat(master.get("busyRequestId").asText()).isEqualTo(first.toString());
        assertThat(master.get("busyStatus").asText()).isEqualTo("DRAFT");
        assertThat(staffEntry(staff, org.userId("GUARD")).get("busyRequestId").asText()).isEqualTo(first.toString());
        JsonNode medic = staffEntry(staff, org.userId("MEDIC"));
        assertThat(medic.get("active").asBoolean()).isFalse();
        assertThat(isAbsent(medic.path("busyRequestId"))).isTrue();

        JsonNode ownStaff = body(getJson(org.as("DISPATCHER"), url(first, "/staff")).andExpect(status().isOk()));
        assertThat(isAbsent(staffEntry(ownStaff, org.userId("CARAVAN_MASTER")).path("busyRequestId"))).isTrue();
        // Просмотр не меняет назначений (постусловие 2 UC-10).
        assertThat(count("select count(*) from trip_crew_member where request_id = ?", second)).isZero();
    }

    @Test
    @DisplayName("INT-105 / UC-10, FR-11, FR-24 — общий справочник сотрудников /api/staff: полевые роли только своей "
            + "организации с занятостью на любом активном рейсе")
    void staffDirectoryShowsOwnOrganizationOnly() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        saveTeam(org, requestId, coreTeam(org)).andExpect(status().isOk());

        JsonNode staff = body(getJson(org.as("DISPATCHER"), "/api/staff").andExpect(status().isOk()));

        assertThat(staff).hasSize(count("select count(*) from app_user where organization_id = ? "
                + "and role in ('CARAVAN_MASTER', 'GUARD', 'MEDIC')", org.id()));
        for (JsonNode member : staff) {
            assertThat(jdbc.queryForObject("select organization_id from app_user where id = ?", UUID.class,
                    UUID.fromString(member.get("id").asText()))).isEqualTo(org.id());
        }
        JsonNode master = staffEntry(staff, org.userId("CARAVAN_MASTER"));
        assertThat(master.get("busyRequestId").asText()).isEqualTo(requestId.toString());
        assertThat(master.get("busyStatus").asText()).isEqualTo("DRAFT");
        assertThat(isAbsent(staffEntry(staff, org.userId("MEDIC")).path("busyRequestId"))).isTrue();
    }

    @ParameterizedTest(name = "[{index}] {0} под {1} → {2}")
    @CsvSource({
            "STAFF_DIRECTORY, WAREHOUSE_KEEPER, 403, ACCESS_DENIED",
            "STAFF_DIRECTORY, CARAVAN_MASTER, 403, ACCESS_DENIED",
            "STAFF_DIRECTORY, SUPERUSER, 403, ACCESS_DENIED",
            "STAFF_DIRECTORY, ANONYMOUS, 401, UNAUTHENTICATED",
            "REQUEST_STAFF, WAREHOUSE_KEEPER, 403, ACCESS_DENIED",
            "REQUEST_STAFF, GUARD, 403, ACCESS_DENIED",
            "REQUEST_STAFF, SUPERUSER, 403, ACCESS_DENIED",
            "REQUEST_STAFF, ANONYMOUS, 401, UNAUTHENTICATED"
    })
    @DisplayName("INT-106 / UC-10, FR-11, FR-26 — список сотрудников доступен только диспетчеру: другая роль — 403, "
            + "без сессии — 401")
    void staffListIsDispatcherOnly(String endpoint, String role, int expectedStatus, String code) throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        String target = endpoint.equals("STAFF_DIRECTORY") ? "/api/staff" : url(requestId, "/staff");

        JsonNode error = body(getJson(sessionOf(org, role), target).andExpect(status().is(expectedStatus)));

        assertThat(error.get("code").asText()).isEqualTo(code);
    }

    // ================================================================== команда (UC-9, FR-9, FR-10)

    @Test
    @DisplayName("INT-107 / UC-9, FR-9 — назначение команды: караван-мастер, ведущий и дополнительный охранник, медик; "
            + "состав сохранён в trip_crew_member, обязательных ролей не осталось, событие TRIP_CREW_CHANGED в аудите")
    void teamIsSaved() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        UUID extraGuard = createStaff(org, "GUARD", unique("guar"));
        List<Map<String, Object>> team = List.of(
                member("CARAVAN_MASTER", org.userId("CARAVAN_MASTER"), false),
                member("GUARD", org.userId("GUARD"), false),
                member("GUARD", extraGuard, true),
                member("MEDIC", org.userId("MEDIC"), false));

        JsonNode saved = body(saveTeam(org, requestId, team).andExpect(status().isOk()));

        assertThat(saved.get("missingRoles")).isEmpty();
        assertThat(saved.get("crew")).hasSize(4);
        saved.get("crew").forEach(crewMember -> {
            assertThat(crewMember.get("active").asBoolean()).isTrue();
            assertThat(crewMember.get("name").asText()).isNotBlank();
        });
        assertThat(jdbc.queryForList(CREW_SQL, String.class, requestId)).containsExactlyInAnyOrder(
                "CARAVAN_MASTER:" + org.userId("CARAVAN_MASTER") + ":false",
                "GUARD:" + org.userId("GUARD") + ":false",
                "GUARD:" + extraGuard + ":true",
                "MEDIC:" + org.userId("MEDIC") + ":false");
        assertThat(audits(org, "TRIP_CREW_CHANGED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-108 / UC-2, UC-9, FR-9, FR-10 — неполная команда сохраняется с перечнем незаполненных ролей, "
            + "а перевод рейса в READY блокируется (409), статус остаётся DRAFT")
    void partialTeamBlocksReadiness() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);

        JsonNode saved = body(saveTeam(org, requestId,
                List.of(member("CARAVAN_MASTER", org.userId("CARAVAN_MASTER"), false))).andExpect(status().isOk()));

        assertThat(texts(saved.get("missingRoles"))).contains("GUARD").doesNotContain("CARAVAN_MASTER");
        assertThat(count("select count(*) from trip_crew_member where request_id = ?", requestId)).isEqualTo(1);

        JsonNode error = body(postJson(org.as("DISPATCHER"), url(requestId, "/status"),
                Map.of("targetStatus", "READY", "reason", "Попытка выпуска")).andExpect(status().isConflict()));
        assertThat(error.get("message").asText()).contains("Назначьте обязательные роли");
        assertThat(statusOf(org, requestId)).isEqualTo("DRAFT");
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"TWO_LEAD_GUARDS", "TWO_MASTERS", "EXTRA_FLAG_ON_MEDIC", "DUPLICATE_USER", "NULL_USER",
            "NULL_ROLE", "NULL_ASSIGNMENT"})
    @DisplayName("INT-109 / UC-9, FR-9 — некорректный состав назначений (две ведущие роли, доп. место не охраннику, "
            + "дубль сотрудника, пустые поля) отклоняется с 400; сохранённая команда не меняется")
    void invalidTeamStructureIsRejected(String kase) throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        saveTeam(org, requestId, List.of(member("CARAVAN_MASTER", org.userId("CARAVAN_MASTER"), false)))
                .andExpect(status().isOk());
        List<String> before = jdbc.queryForList(CREW_SQL, String.class, requestId);
        Map<String, Object> master = member("CARAVAN_MASTER", org.userId("CARAVAN_MASTER"), false);
        Map<String, Object> guard = member("GUARD", org.userId("GUARD"), false);
        List<Map<String, Object>> team = switch (kase) {
            case "TWO_LEAD_GUARDS" -> List.of(master, guard,
                    member("GUARD", createStaff(org, "GUARD", unique("guar")), false));
            case "TWO_MASTERS" -> List.of(master, guard,
                    member("CARAVAN_MASTER", createStaff(org, "CARAVAN_MASTER", unique("mast")), false));
            case "EXTRA_FLAG_ON_MEDIC" -> List.of(master, guard, member("MEDIC", org.userId("MEDIC"), true));
            case "DUPLICATE_USER" -> List.of(master, guard, member("GUARD", org.userId("GUARD"), true));
            case "NULL_USER" -> List.of(master, member("GUARD", null, false));
            case "NULL_ROLE" -> List.of(master, member(null, org.userId("GUARD"), false));
            case "NULL_ASSIGNMENT" -> Arrays.asList(master, null);
            default -> throw new IllegalArgumentException(kase);
        };

        JsonNode error = body(saveTeam(org, requestId, team).andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).isNotBlank();
        assertThat(jdbc.queryForList(CREW_SQL, String.class, requestId)).isEqualTo(before);
        assertThat(audits(org, "TRIP_CREW_CHANGED")).isEqualTo(1);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"DISPATCHER", "WAREHOUSE_KEEPER", "SUPERUSER", "ROLE_MISMATCH", "UNKNOWN_ROLE"})
    @DisplayName("INT-110 / UC-9, FR-9 — роль не из состава рейса (CARAVAN_MASTER, GUARD, MEDIC) или не совпадающая с "
            + "ролью сотрудника отклоняется с 400; команда не сохраняется")
    void roleOutsideCrewIsRejected(String kase) throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        Map<String, Object> invalid = switch (kase) {
            case "DISPATCHER" -> member("DISPATCHER", org.userId("DISPATCHER"), false);
            case "WAREHOUSE_KEEPER" -> member("WAREHOUSE_KEEPER", org.userId("WAREHOUSE_KEEPER"), false);
            case "SUPERUSER" -> member("SUPERUSER", org.userId("GUARD"), false);
            case "ROLE_MISMATCH" -> member("CARAVAN_MASTER", org.userId("GUARD"), false);
            case "UNKNOWN_ROLE" -> member("PILOT", org.userId("GUARD"), false);
            default -> throw new IllegalArgumentException(kase);
        };

        MvcResult result = saveTeam(org, requestId, List.of(invalid)).andExpect(status().isBadRequest()).andReturn();

        if (!PARSE_ERRORS.contains(kase)) {
            assertThat(body(result).get("message").asText()).isNotBlank();
        }
        assertThat(count("select count(*) from trip_crew_member where request_id = ?", requestId)).isZero();
        assertThat(audits(org, "TRIP_CREW_CHANGED")).isZero();
    }

    @Test
    @DisplayName("INT-111 / UC-9, UC-10, FR-9, FR-11 — сотрудник, уже назначенный на другой рейс в подготовке, "
            + "не назначается: 409, команда второго рейса не сохранена, команда первого не изменилась")
    void busyEmployeeIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID first = newRequest(org, 1000);
        UUID second = newRequest(org, 1000);
        saveTeam(org, first, coreTeam(org)).andExpect(status().isOk());
        List<String> firstCrew = jdbc.queryForList(CREW_SQL, String.class, first);
        UUID freeMaster = createStaff(org, "CARAVAN_MASTER", unique("mast"));

        JsonNode error = body(saveTeam(org, second, List.of(member("CARAVAN_MASTER", freeMaster, false),
                member("GUARD", org.userId("GUARD"), false))).andExpect(status().isConflict()));

        assertThat(error.get("message").asText()).contains("уже назначен на другой рейс");
        assertThat(count("select count(*) from trip_crew_member where request_id = ?", second)).isZero();
        assertThat(jdbc.queryForList(CREW_SQL, String.class, first)).isEqualTo(firstCrew);
    }

    @Test
    @DisplayName("INT-112 / UC-9, UC-10, FR-9, FR-11, FR-30 — неактивный сотрудник: уже назначенный перестаёт закрывать "
            + "роль (active=false, роль снова в missingRoles), повторное назначение отклоняется с 400")
    void inactiveEmployeeIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        saveTeam(org, requestId, coreTeam(org)).andExpect(status().isOk());
        List<String> before = jdbc.queryForList(CREW_SQL, String.class, requestId);

        postJson(org.as("DISPATCHER"), "/api/users/" + org.userId("GUARD") + "/deactivate", Map.of())
                .andExpect(status().isOk());

        JsonNode team = preparation(org, requestId).get("team");
        JsonNode guard = null;
        for (JsonNode crewMember : team.get("crew")) {
            if (crewMember.get("userId").asText().equals(org.userId("GUARD").toString())) {
                guard = crewMember;
            }
        }
        assertThat(guard).isNotNull();
        assertThat(guard.get("active").asBoolean()).isFalse();
        assertThat(texts(team.get("missingRoles"))).contains("GUARD");

        JsonNode error = body(saveTeam(org, requestId, coreTeam(org)).andExpect(status().isBadRequest()));
        assertThat(error.get("message").asText()).contains("недоступен");
        assertThat(jdbc.queryForList(CREW_SQL, String.class, requestId)).isEqualTo(before);
    }

    @Test
    @DisplayName("INT-113 / UC-9, FR-9, FR-24 — сотрудник чужой организации не назначается: 400, команда не сохранена")
    void foreignEmployeeIsRejected() throws Exception {
        TestOrg org = newOrganization();
        TestOrg other = newOrganization();
        UUID requestId = newRequest(org, 1000);

        JsonNode error = body(saveTeam(org, requestId, List.of(
                member("CARAVAN_MASTER", org.userId("CARAVAN_MASTER"), false),
                member("GUARD", other.userId("GUARD"), false))).andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).contains("недоступен");
        assertThat(count("select count(*) from trip_crew_member where request_id = ?", requestId)).isZero();
        assertThat(count("select count(*) from trip_crew_member where user_id = ?", other.userId("GUARD"))).isZero();
    }

    @Test
    @DisplayName("INT-114 / UC-9, UC-10, FR-9, FR-11 — повторное сохранение заменяет команду целиком: снятый сотрудник "
            + "исчезает из trip_crew_member и освобождается для других рейсов")
    void teamIsReplaced() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        UUID otherRequest = newRequest(org, 1000);
        saveTeam(org, requestId, coreTeam(org)).andExpect(status().isOk());
        UUID newGuard = createStaff(org, "GUARD", unique("guar"));

        JsonNode saved = body(saveTeam(org, requestId, List.of(
                member("CARAVAN_MASTER", org.userId("CARAVAN_MASTER"), false),
                member("GUARD", newGuard, false),
                member("MEDIC", org.userId("MEDIC"), false))).andExpect(status().isOk()));

        assertThat(texts(saved.get("crew"), "userId")).containsExactlyInAnyOrder(
                org.userId("CARAVAN_MASTER").toString(), newGuard.toString(), org.userId("MEDIC").toString());
        assertThat(jdbc.queryForList(CREW_SQL, String.class, requestId)).containsExactlyInAnyOrder(
                "CARAVAN_MASTER:" + org.userId("CARAVAN_MASTER") + ":false",
                "GUARD:" + newGuard + ":false",
                "MEDIC:" + org.userId("MEDIC") + ":false");
        JsonNode staff = body(getJson(org.as("DISPATCHER"), url(otherRequest, "/staff")).andExpect(status().isOk()));
        assertThat(isAbsent(staffEntry(staff, org.userId("GUARD")).path("busyRequestId"))).isTrue();
        assertThat(staffEntry(staff, newGuard).get("busyRequestId").asText()).isEqualTo(requestId.toString());
        assertThat(audits(org, "TRIP_CREW_CHANGED")).isEqualTo(2);
    }

    // ================================================================== общие ограничения записи

    @ParameterizedTest(name = "[{index}] {0} в статусе {1}")
    @CsvSource({
            "team, CANCELLED",
            "manifest, CANCELLED",
            "supplies, CANCELLED",
            "team, EN_ROUTE",
            "manifest, EN_ROUTE",
            "supplies, EN_ROUTE"
    })
    @DisplayName("INT-115 / UC-9, UC-11, UC-13, FR-9, FR-12 — команда, манифест и резерв припасов меняются только на "
            + "этапе подготовки (DRAFT/READY): иначе 409, сохранённые данные не меняются")
    void preparationIsLockedOutsideDraftAndReady(String endpoint, String requestStatus) throws Exception {
        TestOrg org = newOrganization();
        UUID requestId;
        if (requestStatus.equals("CANCELLED")) {
            requestId = newRequest(org, 1000);
            changeStatus(org.as("DISPATCHER"), requestId, "CANCELLED", "Заявка отменена");
        } else {
            requestId = readyRequest(org);
            depart(org, requestId);
        }
        List<String> before = snapshot(endpoint, requestId);
        MockHttpSession actor = endpoint.equals("team") ? org.as("DISPATCHER") : org.as("WAREHOUSE_KEEPER");

        JsonNode error = body(write(endpoint, actor, org, requestId).andExpect(status().isConflict()));

        assertThat(error.get("message").asText()).contains("этапе подготовки");
        assertThat(snapshot(endpoint, requestId)).isEqualTo(before);
        assertThat(statusOf(org, requestId)).isEqualTo(requestStatus);
    }

    @ParameterizedTest(name = "[{index}] {0} под {1} → {2}")
    @CsvSource({
            "team, WAREHOUSE_KEEPER, 403, ACCESS_DENIED",
            "team, CARAVAN_MASTER, 403, ACCESS_DENIED",
            "team, SUPERUSER, 403, ACCESS_DENIED",
            "manifest, DISPATCHER, 403, ACCESS_DENIED",
            "manifest, CARAVAN_MASTER, 403, ACCESS_DENIED",
            "supplies, DISPATCHER, 403, ACCESS_DENIED",
            "supplies, MEDIC, 403, ACCESS_DENIED",
            "receipts, DISPATCHER, 403, ACCESS_DENIED",
            "receipts, GUARD, 403, ACCESS_DENIED",
            "delivery, DISPATCHER, 403, ACCESS_DENIED",
            "delivery, WAREHOUSE_KEEPER, 403, ACCESS_DENIED",
            "team, ANONYMOUS, 401, UNAUTHENTICATED",
            "manifest, ANONYMOUS, 401, UNAUTHENTICATED",
            "supplies, ANONYMOUS, 401, UNAUTHENTICATED",
            "receipts, ANONYMOUS, 401, UNAUTHENTICATED",
            "delivery, ANONYMOUS, 401, UNAUTHENTICATED"
    })
    @DisplayName("INT-116 / UC-9, UC-11, UC-13, UC-14, FR-9, FR-12, FR-15, FR-26 — изменяющие операции подготовки "
            + "доступны только своей роли (команда — диспетчер, манифест и склад — кладовщик, доставка — караван-мастер): "
            + "иначе 403, без сессии 401; состояние не меняется")
    void preparationWritesRequireRole(String endpoint, String role, int expectedStatus, String code) throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);

        JsonNode error = body(write(endpoint, sessionOf(org, role), org, requestId)
                .andExpect(status().is(expectedStatus)));

        assertThat(error.get("code").asText()).isEqualTo(code);
        assertThat(count("select count(*) from trip_crew_member where request_id = ?", requestId)).isZero();
        assertThat(count("select count(*) from cargo_manifest where request_id = ?", requestId)).isZero();
        assertThat(count("select count(*) from trip_supply_reservation where request_id = ?", requestId)).isZero();
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();
        assertThat(count("select count(*) from supply_stock where organization_id = ?", org.id())).isZero();
        assertThat(statusOf(org, requestId)).isEqualTo("DRAFT");
    }

    // ================================================================== груз-манифест (UC-11, FR-12)

    @Test
    @DisplayName("INT-117 / UC-11, FR-12 — кладовщик сохраняет манифест: позиции по порядку с пломбами, поля очищены от "
            + "пробелов, событие CARGO_MANIFEST_SAVED; повторное сохранение заменяет позиции и примечание")
    void manifestIsSavedAndReplaced() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);

        JsonNode saved = body(putJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/manifest"), manifestBody("  Хрупкое  ",
                item("  Ящики с консервами ", 10, "шт", "ящик", "SEAL-A"),
                item("Канистры", 5, "л", "канистра", "SEAL-B"))).andExpect(status().isOk()));

        assertThat(saved.get("note").asText()).isEqualTo("Хрупкое");
        assertThat(saved.get("items")).hasSize(2);
        assertThat(saved.get("items").get(0).get("name").asText()).isEqualTo("Ящики с консервами");
        assertThat(saved.get("items").get(0).get("sealCode").asText()).isEqualTo("SEAL-A");
        assertThat(jdbc.queryForObject("select note from cargo_manifest where request_id = ?", String.class, requestId))
                .isEqualTo("Хрупкое");
        assertThat(jdbc.queryForList(MANIFEST_SQL, String.class, requestId))
                .containsExactly("1:Ящики с консервами:10:SEAL-A", "2:Канистры:5:SEAL-B");
        assertThat(preparation(org, requestId).get("manifest").get("items")).hasSize(2);
        assertThat(audits(org, "CARGO_MANIFEST_SAVED")).isEqualTo(1);

        putJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/manifest"),
                manifestBody(null, item("Патроны", 100, "шт", "цинк", "SEAL-C"))).andExpect(status().isOk());

        assertThat(jdbc.queryForList(MANIFEST_SQL, String.class, requestId)).containsExactly("1:Патроны:100:SEAL-C");
        assertThat(jdbc.queryForObject("select note from cargo_manifest where request_id = ?", String.class, requestId))
                .isEmpty();
        assertThat(audits(org, "CARGO_MANIFEST_SAVED")).isEqualTo(2);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"EMPTY_ITEMS", "NULL_ITEMS", "NULL_ITEM", "ZERO_QUANTITY", "NEGATIVE_QUANTITY",
            "NULL_QUANTITY", "QUANTITY_OVERFLOW", "FRACTIONAL_QUANTITY", "BLANK_NAME", "LONG_NAME", "LONG_UNIT",
            "BLANK_PACKAGING", "NULL_SEAL", "LONG_SEAL", "LONG_NOTE", "SECOND_ITEM_INVALID"})
    @DisplayName("INT-118 / UC-11, FR-12 — некорректный манифест (нет позиций, количество < 1 или не целое, пустые "
            + "обязательные поля, превышение длины, примечание > 2000) отклоняется с 400 и не сохраняется ни частично")
    void invalidManifestIsRejected(String kase) throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        Map<String, Object> valid = item("Ящики", 10, "шт", "ящик", "SEAL-1");
        Map<String, Object> manifest = switch (kase) {
            case "EMPTY_ITEMS" -> manifestBody("", List.of());
            case "NULL_ITEMS" -> manifestBody("", (List<Map<String, Object>>) null);
            case "NULL_ITEM" -> manifestBody("", Arrays.asList(valid, null));
            case "ZERO_QUANTITY" -> manifestBody("", item("Ящики", 0, "шт", "ящик", "SEAL-1"));
            case "NEGATIVE_QUANTITY" -> manifestBody("", item("Ящики", -5, "шт", "ящик", "SEAL-1"));
            case "NULL_QUANTITY" -> manifestBody("", item("Ящики", null, "шт", "ящик", "SEAL-1"));
            case "QUANTITY_OVERFLOW" -> manifestBody("", itemWithQuantity(2_147_483_648L));
            case "FRACTIONAL_QUANTITY" -> manifestBody("", itemWithQuantity(1.5));
            case "BLANK_NAME" -> manifestBody("", item("   ", 10, "шт", "ящик", "SEAL-1"));
            case "LONG_NAME" -> manifestBody("", item("Я".repeat(256), 10, "шт", "ящик", "SEAL-1"));
            case "LONG_UNIT" -> manifestBody("", item("Ящики", 10, "u".repeat(33), "ящик", "SEAL-1"));
            case "BLANK_PACKAGING" -> manifestBody("", item("Ящики", 10, "шт", "", "SEAL-1"));
            case "NULL_SEAL" -> manifestBody("", item("Ящики", 10, "шт", "ящик", null));
            case "LONG_SEAL" -> manifestBody("", item("Ящики", 10, "шт", "ящик", "S".repeat(65)));
            case "LONG_NOTE" -> manifestBody("н".repeat(2001), valid);
            case "SECOND_ITEM_INVALID" -> manifestBody("", valid, item("Канистры", 0, "шт", "канистра", "SEAL-1"));
            default -> throw new IllegalArgumentException(kase);
        };

        MvcResult result = putJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/manifest"), manifest)
                .andExpect(status().isBadRequest()).andReturn();

        if (!PARSE_ERRORS.contains(kase)) {
            assertThat(body(result).get("message").asText()).isNotBlank();
        }
        assertThat(count("select count(*) from cargo_manifest where request_id = ?", requestId)).isZero();
        assertThat(count("select count(*) from cargo_manifest_item where request_id = ?", requestId)).isZero();
        assertThat(audits(org, "CARGO_MANIFEST_SAVED")).isZero();
    }

    @Test
    @DisplayName("INT-119 / UC-11, FR-12 — граничные допустимые значения манифеста принимаются: количество 1 и "
            + "2147483647, наименование и упаковка 255, единица 32, пломба 64, примечание 2000 символов")
    void manifestBoundaryValuesAreAccepted() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        // Наименование длиной 255 с окружающими пробелами: длина проверяется после очистки.
        String name = "  " + "Я".repeat(255) + "  ";

        JsonNode saved = body(putJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/manifest"), manifestBody(
                "н".repeat(2000),
                item(name, 1, "u".repeat(32), "п".repeat(255), "S".repeat(64)),
                item("Канистры", Integer.MAX_VALUE, "шт", "канистра", "SEAL-1"))).andExpect(status().isOk()));

        assertThat(saved.get("items").get(0).get("name").asText()).hasSize(255);
        assertThat(saved.get("items").get(1).get("quantity").asInt()).isEqualTo(Integer.MAX_VALUE);
        Map<String, Object> first = jdbc.queryForMap("""
                select char_length(name) as name_len, quantity, char_length(unit) as unit_len,
                       char_length(packaging) as packaging_len, char_length(seal_code) as seal_len
                from cargo_manifest_item where request_id = ? and position = 1""", requestId);
        assertThat(((Number) first.get("name_len")).intValue()).isEqualTo(255);
        assertThat(((Number) first.get("quantity")).intValue()).isEqualTo(1);
        assertThat(((Number) first.get("unit_len")).intValue()).isEqualTo(32);
        assertThat(((Number) first.get("packaging_len")).intValue()).isEqualTo(255);
        assertThat(((Number) first.get("seal_len")).intValue()).isEqualTo(64);
        assertThat(count("select quantity from cargo_manifest_item where request_id = ? and position = 2", requestId))
                .isEqualTo(Integer.MAX_VALUE);
        assertThat(count("select char_length(note) from cargo_manifest where request_id = ?", requestId))
                .isEqualTo(2000);
    }

    // ================================================================== припасы (UC-13)

    @Test
    @DisplayName("INT-120 / UC-13 — приём припасов на склад кладовщиком: поступления суммируются в supply_stock, "
            + "доступный остаток растёт, событие SUPPLY_STOCK_RECEIVED на каждое поступление")
    void stockReceiptsAccumulate() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);

        JsonNode afterFirst = receipt(org, requestId, "WATER", 30);
        assertThat(afterFirst).hasSize(5);
        assertThat(balance(afterFirst, "WATER").get("available").asLong()).isEqualTo(30);
        JsonNode afterSecond = receipt(org, requestId, "WATER", 20);

        assertThat(balance(afterSecond, "WATER").get("available").asLong()).isEqualTo(50);
        assertThat(balance(afterSecond, "WATER").get("reserved").asInt()).isZero();
        assertThat(balance(afterSecond, "FOOD").get("available").asLong()).isZero();
        assertThat(jdbc.queryForObject("select quantity from supply_stock where organization_id = ? and kind = 'WATER'",
                Long.class, org.id())).isEqualTo(50L);
        assertThat(count("select count(*) from trip_supply_reservation where request_id = ?", requestId)).isZero();
        assertThat(audits(org, "SUPPLY_STOCK_RECEIVED")).isEqualTo(2);
    }

    @Test
    @DisplayName("INT-121 / UC-13 — резерв припасов: нулевые строки не сохраняются, резерв уменьшает доступный остаток "
            + "для других рейсов, склад не списывается, повторный резерв заменяет прежний, пустой — снимает его")
    void suppliesAreReserved() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        UUID otherRequest = newRequest(org, 1000);
        receipt(org, requestId, "WATER", 50);
        receipt(org, requestId, "FOOD", 20);

        JsonNode balances = body(reserve(org, requestId, List.of(line("WATER", 10), line("FOOD", 0)))
                .andExpect(status().isOk()));

        assertThat(balance(balances, "WATER").get("reserved").asInt()).isEqualTo(10);
        assertThat(balance(balances, "WATER").get("available").asLong()).isEqualTo(40);
        assertThat(balance(balances, "FOOD").get("reserved").asInt()).isZero();
        assertThat(balance(balances, "FOOD").get("available").asLong()).isEqualTo(20);
        assertThat(jdbc.queryForList(SUPPLIES_SQL, String.class, requestId)).containsExactly("WATER:10");
        JsonNode otherView = body(getJson(org.as("WAREHOUSE_KEEPER"), url(otherRequest, "/preparation"))
                .andExpect(status().isOk()));
        assertThat(balance(otherView.get("supplies"), "WATER").get("available").asLong()).isEqualTo(40);
        assertThat(jdbc.queryForObject("select quantity from supply_stock where organization_id = ? and kind = 'WATER'",
                Long.class, org.id())).isEqualTo(50L);

        JsonNode replaced = body(reserve(org, requestId, List.of(line("WATER", 15))).andExpect(status().isOk()));

        assertThat(balance(replaced, "WATER").get("reserved").asInt()).isEqualTo(15);
        assertThat(balance(replaced, "WATER").get("available").asLong()).isEqualTo(35);
        assertThat(jdbc.queryForList(SUPPLIES_SQL, String.class, requestId)).containsExactly("WATER:15");
        assertThat(audits(org, "TRIP_SUPPLIES_RESERVED")).isEqualTo(2);

        JsonNode cleared = body(reserve(org, requestId, List.of()).andExpect(status().isOk()));

        assertThat(balance(cleared, "WATER").get("reserved").asInt()).isZero();
        assertThat(balance(cleared, "WATER").get("available").asLong()).isEqualTo(50);
        assertThat(count("select count(*) from trip_supply_reservation where request_id = ?", requestId)).isZero();
        assertThat(audits(org, "TRIP_SUPPLIES_RESERVED")).isEqualTo(3);
    }

    @Test
    @DisplayName("INT-122 / UC-13 — нехватка запасов (в том числе категории, которой нет на складе): 409 с недостающей "
            + "позицией, резерв не меняется даже частично")
    void shortageRejectsWholeReservation() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        receipt(org, requestId, "WATER", 50);
        receipt(org, requestId, "FOOD", 5);
        reserve(org, requestId, List.of(line("WATER", 10))).andExpect(status().isOk());

        JsonNode shortage = body(reserve(org, requestId, List.of(line("WATER", 20), line("FOOD", 10)))
                .andExpect(status().isConflict()));
        assertThat(shortage.get("message").asText()).contains("Еда").contains("доступно 5");
        assertThat(jdbc.queryForList(SUPPLIES_SQL, String.class, requestId)).containsExactly("WATER:10");

        JsonNode absent = body(reserve(org, requestId, List.of(line("AMMUNITION", 1)))
                .andExpect(status().isConflict()));
        assertThat(absent.get("message").asText()).contains("Боеприпасы").contains("доступно 0");
        assertThat(jdbc.queryForList(SUPPLIES_SQL, String.class, requestId)).containsExactly("WATER:10");
        assertThat(audits(org, "TRIP_SUPPLIES_RESERVED")).isEqualTo(1);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"RESERVE_DUPLICATE_KIND", "RESERVE_NEGATIVE", "RESERVE_NULL_KIND", "RESERVE_NULL_QUANTITY",
            "RESERVE_UNKNOWN_KIND", "RESERVE_FRACTIONAL_QUANTITY", "RECEIPT_ZERO", "RECEIPT_NEGATIVE",
            "RECEIPT_NULL_KIND", "RECEIPT_NULL_QUANTITY"})
    @DisplayName("INT-123 / UC-13 — некорректные строки припасов отклоняются с 400: дубль категории, отрицательное, "
            + "пустое или дробное количество в резерве, неположительное поступление на склад; склад и резерв не меняются")
    void invalidSupplyLinesAreRejected(String kase) throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        receipt(org, requestId, "WATER", 50);
        String receipts = url(requestId, "/supplies/receipts");
        ResultActions call = switch (kase) {
            case "RESERVE_DUPLICATE_KIND" -> reserve(org, requestId, List.of(line("WATER", 1), line("WATER", 2)));
            case "RESERVE_NEGATIVE" -> reserve(org, requestId, List.of(line("WATER", -1)));
            case "RESERVE_NULL_KIND" -> reserve(org, requestId, List.of(line(null, 1)));
            case "RESERVE_NULL_QUANTITY" -> reserve(org, requestId, List.of(line("WATER", null)));
            case "RESERVE_UNKNOWN_KIND" -> reserve(org, requestId, List.of(line("GASOLINE", 1)));
            case "RESERVE_FRACTIONAL_QUANTITY" -> reserve(org, requestId,
                    List.of(Map.<String, Object>of("kind", "WATER", "quantity", 1.5)));
            case "RECEIPT_ZERO" -> postJson(org.as("WAREHOUSE_KEEPER"), receipts, line("WATER", 0));
            case "RECEIPT_NEGATIVE" -> postJson(org.as("WAREHOUSE_KEEPER"), receipts, line("WATER", -5));
            case "RECEIPT_NULL_KIND" -> postJson(org.as("WAREHOUSE_KEEPER"), receipts, line(null, 5));
            case "RECEIPT_NULL_QUANTITY" -> postJson(org.as("WAREHOUSE_KEEPER"), receipts, line("WATER", null));
            default -> throw new IllegalArgumentException(kase);
        };

        MvcResult result = call.andExpect(status().isBadRequest()).andReturn();

        if (!PARSE_ERRORS.contains(kase)) {
            assertThat(body(result).get("message").asText()).isNotBlank();
        }
        assertThat(count("select count(*) from trip_supply_reservation where request_id = ?", requestId)).isZero();
        assertThat(jdbc.queryForList("select kind || ':' || quantity::text from supply_stock where organization_id = ?",
                String.class, org.id())).containsExactly("WATER:50");
    }

    @Test
    @DisplayName("INT-124 / UC-9, UC-10, UC-13, FR-11 — отмена рейса освобождает его команду и резерв припасов: "
            + "до отмены второй рейс получает 409, после — назначает тех же сотрудников и резервирует весь остаток")
    void cancellationReleasesStaffAndSupplies() throws Exception {
        TestOrg org = newOrganization();
        UUID first = newRequest(org, 1000);
        UUID second = newRequest(org, 1000);
        saveTeam(org, first, coreTeam(org)).andExpect(status().isOk());
        receipt(org, first, "WATER", 50);
        reserve(org, first, List.of(line("WATER", 50))).andExpect(status().isOk());
        saveTeam(org, second, coreTeam(org)).andExpect(status().isConflict());
        reserve(org, second, List.of(line("WATER", 1))).andExpect(status().isConflict());

        changeStatus(org.as("DISPATCHER"), first, "CANCELLED", "Рейс отменён заказчиком");

        JsonNode staff = body(getJson(org.as("DISPATCHER"), url(second, "/staff")).andExpect(status().isOk()));
        assertThat(isAbsent(staffEntry(staff, org.userId("GUARD")).path("busyRequestId"))).isTrue();
        saveTeam(org, second, coreTeam(org)).andExpect(status().isOk());
        JsonNode balances = body(reserve(org, second, List.of(line("WATER", 50))).andExpect(status().isOk()));
        assertThat(balance(balances, "WATER").get("reserved").asInt()).isEqualTo(50);
        assertThat(balance(balances, "WATER").get("available").asLong()).isZero();
        assertThat(jdbc.queryForList(SUPPLIES_SQL, String.class, second)).containsExactly("WATER:50");
        assertThat(count("select count(*) from trip_crew_member where request_id = ?", second)).isEqualTo(2);
        // Данные отменённого рейса сохраняются для истории, но больше не учитываются.
        assertThat(jdbc.queryForList(SUPPLIES_SQL, String.class, first)).containsExactly("WATER:50");
    }

    // ================================================================== подтверждение доставки (UC-14, FR-15)

    @Test
    @DisplayName("INT-125 / UC-14, FR-15, FR-18 — доставка с повреждённой и несовпадающей пломбой фиксируется: 200, "
            + "sealMatches=false, статус DELIVERED, причина в истории статусов, событие DELIVERY_CONFIRMED")
    void deliveryWithSealDiscrepancyIsRecorded() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        UUID eventId = UUID.randomUUID();
        Map<String, Object> delivery = deliveryBody(eventId, "SEAL-BROKEN", false);
        delivery.put("recipient", "  Склад Novac  ");
        delivery.put("note", "Пломба сорвана");

        JsonNode saved = body(postJson(master(org, requestId), url(requestId, "/delivery"), delivery)
                .andExpect(status().isOk()));

        UUID masterId = jdbc.queryForObject("select user_id from trip_crew_member where request_id = ? "
                + "and role = 'CARAVAN_MASTER'", UUID.class, requestId);
        assertThat(saved.get("eventId").asText()).isEqualTo(eventId.toString());
        assertThat(saved.get("actorId").asText()).isEqualTo(String.valueOf(masterId));
        assertThat(saved.get("sealCode").asText()).isEqualTo("SEAL-BROKEN");
        assertThat(saved.get("sealIntact").asBoolean()).isFalse();
        assertThat(saved.get("sealMatches").asBoolean()).isFalse();
        assertThat(saved.get("recipient").asText()).isEqualTo("Склад Novac");
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        Map<String, Object> row = jdbc.queryForMap("select seal_code, seal_intact, seal_matches, recipient, note "
                + "from delivery_confirmation where request_id = ?", requestId);
        assertThat(row).containsEntry("seal_code", "SEAL-BROKEN").containsEntry("seal_intact", false)
                .containsEntry("seal_matches", false).containsEntry("recipient", "Склад Novac")
                .containsEntry("note", "Пломба сорвана");
        assertThat(jdbc.queryForObject("select reason from request_status_history where request_id = ? "
                + "and to_status = 'DELIVERED'", String.class, requestId)).contains("расхождение");
        assertThat(preparation(org, requestId).get("delivery").get("sealMatches").asBoolean()).isFalse();
        assertThat(audits(org, "DELIVERY_CONFIRMED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-126 / UC-14, FR-15, FR-24 — караван-мастер, не назначенный на рейс, не подтверждает доставку: 403, "
            + "рейс остаётся EN_ROUTE, подтверждение не сохранено")
    void deliveryByAnotherMasterIsForbidden() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        String login = unique("mast");
        createStaff(org, "CARAVAN_MASTER", login);
        MockHttpSession otherMaster = login(login, PASSWORD);

        JsonNode error = body(postJson(otherMaster, url(requestId, "/delivery"),
                deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true)).andExpect(status().isForbidden()));

        assertThat(error.get("code").asText()).isEqualTo("ACCESS_DENIED");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();
        assertThat(audits(org, "DELIVERY_CONFIRMED")).isZero();
    }

    @Test
    @DisplayName("INT-127 / UC-14, FR-15, FR-18 — доставка отклоняется с 409: рейс не в пути (READY) и eventId, уже "
            + "использованный доставкой другого рейса; статус не меняется, подтверждение не сохранено")
    void deliveryOutsideEnRouteIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID delivered = readyRequest(org);
        depart(org, delivered);
        UUID usedEventId = UUID.randomUUID();
        postJson(master(org, delivered), url(delivered, "/delivery"), deliveryBody(usedEventId, DEFAULT_SEAL, true))
                .andExpect(status().isOk());
        UUID requestId = readyRequest(org);

        JsonNode error = body(postJson(master(org, requestId), url(requestId, "/delivery"),
                deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true)).andExpect(status().isConflict()));

        assertThat(error.get("message").asText()).contains("в пути");
        assertThat(statusOf(org, requestId)).isEqualTo("READY");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();

        depart(org, requestId);
        JsonNode reused = body(postJson(master(org, requestId), url(requestId, "/delivery"),
                deliveryBody(usedEventId, DEFAULT_SEAL, true)).andExpect(status().isConflict()));

        assertThat(reused.get("message").asText()).contains("уже использован");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();
        assertThat(jdbc.queryForObject("select request_id from delivery_confirmation where event_id = ?", UUID.class,
                usedEventId)).isEqualTo(delivered);
        assertThat(audits(org, "DELIVERY_CONFIRMED")).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-128 / UC-11, UC-14, FR-12, FR-15 — доставка рейса без груз-манифеста отклоняется с 409 (рейс, "
            + "начатый до V8): статус EN_ROUTE, подтверждение не сохранено; кладовщик один раз дополняет манифест "
            + "унаследованного рейса (повтор — 409), после чего доставка принимается")
    void deliveryWithoutManifestIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        // Рейс без манифеста в пути возможен только как унаследованный (legacy_in_progress из миграции V8):
        // через REST выход без манифеста заблокирован, поэтому состояние задаётся напрямую.
        jdbc.update("update caravan_request set status = 'EN_ROUTE', legacy_in_progress = true where id = ?", requestId);
        saveTeam(org, requestId, List.of(member("CARAVAN_MASTER", org.userId("CARAVAN_MASTER"), false)))
                .andExpect(status().isOk());

        JsonNode error = body(postJson(org.as("CARAVAN_MASTER"), url(requestId, "/delivery"),
                deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true)).andExpect(status().isConflict()));

        assertThat(error.get("message").asText()).contains("манифест");
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isZero();

        // Унаследованному рейсу в пути манифест можно дополнить только один раз.
        putJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/manifest"),
                manifestBody("", item("Ящики", 3, "шт", "ящик", DEFAULT_SEAL))).andExpect(status().isOk());
        assertThat(jdbc.queryForList(MANIFEST_SQL, String.class, requestId)).containsExactly("1:Ящики:3:" + DEFAULT_SEAL);
        JsonNode again = body(putJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/manifest"),
                manifestBody("", item("Канистры", 7, "шт", "канистра", "SEAL-X"))).andExpect(status().isConflict()));
        assertThat(again.get("message").asText()).contains("этапе подготовки");
        assertThat(jdbc.queryForList(MANIFEST_SQL, String.class, requestId)).containsExactly("1:Ящики:3:" + DEFAULT_SEAL);

        JsonNode delivered = body(postJson(org.as("CARAVAN_MASTER"), url(requestId, "/delivery"),
                deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true)).andExpect(status().isOk()));
        assertThat(delivered.get("sealMatches").asBoolean()).isTrue();
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
        assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId)).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-129 / UC-14, FR-15 — некорректное подтверждение доставки (координаты вне диапазона, пустой "
            + "получатель, пустая или длинная пломба, нет состояния пломбы, идентификатора или времени события, "
            + "примечание > 2000) отклоняется с 400 без изменений; корректное затем принимается")
    void invalidDeliveryIsRejected() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = readyRequest(org);
        depart(org, requestId);
        MockHttpSession master = master(org, requestId);
        Map<String, Object> invalid = new LinkedHashMap<>();
        invalid.put("latitude:91", deliveryWith("latitude", 91.0));
        invalid.put("latitude:null", deliveryWith("latitude", null));
        invalid.put("longitude:-181", deliveryWith("longitude", -181.0));
        invalid.put("longitude:null", deliveryWith("longitude", null));
        invalid.put("recipient:blank", deliveryWith("recipient", "   "));
        invalid.put("recipient:null", deliveryWith("recipient", null));
        invalid.put("recipient:256", deliveryWith("recipient", "П".repeat(256)));
        invalid.put("sealCode:blank", deliveryWith("sealCode", " "));
        invalid.put("sealCode:65", deliveryWith("sealCode", "S".repeat(65)));
        invalid.put("sealIntact:null", deliveryWith("sealIntact", null));
        invalid.put("eventId:null", deliveryWith("eventId", null));
        invalid.put("deliveredAt:null", deliveryWith("deliveredAt", null));
        invalid.put("note:2001", deliveryWith("note", "н".repeat(2001)));

        for (Map.Entry<String, Object> kase : invalid.entrySet()) {
            JsonNode error = body(postJson(master, url(requestId, "/delivery"), kase.getValue())
                    .andExpect(status().isBadRequest()));
            assertThat(error.get("message").asText()).as(kase.getKey()).isNotBlank();
            assertThat(count("select count(*) from delivery_confirmation where request_id = ?", requestId))
                    .as(kase.getKey()).isZero();
        }
        assertThat(statusOf(org, requestId)).isEqualTo("EN_ROUTE");

        postJson(master, url(requestId, "/delivery"), deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true))
                .andExpect(status().isOk());
        assertThat(statusOf(org, requestId)).isEqualTo("DELIVERED");
    }

    // ================================================================== помощники

    private static String url(UUID requestId, String suffix) {
        return "/api/requests/" + requestId + suffix;
    }

    private MockHttpSession sessionOf(TestOrg org, String role) throws Exception {
        return switch (role) {
            case "ANONYMOUS" -> null;
            case "SUPERUSER" -> superuser();
            default -> org.as(role);
        };
    }

    private static Map<String, Object> member(String role, UUID userId, boolean extraGuard) {
        Map<String, Object> assignment = new LinkedHashMap<>();
        assignment.put("role", role);
        assignment.put("userId", userId == null ? null : userId.toString());
        assignment.put("extraGuard", extraGuard);
        return assignment;
    }

    /** Караван-мастер и ведущий охранник организации. */
    private static List<Map<String, Object>> coreTeam(TestOrg org) {
        return List.of(member("CARAVAN_MASTER", org.userId("CARAVAN_MASTER"), false),
                member("GUARD", org.userId("GUARD"), false));
    }

    private ResultActions saveTeam(TestOrg org, UUID requestId, List<Map<String, Object>> team) throws Exception {
        return putJson(org.as("DISPATCHER"), url(requestId, "/team"), team);
    }

    private static Map<String, Object> item(String name, Integer quantity, String unit, String packaging, String seal) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("quantity", quantity);
        item.put("unit", unit);
        item.put("packaging", packaging);
        item.put("sealCode", seal);
        return item;
    }

    /** Позиция с количеством произвольного JSON-типа (для проверки разбора тела). */
    private static Map<String, Object> itemWithQuantity(Object quantity) {
        Map<String, Object> item = item("Ящики", 1, "шт", "ящик", "SEAL-1");
        item.put("quantity", quantity);
        return item;
    }

    @SafeVarargs
    private static Map<String, Object> manifestBody(String note, Map<String, Object>... items) {
        return manifestBody(note, Arrays.asList(items));
    }

    private static Map<String, Object> manifestBody(String note, List<Map<String, Object>> items) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("items", items);
        manifest.put("note", note);
        return manifest;
    }

    private static Map<String, Object> line(String kind, Integer quantity) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("kind", kind);
        line.put("quantity", quantity);
        return line;
    }

    /** Поступление на склад под кладовщиком; ожидает 200 и возвращает балансы. */
    private JsonNode receipt(TestOrg org, UUID requestId, String kind, int quantity) throws Exception {
        return body(postJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/supplies/receipts"), line(kind, quantity))
                .andExpect(status().isOk()));
    }

    private ResultActions reserve(TestOrg org, UUID requestId, List<Map<String, Object>> lines) throws Exception {
        return putJson(org.as("WAREHOUSE_KEEPER"), url(requestId, "/supplies"), lines);
    }

    private static Map<String, Object> deliveryWith(String field, Object value) {
        Map<String, Object> delivery = deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true);
        delivery.put(field, value);
        return delivery;
    }

    /** Корректное тело изменяющей операции подготовки (для проверок доступа и статуса). */
    private ResultActions write(String endpoint, MockHttpSession session, TestOrg org, UUID requestId) throws Exception {
        return switch (endpoint) {
            case "team" -> putJson(session, url(requestId, "/team"), coreTeam(org));
            case "manifest" -> putJson(session, url(requestId, "/manifest"),
                    manifestBody("", item("Ящики", 1, "шт", "ящик", DEFAULT_SEAL)));
            case "supplies" -> putJson(session, url(requestId, "/supplies"), List.of(line("WATER", 1)));
            case "receipts" -> postJson(session, url(requestId, "/supplies/receipts"), line("WATER", 5));
            case "delivery" -> postJson(session, url(requestId, "/delivery"),
                    deliveryBody(UUID.randomUUID(), DEFAULT_SEAL, true));
            default -> throw new IllegalArgumentException("Неизвестная операция: " + endpoint);
        };
    }

    private List<String> snapshot(String endpoint, UUID requestId) {
        String sql = switch (endpoint) {
            case "team" -> CREW_SQL;
            case "manifest" -> MANIFEST_SQL;
            case "supplies" -> SUPPLIES_SQL;
            default -> throw new IllegalArgumentException("Неизвестная операция: " + endpoint);
        };
        return jdbc.queryForList(sql, String.class, requestId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private long audits(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }

    private static boolean isAbsent(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode();
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.get(field).asText()));
        return values;
    }

    private static JsonNode balance(JsonNode balances, String kind) {
        for (JsonNode line : balances) {
            if (line.get("kind").asText().equals(kind)) {
                return line;
            }
        }
        throw new AssertionError("Нет баланса для категории " + kind);
    }

    private static JsonNode staffEntry(JsonNode staff, UUID userId) {
        for (JsonNode member : staff) {
            if (member.get("id").asText().equals(userId.toString())) {
                return member;
            }
        }
        throw new AssertionError("Сотрудник " + userId + " не найден в списке");
    }
}

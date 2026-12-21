package com.karavany.db;

import com.karavany.testsupport.SharedContainers;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DB-01: миграции Flyway (TestPlan 5.2.1, DB-01; DC-4). Покрывает заявленный в tests/db/postgresql.sql
 * «DatabaseScriptsTest», которого не было в исходниках: Flyway с нуля на пустой PostgreSQL 16 (Testcontainers),
 * повторный migrate без изменений, проверка {@code flyway_schema_history} и обновление V10 → V11 на контрольных
 * данных (нормализация итогов риска, перенумерация дублей ord, CHECK-ограничения NOT VALID → VALIDATE).
 *
 * <p>Каждый тест создаёт собственную временную базу в общем контейнере PostgreSQL ({@link SharedContainers}) и
 * удаляет её после себя; база приложения {@code karavany} не затрагивается. psql-скрипты tests/db через JDBC не
 * запускаются: в них метакоманды psql — их кейсы DB-02…DB-59 выполняются через psql.
 */
class DatabaseScriptsTest {

    private static final String USER = SharedContainers.POSTGRES.getUsername();
    private static final String PASSWORD = SharedContainers.POSTGRES.getPassword();
    /** Организация «Архив (до мультиарендности)» из V4 — к ней привязаны контрольные заявки V10. */
    private static final String LEGACY_ORG = "dddddddd-0000-0000-0000-000000000001";
    private static final String PRIMM = "aaaaaaaa-0000-0000-0000-000000000002";
    private static final String NIPTON = "aaaaaaaa-0000-0000-0000-000000000003";
    private static final String NOVAC = "aaaaaaaa-0000-0000-0000-000000000004";
    private static final List<String> V11_CHECKS = List.of(
            "ck_caravan_request_risk_status", "ck_caravan_request_risk_score",
            "ck_caravan_request_cargo_value", "ck_route_segment_distance");

    private final List<String> createdDatabases = new ArrayList<>();

    @AfterEach
    void dropScratchDatabases() throws SQLException {
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            for (String database : createdDatabases) {
                statement.execute("drop database if exists " + database + " with (force)");
            }
        }
        createdDatabases.clear();
    }

    // ================================================================== DB-01: Flyway с нуля

    @Test
    @DisplayName("DB-01 / DB-01 (с нуля), FR-1, FR-3, DC-4: Flyway с нуля на пустой базе PostgreSQL 16 применяет все миграции (V1…V13) — "
            + "flyway_schema_history совпадает с файлами миграций, seed-данные и карта маршрутов на месте, ограничения V11 проверены (VALIDATED), validate проходит")
    void migratesFromScratch() throws Exception {
        ScratchDb db = newDatabase();
        Flyway flyway = flyway(db);
        List<String> expectedScripts = migrationScripts();
        List<String> expectedVersions = expectedScripts.stream().map(DatabaseScriptsTest::versionNumber)
                .map(String::valueOf).toList();
        int expectedCount = expectedScripts.size();

        MigrateResult result = flyway.migrate();

        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(expectedCount);
        assertThat(result.targetSchemaVersion).isEqualTo(expectedVersions.get(expectedVersions.size() - 1));
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(flyway.info().applied()).hasSize(expectedCount);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo(expectedVersions.get(expectedVersions.size() - 1));
        assertThatCode(flyway::validate).doesNotThrowAnyException();

        // flyway_schema_history: все успешные SQL-миграции в порядке версий, скрипты совпадают с файлами.
        List<Map<String, Object>> history = history(db);
        assertThat(history).hasSize(expectedCount);
        assertThat(history).allSatisfy(row -> {
            assertThat(row.get("success")).isEqualTo(true);
            assertThat(row.get("type")).isEqualTo("SQL");
            assertThat(row.get("checksum")).isNotNull();
            assertThat(row.get("installed_on")).isNotNull();
        });
        assertThat(history.stream().map(row -> (String) row.get("script")).toList())
                .containsExactlyElementsOf(expectedScripts);
        assertThat(history.stream().map(row -> (String) row.get("version")).toList())
                .containsExactlyElementsOf(expectedVersions);

        // Справочники из V2 и расширение карты V12/V13, суперпользователь из V7, архивная организация из V4.
        assertThat(db.jdbc().queryForObject("select count(*) from checkpoint", Integer.class)).isEqualTo(21);
        assertThat(db.jdbc().queryForObject("select count(*) from route", Integer.class)).isEqualTo(18);
        assertThat(db.jdbc().queryForObject("select count(*) from route_segment", Integer.class)).isEqualTo(44);
        assertThat(db.jdbc().queryForObject("select count(*) from checkpoint where map_x is not null and map_y is not null",
                Integer.class)).isEqualTo(21);
        assertThat(db.jdbc().queryForObject("select count(*) from checkpoint where code = 'CAMP_FORLORN_HOPE' "
                + "and map_x = 90 and map_y = 50", Integer.class)).isEqualTo(1);
        assertThat(db.jdbc().queryForObject("select count(*) from route where is_template and code like 'RT-%'",
                Integer.class)).isEqualTo(18);
        assertThat(db.jdbc().queryForObject("select max(substring(code from 4)::bigint) from route "
                + "where code ~ '^RT-[0-9]+$'", Long.class)).isEqualTo(18L);
        assertThat(db.jdbc().queryForObject("select last_value from route_code_seq", Long.class)).isEqualTo(18L);
        assertThat(db.jdbc().queryForObject("select count(*) from app_user where login = 'admin' and role = 'SUPERUSER'",
                Integer.class)).isEqualTo(1);
        assertThat(db.jdbc().queryForObject("select count(*) from organization where id = ?::uuid", Integer.class,
                LEGACY_ORG)).isEqualTo(1);

        // На чистых данных все CHECK из V11 проверены (VALIDATED), уникальность участков создана.
        Map<String, Boolean> validated = validatedChecks(db);
        assertThat(validated).containsEntry("ck_caravan_request_risk_status", true)
                .containsEntry("ck_caravan_request_risk_score", true)
                .containsEntry("ck_caravan_request_cargo_value", true)
                .containsEntry("ck_route_segment_distance", true);
        assertThat(db.jdbc().queryForObject("select count(*) from pg_constraint "
                + "where conname = 'uq_route_segment_route_ord'", Integer.class)).isEqualTo(1);
    }

    // ================================================================== DB-02: повторный migrate

    @Test
    @DisplayName("DB-01 / DB-01 (повтор), FR-3: повторный Flyway migrate на уже мигрированной базе ничего не выполняет — "
            + "migrationsExecuted = 0, flyway_schema_history не изменяется, validate проходит; новый экземпляр Flyway видит то же самое")
    void repeatedMigrateIsNoOp() throws Exception {
        ScratchDb db = newDatabase();
        Flyway flyway = flyway(db);
        int expectedCount = migrationScripts().size();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(expectedCount);
        List<Map<String, Object>> before = history(db);

        MigrateResult second = flyway.migrate();
        assertThat(second.success).isTrue();
        assertThat(second.migrationsExecuted).isZero();
        assertThat(history(db)).isEqualTo(before);
        assertThatCode(flyway::validate).doesNotThrowAnyException();

        // Повторный запуск новым экземпляром Flyway (как после перезапуска приложения) — тоже без миграций.
        MigrateResult third = flyway(db).migrate();
        assertThat(third.migrationsExecuted).isZero();
        assertThat(history(db)).isEqualTo(before);
        assertThat(history(db)).hasSize(expectedCount);
    }

    // ================================================================== DB-03: V10 → V11 на контрольных данных

    @Test
    @DisplayName("DB-01 / DB-01 (V10 → V11), DB-17, DB-21, UC-7, FR-1, FR-7: обновление V10 → V11 на контрольных данных — "
            + "risk_status/risk_score вне модели → «Н/Д» с очисткой рекомендации, дубли ord перенумерованы 1…3, "
            + "нарушающие CHECK созданы NOT VALID, новые нарушения отклоняются, после исправления VALIDATE проходит")
    void upgradesV10ToV11WithControlData() throws Exception {
        ScratchDb db = newDatabase();
        Flyway toV10 = flywayTo(db, "10");
        MigrateResult atTen = toV10.migrate();
        assertThat(atTen.success).isTrue();
        assertThat(atTen.migrationsExecuted).isEqualTo(10);
        assertThat(atTen.targetSchemaVersion).isEqualTo("10");
        assertThat(history(db)).hasSize(10);
        assertThat(validatedChecks(db)).as("ограничений V11 до миграции нет").isEmpty();
        assertThat(db.jdbc().queryForObject("select count(*) from pg_constraint where conname = "
                + "'uq_route_segment_route_ord'", Integer.class)).isZero();

        // Контрольные данные V10: заявки с итогами риска вне модели и отрицательной ценностью груза,
        // маршрут с повторяющимися ord и участок с нулевой длиной.
        UUID badStatus = UUID.fromString("10000000-0000-0000-0000-000000000001");
        UUID badScore = UUID.fromString("10000000-0000-0000-0000-000000000002");
        UUID badCargo = UUID.fromString("10000000-0000-0000-0000-000000000003");
        UUID valid = UUID.fromString("10000000-0000-0000-0000-000000000004");
        insertRequest(db, badStatus, 100, 150, "UNKNOWN", "Битая рекомендация");
        insertRequest(db, badScore, 100, 120, "OK", "Высокий риск");
        insertRequest(db, badCargo, -5, 50, "OK", "Средний риск");
        insertRequest(db, valid, 100, 40, "OK", "Низкий риск");

        UUID duplicateRoute = UUID.fromString("20000000-0000-0000-0000-000000000001");
        db.jdbc().update("insert into route (id, name, is_template, code) values (?::uuid, ?, true, ?)",
                duplicateRoute.toString(), "Контрольный маршрут V10", "RT-900");
        insertSegment(db, "21000000-0000-0000-0000-000000000001", duplicateRoute, 1, PRIMM, NIPTON, 10);
        insertSegment(db, "21000000-0000-0000-0000-000000000002", duplicateRoute, 1, NIPTON, NOVAC, 20);
        insertSegment(db, "21000000-0000-0000-0000-000000000003", duplicateRoute, 2, NOVAC, PRIMM, 30);

        UUID zeroRoute = UUID.fromString("20000000-0000-0000-0000-000000000002");
        db.jdbc().update("insert into route (id, name, is_template, code) values (?::uuid, ?, true, ?)",
                zeroRoute.toString(), "Маршрут с нулевым участком", "RT-901");
        insertSegment(db, "21000000-0000-0000-0000-000000000004", zeroRoute, 1, PRIMM, NOVAC, 0);

        // Миграция V11 на существующих данных (целевая версия 11 — предмет этого кейса; V12/V13 проверяются в других тестах).
        MigrateResult atEleven = flywayTo(db, "11").migrate();
        assertThat(atEleven.success).isTrue();
        assertThat(atEleven.migrationsExecuted).isEqualTo(1);
        assertThat(atEleven.targetSchemaVersion).isEqualTo("11");
        assertThat(history(db)).hasSize(11);

        // 1. Итоги риска вне модели → «Н/Д» (NA), балл и рекомендация очищены; корректные данные не тронуты.
        assertThat(risk(db, badStatus)).containsEntry("risk_status", "NA").containsEntry("risk_score", null)
                .containsEntry("recommendation", null);
        assertThat(risk(db, badScore)).containsEntry("risk_status", "NA").containsEntry("risk_score", null)
                .containsEntry("recommendation", null);
        assertThat(risk(db, badCargo)).containsEntry("risk_status", "OK").containsEntry("risk_score", 50)
                .containsEntry("recommendation", "Средний риск");
        assertThat(risk(db, valid)).containsEntry("risk_status", "OK").containsEntry("risk_score", 40)
                .containsEntry("recommendation", "Низкий риск");

        // 2. Повторы ord внутри маршрута устранены перенумерацией 1, 2, 3 с сохранением прежнего порядка.
        List<Integer> ords = db.jdbc().queryForList("select ord from route_segment where route_id = ?::uuid "
                + "order by ord", Integer.class, duplicateRoute.toString());
        assertThat(ords).containsExactly(1, 2, 3);
        List<Double> distances = db.jdbc().queryForList("select distance_km from route_segment "
                + "where route_id = ?::uuid order by ord", Double.class, duplicateRoute.toString());
        assertThat(distances).containsExactly(10.0, 20.0, 30.0);
        assertThat(db.jdbc().queryForObject("select count(*) from pg_constraint "
                + "where conname = 'uq_route_segment_route_ord'", Integer.class)).isEqualTo(1);

        // 3. Нарушающие строки остались (миграция их не удаляет): два CHECK созданы, но NOT VALID;
        //    проверяемые CHECK (risk_status, risk_score) уже VALIDATED на нормализованных данных.
        Map<String, Boolean> validated = validatedChecks(db);
        assertThat(validated).containsEntry("ck_caravan_request_risk_status", true)
                .containsEntry("ck_caravan_request_risk_score", true)
                .containsEntry("ck_caravan_request_cargo_value", false)
                .containsEntry("ck_route_segment_distance", false);

        // 4. Ограничения действуют для новых и изменяемых строк: нарушения отклоняются SQLSTATE 23514.
        assertCheckViolation(catchDataIntegrity(() -> insertRequest(db, UUID.randomUUID(), -1, 10, "OK", "x")),
                "ck_caravan_request_cargo_value");
        assertCheckViolation(catchDataIntegrity(() -> db.jdbc().update("update caravan_request set risk_status = 'BROKEN' "
                + "where id = ?::uuid", badStatus.toString())), "ck_caravan_request_risk_status");
        assertCheckViolation(catchDataIntegrity(() -> insertSegment(db, UUID.randomUUID().toString(), zeroRoute, 2,
                PRIMM, NOVAC, 0)), "ck_route_segment_distance");

        // 5. Исправление данных и VALIDATE: оба отложенных CHECK становятся проверенными.
        db.jdbc().update("update caravan_request set cargo_value_caps = 100 where id = ?::uuid", badCargo.toString());
        db.jdbc().update("update route_segment set distance_km = 5 where id = ?::uuid",
                "21000000-0000-0000-0000-000000000004");
        db.jdbc().execute("alter table caravan_request validate constraint ck_caravan_request_cargo_value");
        db.jdbc().execute("alter table route_segment validate constraint ck_route_segment_distance");
        assertThat(validatedChecks(db)).containsEntry("ck_caravan_request_cargo_value", true)
                .containsEntry("ck_route_segment_distance", true);

        // 6. Повторный migrate после V11 — без изменений; validate проходит на исправленной базе.
        MigrateResult again = flywayTo(db, "11").migrate();
        assertThat(again.migrationsExecuted).isZero();
        assertThatCode(flywayTo(db, "11")::validate).doesNotThrowAnyException();
    }

    // ================================================================== помощники

    private record ScratchDb(String name, String url, JdbcTemplate jdbc) {
    }

    private static Connection adminConnection() throws SQLException {
        return DriverManager.getConnection(SharedContainers.POSTGRES.getJdbcUrl(), USER, PASSWORD);
    }

    private ScratchDb newDatabase() throws SQLException {
        String name = "karavany_db01_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            statement.execute("create database " + name);
        }
        createdDatabases.add(name);
        String url = "jdbc:postgresql://" + SharedContainers.POSTGRES.getHost() + ":"
                + SharedContainers.POSTGRES.getMappedPort(5432) + "/" + name;
        return new ScratchDb(name, url, new JdbcTemplate(new DriverManagerDataSource(url, USER, PASSWORD)));
    }

    private static Flyway flyway(ScratchDb db) {
        return Flyway.configure().dataSource(db.url(), USER, PASSWORD).locations("classpath:db/migration").load();
    }

    private static Flyway flywayTo(ScratchDb db, String target) {
        return Flyway.configure().dataSource(db.url(), USER, PASSWORD).locations("classpath:db/migration")
                .target(target).load();
    }

    private static List<Map<String, Object>> history(ScratchDb db) {
        return db.jdbc().queryForList("select installed_rank, version, script, checksum, success, type, installed_on "
                + "from flyway_schema_history order by installed_rank");
    }

    /** Файлы миграций V*.sql из src/main/resources/db/migration в порядке номера версии. */
    private static List<String> migrationScripts() throws IOException {
        Path dir = Path.of("src", "main", "resources", "db", "migration");
        if (!Files.isDirectory(dir)) {
            dir = Path.of("backend", "src", "main", "resources", "db", "migration");
        }
        assertThat(dir).as("каталог миграций Flyway").isDirectory();
        Pattern version = Pattern.compile("^V(\\d+)__.*\\.sql$");
        try (var files = Files.list(dir)) {
            return files.map(path -> path.getFileName().toString())
                    .filter(name -> version.matcher(name).matches())
                    .sorted(Comparator.comparingInt(name -> versionNumber(name)))
                    .toList();
        }
    }

    private static int versionNumber(String script) {
        Matcher matcher = Pattern.compile("^V(\\d+)__").matcher(script);
        assertThat(matcher.find()).as("имя миграции %s", script).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    /** Проверенные (convalidated) CHECK-ограничения V11: имя → convalidated. */
    private static Map<String, Boolean> validatedChecks(ScratchDb db) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        db.jdbc().queryForList("select conname, convalidated from pg_constraint where contype = 'c' "
                        + "and conname in (?, ?, ?, ?)", V11_CHECKS.toArray())
                .forEach(row -> result.put((String) row.get("conname"), (Boolean) row.get("convalidated")));
        return result;
    }

    private static void insertRequest(ScratchDb db, UUID id, int cargoValue, int riskScore, String riskStatus,
                                      String recommendation) {
        db.jdbc().update("insert into caravan_request (id, origin, destination, departure_date, cargo_value_caps, "
                        + "risk_score, risk_status, recommendation, organization_id) "
                        + "values (?::uuid, 'Primm', 'Novac', date '2026-12-20', ?, ?, ?, ?, ?::uuid)",
                id.toString(), cargoValue, riskScore, riskStatus, recommendation, LEGACY_ORG);
    }

    private static void insertSegment(ScratchDb db, String id, UUID routeId, int ord, String from, String to,
                                      double distanceKm) {
        db.jdbc().update("insert into route_segment (id, route_id, ord, from_checkpoint_id, to_checkpoint_id, "
                        + "distance_km) values (?::uuid, ?::uuid, ?, ?::uuid, ?::uuid, ?)",
                id, routeId.toString(), ord, from, to, distanceKm);
    }

    private static Map<String, Object> risk(ScratchDb db, UUID id) {
        return db.jdbc().queryForMap("select risk_status, risk_score, recommendation from caravan_request "
                + "where id = ?::uuid", id.toString());
    }

    @FunctionalInterface
    private interface SqlAction {
        void run() throws Exception;
    }

    /** Выполняет действие и возвращает исключение (если оно было), чтобы проверить SQLSTATE ограничения. */
    private static Throwable catchDataIntegrity(SqlAction action) {
        try {
            action.run();
            return null;
        } catch (Throwable thrown) {
            return thrown;
        }
    }

    private static void assertCheckViolation(Throwable thrown, String constraint) {
        assertThat(thrown).as("ожидалось нарушение ограничения %s", constraint).isNotNull();
        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        Throwable root = thrown;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        assertThat(root).isInstanceOf(SQLException.class);
        SQLException sql = (SQLException) root;
        assertThat(sql.getSQLState()).as("SQLSTATE проверочного ограничения").isEqualTo("23514");
        assertThat(sql.getMessage()).contains(constraint);
    }
}

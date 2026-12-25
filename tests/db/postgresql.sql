-- =====================================================================================================
-- ИС «Караваны» — тестирование базы данных PostgreSQL 16 (TestPlan 5.2.1, протокол 7.4.1).
--
-- Запуск (после применения миграций Flyway к изолированной БД):
--   psql "$TEST_PG_URL" -v ON_ERROR_STOP=1 -f tests/db/postgresql.sql
-- Автоматический запуск — DatabaseScriptsTest (Testcontainers, PostgreSQL после старта приложения).
--
-- Вход: каждый класс-сущность JPA из backend/src/main/java/com/karavany (Organization, AppUser,
-- Checkpoint, Route, RouteSegment, CaravanRequest, RequestStatusHistory), таблицы JdbcClient-хранилищ
-- TripPreparationStore / TripOperationsStore (миграции V8, V9) и миграции V1…V11.
--
-- Каждый кейс объявлен строкой «-- CASE DB-NN | требование | что проверяется | Ожидается: …» и печатает
-- ровно одну строку отчёта (RAISE NOTICE):  DB-NN|PASS|требование|что|подробности
--                                           DB-NN|FAIL|требование|что|[DEFECT: …; ]причины
-- Негативные проверки ловят отказ СУБД и сверяют SQLSTATE и имя ограничения (GET STACKED DIAGNOSTICS
-- … CONSTRAINT_NAME / COLUMN_NAME). Проверки, ожидание которых взято из спецификации и которым продукт
-- сейчас не соответствует, помечены комментарием DEFECT: при провале строка отчёта начинается с «DEFECT:».
--
-- Данные: каждый кейс создаёт свои строки (уникальные ключи на основе gen_random_uuid/md5(random)) внутри
-- подтранзакции и откатывает их (исключение ZZ999), а весь сценарий выполняется в транзакции с ROLLBACK:
-- после прогона в БД не остаётся ничего, порядок кейсов не важен. Вспомогательные функции живут в pg_temp.
-- DB-01 (миграции Flyway) и DB-03 (транзакции, два соединения) — в DatabaseScriptsTest и transactions.sh.
-- =====================================================================================================
\set QUIET on
\pset pager off
set client_min_messages = notice;

begin;

-- ----------------------------------------------------------------------------- вспомогательные функции

-- Выполняет SQL и откатывает его эффект. Результат: 'OK' либо 'SQLSTATE|ограничение|колонка|сообщение'.
create function pg_temp.probe(p_sql text) returns text language plpgsql as $f$
declare s text; c text; col text; m text;
begin
    begin
        execute p_sql;
        raise exception using errcode = 'ZZ001', message = 'probe: откат';
    exception
        when sqlstate 'ZZ001' then return 'OK';
        when others then
            get stacked diagnostics s = returned_sqlstate, c = constraint_name, col = column_name, m = message_text;
            return s || '|' || coalesce(nullif(c, ''), '-') || '|' || coalesce(nullif(col, ''), '-') || '|' || m;
    end;
end $f$;

-- Позитив: запись должна быть принята (и откатывается).
create function pg_temp.expect_ok(p_label text, p_sql text) returns text language plpgsql as $f$
declare r text := pg_temp.probe(p_sql);
begin
    if r = 'OK' then
        return 'OK:' || p_label || ' -> принято';
    end if;
    return 'FAIL:' || p_label || ': ожидался успех, получено ' || r;
end $f$;

-- Негатив: ожидается отказ с SQLSTATE p_state и именем ограничения (для 23502 — именем колонки);
-- p_name = null — имя не сверяется (ограничение ещё не существует, его имя не задано спецификацией).
create function pg_temp.expect_err(p_label text, p_sql text, p_state text, p_name text) returns text
    language plpgsql as $f$
declare r text := pg_temp.probe(p_sql); p text[];
begin
    if r = 'OK' then
        return 'FAIL:' || p_label || ': ожидался отказ ' || p_state || '/' || coalesce(p_name, '*') || ', запись принята';
    end if;
    p := string_to_array(r, '|');
    if p[1] = p_state and (p_name is null or p[2] = p_name or p[3] = p_name) then
        return 'OK:' || p_label || ' -> ' || p[1] || '/' || case when p[2] <> '-' then p[2] else p[3] end;
    end if;
    return 'FAIL:' || p_label || ': ожидалось ' || p_state || '/' || coalesce(p_name, '*') || ', получено ' || r;
end $f$;

create function pg_temp.expect_true(p_label text, p_cond boolean, p_actual text) returns text language sql as $f$
    select case when coalesce(p_cond, false) then 'OK:' || p_label
                else 'FAIL:' || p_label || ': фактически ' || coalesce(p_actual, 'NULL') end
$f$;

-- INSERT по шаблону: колонки и SQL-литералы; p_null — колонка, значение которой заменяется на p_repl (по умолчанию NULL).
create function pg_temp.sql_ins(p_table text, p_cols text[], p_vals text[], p_null text default null,
                                p_repl text default null) returns text language plpgsql as $f$
declare v text[] := p_vals;
begin
    if p_null is not null then
        v[array_position(p_cols, p_null)] := coalesce(p_repl, 'null');
    end if;
    return format('insert into %I (%s) values (%s)', p_table,
                  (select string_agg(quote_ident(c), ', ' order by o) from unnest(p_cols) with ordinality u(c, o)),
                  array_to_string(v, ', '));
end $f$;

create function pg_temp.deltype("char") returns text language sql as $f$
    select case $1 when 'a' then 'NO ACTION' when 'r' then 'RESTRICT' when 'c' then 'CASCADE'
                   when 'n' then 'SET NULL' when 'd' then 'SET DEFAULT' else '?' end
$f$;

-- Первичный ключ по системному каталогу: имя <таблица>_pkey, состав и типы колонок.
create function pg_temp.check_pk(p_table text, p_cols text[]) returns text[] language plpgsql as $f$
declare v_name text; v_cols text[]; v_types text[];
begin
    select c.conname, array_agg(a.attname::text order by k.o), array_agg(format_type(a.atttypid, a.atttypmod) order by k.o)
      into v_name, v_cols, v_types
      from pg_constraint c
      cross join lateral unnest(c.conkey) with ordinality k(n, o)
      join pg_attribute a on a.attrelid = c.conrelid and a.attnum = k.n
     where c.conrelid = p_table::regclass and c.contype = 'p'
     group by c.conname;
    if v_name is null then
        return array['FAIL:у таблицы ' || p_table || ' нет первичного ключа'];
    end if;
    if v_cols is distinct from p_cols or v_name <> p_table || '_pkey' then
        return array['FAIL:PK ' || v_name || ' (' || array_to_string(v_cols, ', ') || '), ожидался ' || p_table
                     || '_pkey (' || array_to_string(p_cols, ', ') || ')'];
    end if;
    return array['OK:PK ' || v_name || ' (' || (select string_agg(x || ' ' || y, ', ') from unnest(v_cols, v_types) u(x, y)) || ')'];
end $f$;

-- Сверка полей класса с колонками. Элемент спецификации: 'колонка|тип по миграции|NN или N|Класс.поле: Java-тип'.
-- Поле без колонки и колонка без поля — провал; тип и обязательность сверяются с каталогом и с Java-типом
-- (примитив boolean/int/long/double допустим только при NOT NULL).
create function pg_temp.check_columns(p_table text, p_spec text[]) returns text[] language plpgsql as $f$
declare r text[] := '{}'; s text; p text[]; v_type text; v_nn boolean; v_java text; v_allowed text; n int := 0; c record;
begin
    foreach s in array p_spec loop
        p := string_to_array(s, '|');
        v_java := trim(split_part(p[4], ':', 2));
        select format_type(a.atttypid, a.atttypmod), a.attnotnull into v_type, v_nn
          from pg_attribute a
         where a.attrelid = p_table::regclass and a.attname = p[1] and a.attnum > 0 and not a.attisdropped;
        if not found then
            r := r || ('FAIL:поле ' || p[4] || ' без колонки ' || p[1]);
            continue;
        end if;
        n := n + 1;
        if v_type <> p[2] then
            r := r || ('FAIL:' || p[1] || ': тип ' || v_type || ', по миграции ожидался ' || p[2]);
        end if;
        if v_nn <> (p[3] = 'NN') then
            r := r || ('FAIL:' || p[1] || ': NOT NULL = ' || v_nn || ', ожидалось ' || (p[3] = 'NN'));
        end if;
        v_allowed := case
            when v_java = 'UUID' or v_java like 'ManyToOne %' then 'uuid'
            when v_java = 'String' or v_java like 'enum %' then 'character varying'
            when v_java in ('boolean', 'Boolean') then 'boolean'
            when v_java in ('int', 'Integer') then 'integer'
            when v_java in ('long', 'Long') then 'bigint'
            when v_java in ('double', 'Double') then 'double precision'
            when v_java in ('OffsetDateTime', 'Instant') then 'timestamp with time zone'
            when v_java = 'LocalDate' then 'date'
            when v_java = 'LocalTime' then 'time without time zone'
            when v_java like 'JSON %' then 'jsonb'
            else '?' end;
        if v_type not like v_allowed || '%' then
            r := r || ('FAIL:' || p[1] || ': Java-тип ' || v_java || ' несовместим с ' || v_type);
        end if;
        if v_java in ('boolean', 'int', 'long', 'double') and not v_nn then
            r := r || ('FAIL:' || p[1] || ': примитив ' || v_java || ' при колонке, допускающей NULL');
        end if;
    end loop;
    for c in select a.attname::text as col
               from pg_attribute a
              where a.attrelid = p_table::regclass and a.attnum > 0 and not a.attisdropped
                and not exists (select 1 from unnest(p_spec) x where split_part(x, '|', 1) = a.attname::text)
    loop
        r := r || ('FAIL:колонка ' || c.col || ' без поля класса');
    end loop;
    if not exists (select 1 from unnest(r) x where x like 'FAIL:%') then
        r := r || ('OK:колонок ' || n || ' — совпадают с полями класса по имени, типу и обязательности');
    end if;
    return r;
end $f$;

-- Позитивный контроль шаблона строки и NULL в каждую NOT NULL колонку (кроме identity) -> 23502 с именем колонки.
create function pg_temp.check_not_null(p_table text, p_cols text[], p_vals text[]) returns text[] language plpgsql as $f$
declare r text[]; c record;
begin
    r := array[pg_temp.expect_ok('шаблон строки ' || p_table, pg_temp.sql_ins(p_table, p_cols, p_vals))];
    for c in select a.attname::text as col
               from pg_attribute a
              where a.attrelid = p_table::regclass and a.attnum > 0 and not a.attisdropped
                and a.attnotnull and a.attidentity = ''
              order by a.attnum
    loop
        if not c.col = any (p_cols) then
            r := r || ('FAIL:в шаблоне нет NOT NULL колонки ' || c.col);
        else
            r := r || pg_temp.expect_err('NULL в ' || c.col, pg_temp.sql_ins(p_table, p_cols, p_vals, c.col), '23502', c.col);
        end if;
    end loop;
    return r;
end $f$;

-- Внешний ключ: наличие, колонка, цель, поведение ON DELETE по каталогу; ссылка на отсутствующую запись -> 23503.
-- Шаблон p_cols/p_vals ещё не должен быть вставлен (иначе сработает PK раньше FK).
create function pg_temp.check_fk(p_table text, p_con text, p_col text, p_target text, p_tcol text, p_del "char",
                                 p_cols text[], p_vals text[]) returns text[] language plpgsql as $f$
declare v_target text; v_del "char"; v_col text; v_tcol text; r text[] := '{}';
begin
    select c.confrelid::regclass::text, c.confdeltype,
           (select attname::text from pg_attribute where attrelid = c.conrelid and attnum = c.conkey[1]),
           (select attname::text from pg_attribute where attrelid = c.confrelid and attnum = c.confkey[1])
      into v_target, v_del, v_col, v_tcol
      from pg_constraint c
     where c.conrelid = p_table::regclass and c.conname = p_con and c.contype = 'f' and cardinality(c.conkey) = 1;
    if v_target is null then
        return array['FAIL:нет внешнего ключа ' || p_con];
    end if;
    if (v_col, v_target, v_tcol, v_del) is distinct from (p_col, p_target, p_tcol, p_del) then
        r := r || format('FAIL:%s: %s -> %s(%s) ON DELETE %s, ожидалось %s -> %s(%s) ON DELETE %s', p_con, v_col,
                         v_target, v_tcol, pg_temp.deltype(v_del), p_col, p_target, p_tcol, pg_temp.deltype(p_del));
    else
        r := r || format('OK:%s: %s -> %s(%s) ON DELETE %s', p_con, v_col, v_target, v_tcol, pg_temp.deltype(v_del));
    end if;
    r := r || pg_temp.expect_err('ссылка ' || p_col || ' на отсутствующую запись',
                                 pg_temp.sql_ins(p_table, p_cols, p_vals, p_col, quote_literal(gen_random_uuid()::text)),
                                 '23503', p_con);
    return r;
end $f$;

-- Поведение при удалении родителя (дочерняя строка уже вставлена): NO ACTION -> 23503 с именем FK;
-- CASCADE -> дочерних строк не остаётся (p_count). Эффект откатывается.
create function pg_temp.check_on_delete(p_con text, p_del "char", p_delete text, p_count text) returns text
    language plpgsql as $f$
declare n bigint := -1; s text; m text;
begin
    if p_del in ('a', 'r') then
        return pg_temp.expect_err('удаление родителя при ссылке ' || p_con, p_delete, '23503', p_con);
    end if;
    begin
        execute p_delete;
        execute p_count into n;
        raise exception using errcode = 'ZZ001';
    exception
        when sqlstate 'ZZ001' then null;
        when others then
            get stacked diagnostics s = returned_sqlstate, m = message_text;
            return 'FAIL:удаление родителя (' || p_con || '): ' || s || ' ' || m;
    end;
    if n = 0 then
        return 'OK:удаление родителя -> дочерние строки удалены каскадно (' || p_con || ')';
    end if;
    return 'FAIL:после удаления родителя осталось дочерних строк: ' || n || ' (' || p_con || ')';
end $f$;

-- Определение индекса по каталогу.
create function pg_temp.check_index(p_name text, p_def text, p_equivalent text default null) returns text language plpgsql as $f$
declare v text;
begin
    select pg_get_indexdef(c.oid) into v
      from pg_class c where c.relname = p_name and c.relkind = 'i' and c.relnamespace = 'public'::regnamespace;
    if v is null then
        return 'FAIL:нет индекса ' || p_name;
    end if;
    if v <> p_def and v is distinct from p_equivalent then
        return 'FAIL:индекс ' || p_name || ' = «' || v || '», ожидалось «' || p_def || '»';
    end if;
    return 'OK:индекс ' || p_name || ' — ' || regexp_replace(v, '^.* USING ', '');
end $f$;

-- План запроса в одну строку (для проверки использования индекса).
create function pg_temp.plan(p_sql text) returns text language plpgsql as $f$
declare line text; res text := '';
begin
    for line in execute 'explain (costs off) ' || p_sql loop
        res := res || ' ' || trim(line);
    end loop;
    return res;
end $f$;

-- Строка отчёта для протокола 7.4.1.
create function pg_temp.report(p_id text, p_req text, p_what text, p_res text[], p_defect text default null)
    returns void language plpgsql as $f$
declare v_fail text; v_ok text; v_total int := coalesce(cardinality(p_res), 0);
begin
    select string_agg(substr(x, 6), '; ') into v_fail from unnest(p_res) x where x like 'FAIL:%';
    select string_agg(substr(x, 4), '; ') into v_ok from unnest(p_res) x where x like 'OK:%';
    if v_total = 0 then
        v_fail := 'не выполнено ни одной проверки';
    end if;
    if v_fail is null then
        raise notice '%', format('%s|PASS|%s|%s|проверок %s: %s', p_id, p_req, p_what, v_total, v_ok);
    else
        raise notice '%', format('%s|FAIL|%s|%s|%s%s', p_id, p_req, p_what,
                                 case when p_defect is null then '' else 'DEFECT: ' || p_defect || '; ' end, v_fail);
    end if;
end $f$;

-- ----------------------------------------------------------------------------- фикстуры (только внутри кейса)

create function pg_temp.k() returns text language sql as $f$ select substr(md5(random()::text), 1, 12) $f$;

create function pg_temp.f_org() returns uuid language sql as $f$
    insert into organization (tenant_key, name, subscription_tier)
    values ('tnt_dbt_' || pg_temp.k(), 'DBT org ' || gen_random_uuid(), 'BASIC') returning id
$f$;

create function pg_temp.f_user(p_org uuid, p_role text) returns uuid language sql as $f$
    insert into app_user (organization_id, full_name, login, password_hash, role)
    values (p_org, 'DBT ' || p_role, 'dbt_' || pg_temp.k(), 'sha256:dbt', p_role) returning id
$f$;

create function pg_temp.f_cp() returns uuid language sql as $f$
    insert into checkpoint (id, code, name, map_x, map_y) values (gen_random_uuid(), 'DBT_' || pg_temp.k(), 'DBT точка', 50, 50) returning id
$f$;

create function pg_temp.f_route(p_org uuid) returns uuid language sql as $f$
    insert into route (id, code, name, is_template, organization_id)
    values (gen_random_uuid(), 'DBT-' || pg_temp.k(), 'DBT маршрут', false, p_org) returning id
$f$;

create function pg_temp.f_req(p_org uuid) returns uuid language sql as $f$
    insert into caravan_request (origin, destination, departure_date, organization_id)
    values ('Primm', 'Novac', current_date + 3, p_org) returning id
$f$;

create function pg_temp.f_event(p_req uuid, p_actor uuid, p_kind text) returns uuid language sql as $f$
    insert into trip_field_event (event_id, request_id, actor_id, kind, occurred_at, document)
    values (gen_random_uuid(), p_req, p_actor, p_kind, now(), '{"dbt": true}') returning event_id
$f$;

-- =====================================================================================================
-- DB-02. Инвентарь схемы
-- =====================================================================================================

-- CASE DB-02 | SAD (модель данных), DC-4 | Состав схемы public: таблицы, ограничения, индексы и последовательности совпадают с эталоном сценария | Ожидается: нет объектов без проверки и нет отсутствующих объектов
do $$
declare
    r text[] := '{}';
    e_tables text[] := array['app_user', 'audit_outbox', 'caravan_request', 'cargo_manifest', 'cargo_manifest_item', 'checkpoint',
        'delivery_confirmation', 'organization', 'request_status_history', 'route', 'route_segment', 'supply_stock',
        'trip_crew_member', 'trip_field_event', 'trip_finance_report', 'trip_reception', 'trip_recovery_request',
        'trip_supply_reservation'];
    e_cons text[] := array[
        'audit_outbox.audit_outbox_pkey',
        'app_user.app_user_organization_id_fkey', 'app_user.app_user_pkey', 'app_user.app_user_rate_caps_check',
        'app_user.ck_app_user_role',
        'caravan_request.caravan_request_organization_id_fkey', 'caravan_request.caravan_request_pkey',
        'caravan_request.caravan_request_route_id_fkey', 'caravan_request.ck_caravan_request_cargo_value',
        'caravan_request.ck_caravan_request_risk_score', 'caravan_request.ck_caravan_request_risk_status',
        'caravan_request.ck_caravan_request_status',
        'cargo_manifest.cargo_manifest_pkey', 'cargo_manifest.cargo_manifest_request_id_fkey',
        'cargo_manifest_item.cargo_manifest_item_pkey', 'cargo_manifest_item.cargo_manifest_item_position_check',
        'cargo_manifest_item.cargo_manifest_item_quantity_check', 'cargo_manifest_item.cargo_manifest_item_request_id_fkey',
        'checkpoint.checkpoint_code_key', 'checkpoint.checkpoint_pkey', 'checkpoint.ck_checkpoint_map_range',
        'delivery_confirmation.delivery_confirmation_actor_id_fkey', 'delivery_confirmation.delivery_confirmation_event_id_key',
        'delivery_confirmation.delivery_confirmation_latitude_check', 'delivery_confirmation.delivery_confirmation_longitude_check',
        'delivery_confirmation.delivery_confirmation_pkey', 'delivery_confirmation.delivery_confirmation_request_id_fkey',
        'organization.organization_pkey', 'organization.organization_subscription_status_check',
        'organization.organization_tenant_key_key',
        'request_status_history.request_status_history_pkey', 'request_status_history.request_status_history_request_id_fkey',
        'route.route_organization_id_fkey', 'route.route_pkey',
        'route_segment.route_segment_from_checkpoint_id_fkey', 'route_segment.route_segment_pkey',
        'route_segment.route_segment_route_id_fkey', 'route_segment.route_segment_to_checkpoint_id_fkey',
        'route_segment.ck_route_segment_distance', 'route_segment.uq_route_segment_route_ord',
        'supply_stock.supply_stock_kind_check', 'supply_stock.supply_stock_organization_id_fkey',
        'supply_stock.supply_stock_pkey', 'supply_stock.supply_stock_quantity_check',
        'trip_crew_member.trip_crew_member_check', 'trip_crew_member.trip_crew_member_pkey',
        'trip_crew_member.trip_crew_member_request_id_fkey', 'trip_crew_member.trip_crew_member_role_check',
        'trip_crew_member.trip_crew_member_user_id_fkey',
        'trip_field_event.trip_field_event_actor_id_fkey', 'trip_field_event.trip_field_event_kind_check',
        'trip_field_event.trip_field_event_pkey', 'trip_field_event.trip_field_event_request_id_fkey',
        'trip_finance_report.trip_finance_report_pkey', 'trip_finance_report.trip_finance_report_request_id_fkey',
        'trip_reception.trip_reception_pkey', 'trip_reception.trip_reception_request_id_fkey',
        'trip_recovery_request.trip_recovery_request_incident_id_fkey', 'trip_recovery_request.trip_recovery_request_pkey',
        'trip_supply_reservation.trip_supply_reservation_kind_check', 'trip_supply_reservation.trip_supply_reservation_pkey',
        'trip_supply_reservation.trip_supply_reservation_quantity_check',
        'trip_supply_reservation.trip_supply_reservation_request_id_fkey'];
    e_idx text[] := array['app_user_pkey', 'audit_outbox_pkey', 'audit_outbox_created_idx', 'caravan_request_pkey', 'cargo_manifest_item_pkey', 'cargo_manifest_pkey',
        'checkpoint_code_key', 'checkpoint_pkey', 'delivery_confirmation_event_id_key', 'delivery_confirmation_pkey',
        'ix_app_user_org_role', 'ix_caravan_request_org_created', 'ix_request_status_history_request',
        'ix_trip_crew_user', 'ix_trip_field_event_request', 'organization_pkey', 'organization_tenant_key_key',
        'request_status_history_pkey', 'route_pkey', 'route_segment_pkey', 'supply_stock_pkey', 'trip_crew_member_pkey',
        'trip_field_event_pkey', 'trip_finance_report_pkey', 'trip_reception_pkey', 'trip_recovery_request_pkey',
        'trip_supply_reservation_pkey', 'uq_app_user_login_ci', 'uq_organization_name_ci', 'uq_route_code',
        'uq_route_segment_route_ord', 'uq_trip_crew_lead', 'uq_trip_field_stage'];
    e_seq text[] := array['route_code_seq', 'trip_field_event_sequence_no_seq'];
    a text[];
    extra text; missing text;
begin
    begin
        -- таблицы (служебная flyway_schema_history исключена)
        select array_agg(relname::text order by relname) into a from pg_class
         where relnamespace = 'public'::regnamespace and relkind in ('r', 'p') and relname <> 'flyway_schema_history';
        select string_agg(x, ', ') into extra from unnest(a) x where not x = any (e_tables);
        select string_agg(x, ', ') into missing from unnest(e_tables) x where not x = any (coalesce(a, '{}'));
        r := r || pg_temp.expect_true('таблиц ' || cardinality(e_tables), extra is null and missing is null,
                                      'без проверок: ' || coalesce(extra, '-') || '; отсутствуют: ' || coalesce(missing, '-'));
        -- ограничения
        select array_agg(c.conrelid::regclass::text || '.' || c.conname) into a from pg_constraint c
         where c.connamespace = 'public'::regnamespace and c.conrelid <> 0
           and c.conrelid::regclass::text <> 'flyway_schema_history';
        select string_agg(x, ', ') into extra from unnest(a) x where not x = any (e_cons);
        select string_agg(x, ', ') into missing from unnest(e_cons) x where not x = any (coalesce(a, '{}'));
        r := r || pg_temp.expect_true('ограничений ' || cardinality(e_cons), extra is null and missing is null,
                                      'без проверок: ' || coalesce(extra, '-') || '; отсутствуют: ' || coalesce(missing, '-'));
        -- индексы
        select array_agg(ci.relname::text) into a from pg_index i
          join pg_class ci on ci.oid = i.indexrelid join pg_class ct on ct.oid = i.indrelid
         where ct.relnamespace = 'public'::regnamespace and ct.relname <> 'flyway_schema_history';
        select string_agg(x, ', ') into extra from unnest(a) x where not x = any (e_idx);
        select string_agg(x, ', ') into missing from unnest(e_idx) x where not x = any (coalesce(a, '{}'));
        r := r || pg_temp.expect_true('индексов ' || cardinality(e_idx), extra is null and missing is null,
                                      'без проверок: ' || coalesce(extra, '-') || '; отсутствуют: ' || coalesce(missing, '-'));
        -- последовательности
        select array_agg(relname::text) into a from pg_class
         where relnamespace = 'public'::regnamespace and relkind = 'S' and relname not like 'flyway%';
        select string_agg(x, ', ') into extra from unnest(a) x where not x = any (e_seq);
        select string_agg(x, ', ') into missing from unnest(e_seq) x where not x = any (coalesce(a, '{}'));
        r := r || pg_temp.expect_true('последовательностей ' || cardinality(e_seq), extra is null and missing is null,
                                      'без проверок: ' || coalesce(extra, '-') || '; отсутствуют: ' || coalesce(missing, '-'));
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-02', 'SAD (модель данных), DC-4', 'инвентарь схемы public: таблицы, ограничения, индексы, последовательности', r);
end $$;

-- =====================================================================================================
-- organization  <- Organization (@Entity, V3, V10)
-- =====================================================================================================

-- CASE DB-05 | FR-23 | organization: первичный ключ, поля класса Organization, NOT NULL | Ожидается: organization_pkey(id uuid); 12 колонок = 12 полей; NULL в NOT NULL -> 23502; повтор id -> 23505/organization_pkey
do $$
declare
    r text[] := '{}'; v_id uuid := gen_random_uuid(); k text := pg_temp.k();
    c text[] := array['id', 'tenant_key', 'name', 'subscription_tier', 'legal_address', 'primary_contact',
                      'contact_channel', 'region', 'status', 'created_at', 'subscription_status', 'subscription_period_end'];
    v text[];
begin
    begin
        v := array[quote_literal(v_id), quote_literal('tnt_dbt_' || k), quote_literal('DBT org ' || k), '''BASIC''',
                   '''Адрес''', '''Контакт''', '''tg''', '''Мохаве''', '''ACTIVE''', 'now()', '''ACTIVE''', 'current_date + 30'];
        r := r || pg_temp.check_pk('organization', array['id']);
        r := r || pg_temp.check_columns('organization', array[
            'id|uuid|NN|Organization.id: UUID',
            'tenant_key|character varying(64)|NN|Organization.tenantKey: String',
            'name|character varying(255)|NN|Organization.name: String',
            'subscription_tier|character varying(32)|NN|Organization.subscriptionTier: String',
            'legal_address|character varying(1000)|N|Organization.legalAddress: String',
            'primary_contact|character varying(255)|N|Organization.primaryContact: String',
            'contact_channel|character varying(255)|N|Organization.contactChannel: String',
            'region|character varying(255)|N|Organization.region: String',
            'status|character varying(32)|NN|Organization.status: String',
            'created_at|timestamp with time zone|NN|Organization.createdAt: OffsetDateTime',
            'subscription_status|character varying(16)|NN|Organization.subscriptionStatus: String',
            'subscription_period_end|date|N|Organization.subscriptionPeriodEnd: LocalDate']);
        r := r || pg_temp.check_not_null('organization', c, v);
        execute pg_temp.sql_ins('organization', c, v);
        r := r || pg_temp.expect_err('повторная вставка id',
            format('insert into organization (id, tenant_key, name, subscription_tier) values (%L, %L, %L, %L)',
                   v_id, 'tnt_dbt2_' || k, 'DBT org2 ' || k, 'BASIC'), '23505', 'organization_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-05', 'FR-23', 'organization: PK, поля класса Organization, NOT NULL', r);
end $$;

-- CASE DB-06 | FR-23, FR-25 | organization: UNIQUE tenant_key, уникальность имени без учёта регистра, CHECK subscription_status, умолчания | Ожидается: дубль -> 23505 (organization_tenant_key_key, uq_organization_name_ci); 'GRACE' -> 23514/organization_subscription_status_check; ACTIVE/EXPIRED/BLOCKED приняты
do $$
declare r text[] := '{}'; k text := pg_temp.k(); v_id uuid; v_st text; v_sub text; s text;
begin
    begin
        insert into organization (tenant_key, name, subscription_tier) values ('tnt_dbt_' || k, 'DBT Org ' || k, 'PRO')
        returning id, status, subscription_status into v_id, v_st, v_sub;
        r := r || pg_temp.expect_true('умолчания status = ACTIVE, subscription_status = ACTIVE',
                                      v_st = 'ACTIVE' and v_sub = 'ACTIVE', v_st || '/' || v_sub);
        r := r || pg_temp.expect_err('повтор tenant_key',
            format('insert into organization (tenant_key, name, subscription_tier) values (%L, %L, %L)',
                   'tnt_dbt_' || k, 'DBT Other ' || k, 'BASIC'), '23505', 'organization_tenant_key_key');
        r := r || pg_temp.expect_ok('tenant_key, отличающийся одним символом',
            format('insert into organization (tenant_key, name, subscription_tier) values (%L, %L, %L)',
                   'tnt_dbt_' || k || 'x', 'DBT Other ' || k, 'BASIC'));
        r := r || pg_temp.expect_err('имя, отличающееся только регистром',
            format('insert into organization (tenant_key, name, subscription_tier) values (%L, %L, %L)',
                   'tnt_dbt3_' || k, upper('DBT Org ' || k), 'BASIC'), '23505', 'uq_organization_name_ci');
        foreach s in array array['ACTIVE', 'EXPIRED', 'BLOCKED'] loop
            r := r || pg_temp.expect_ok('subscription_status = ' || s,
                format('update organization set subscription_status = %L where id = %L', s, v_id));
        end loop;
        r := r || pg_temp.expect_err('subscription_status = GRACE',
            format('update organization set subscription_status = %L where id = %L', 'GRACE', v_id),
            '23514', 'organization_subscription_status_check');
        r := r || pg_temp.expect_err('subscription_status = active (регистр)',
            format('update organization set subscription_status = %L where id = %L', 'active', v_id),
            '23514', 'organization_subscription_status_check');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-06', 'FR-23, FR-25', 'organization: UNIQUE tenant_key, uq_organization_name_ci, CHECK subscription_status', r);
end $$;

-- =====================================================================================================
-- app_user  <- AppUser (@Entity, V3, V7, V8, V10)
-- =====================================================================================================

-- CASE DB-07 | FR-26, FR-28, FR-34 | app_user: первичный ключ, поля класса AppUser, NOT NULL | Ожидается: app_user_pkey(id uuid); 12 колонок = 12 полей; NULL в NOT NULL -> 23502; повтор id -> 23505/app_user_pkey
do $$
declare
    r text[] := '{}'; v_id uuid := gen_random_uuid(); k text := pg_temp.k(); v_org uuid;
    c text[] := array['id', 'organization_id', 'full_name', 'login', 'password_hash', 'role', 'contact_channel',
                      'active', 'created_at', 'must_change_password', 'last_login_at', 'rate_caps'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v := array[quote_literal(v_id), quote_literal(v_org), '''DBT Пользователь''', quote_literal('dbt_' || k),
                   '''sha256:dbt''', '''GUARD''', '''tg''', 'true', 'now()', 'false', 'now()', '100'];
        r := r || pg_temp.check_pk('app_user', array['id']);
        r := r || pg_temp.check_columns('app_user', array[
            'id|uuid|NN|AppUser.id: UUID',
            'organization_id|uuid|N|AppUser.organization: ManyToOne Organization',
            'full_name|character varying(255)|NN|AppUser.fullName: String',
            'login|character varying(128)|NN|AppUser.login: String',
            'password_hash|character varying(255)|NN|AppUser.passwordHash: String',
            'role|character varying(32)|NN|AppUser.role: String',
            'contact_channel|character varying(255)|N|AppUser.contactChannel: String',
            'active|boolean|NN|AppUser.active: boolean',
            'created_at|timestamp with time zone|NN|AppUser.createdAt: OffsetDateTime',
            'must_change_password|boolean|NN|AppUser.mustChangePassword: boolean',
            'last_login_at|timestamp with time zone|N|AppUser.lastLoginAt: OffsetDateTime',
            'rate_caps|integer|N|AppUser.rateCaps: Integer']);
        r := r || pg_temp.check_not_null('app_user', c, v);
        execute pg_temp.sql_ins('app_user', c, v);
        r := r || pg_temp.expect_err('повторная вставка id',
            format('insert into app_user (id, organization_id, full_name, login, password_hash, role) values (%L, %L, %L, %L, %L, %L)',
                   v_id, v_org, 'DBT 2', 'dbt2_' || k, 'sha256:dbt', 'GUARD'), '23505', 'app_user_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-07', 'FR-26, FR-28, FR-34', 'app_user: PK, поля класса AppUser, NOT NULL', r);
end $$;

-- CASE DB-08 | FR-23, FR-25 | app_user: внешний ключ organization_id | Ожидается: FK -> organization(id) ON DELETE NO ACTION; отсутствующая организация -> 23503/app_user_organization_id_fkey; NULL допустим (суперпользователь); удаление организации с сотрудником -> 23503
do $$
declare
    r text[] := '{}'; k text := pg_temp.k(); v_org uuid; v_id uuid := gen_random_uuid();
    c text[] := array['id', 'organization_id', 'full_name', 'login', 'password_hash', 'role'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v := array[quote_literal(v_id), quote_literal(v_org), '''DBT''', quote_literal('dbt_' || k), '''sha256:dbt''', '''DISPATCHER'''];
        r := r || pg_temp.check_fk('app_user', 'app_user_organization_id_fkey', 'organization_id', 'organization', 'id', 'a', c, v);
        r := r || pg_temp.expect_ok('organization_id = NULL для SUPERUSER (FR-25)',
            pg_temp.sql_ins('app_user', c, array[quote_literal(gen_random_uuid()), 'null', '''DBT su''',
                            quote_literal('dbt_su_' || k), '''sha256:dbt''', '''SUPERUSER''']));
        execute pg_temp.sql_ins('app_user', c, v);
        r := r || pg_temp.check_on_delete('app_user_organization_id_fkey', 'a',
            format('delete from organization where id = %L', v_org), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-08', 'FR-23, FR-25', 'app_user: FK organization_id', r);
end $$;

-- CASE DB-09 | FR-26, FR-29, FR-34 | app_user: уникальность логина без учёта регистра, CHECK роли, CHECK ставки | Ожидается: логин другим регистром -> 23505/uq_app_user_login_ci; роль вне модели -> 23514/ck_app_user_role; rate_caps -1 -> 23514/app_user_rate_caps_check, 0 и NULL приняты
do $$
declare r text[] := '{}'; k text := pg_temp.k(); v_org uuid; v_id uuid; s text;
begin
    begin
        v_org := pg_temp.f_org();
        insert into app_user (organization_id, full_name, login, password_hash, role)
        values (v_org, 'DBT', 'dbt_' || k, 'sha256:dbt', 'GUARD') returning id into v_id;
        r := r || pg_temp.expect_err('логин, отличающийся только регистром',
            format('insert into app_user (organization_id, full_name, login, password_hash, role) values (%L, %L, %L, %L, %L)',
                   v_org, 'DBT', upper('dbt_' || k), 'sha256:dbt', 'GUARD'), '23505', 'uq_app_user_login_ci');
        r := r || pg_temp.expect_ok('логин, отличающийся одним символом',
            format('insert into app_user (organization_id, full_name, login, password_hash, role) values (%L, %L, %L, %L, %L)',
                   v_org, 'DBT', 'dbt_' || k || 'x', 'sha256:dbt', 'GUARD'));
        foreach s in array array['SUPERUSER', 'DISPATCHER', 'CARAVAN_MASTER', 'WAREHOUSE_KEEPER', 'GUARD', 'MEDIC'] loop
            r := r || pg_temp.expect_ok('role = ' || s, format('update app_user set role = %L where id = %L', s, v_id));
        end loop;
        r := r || pg_temp.expect_err('role = medic (регистр)',
            format('update app_user set role = %L where id = %L', 'medic', v_id), '23514', 'ck_app_user_role');
        r := r || pg_temp.expect_err('role = ADMIN',
            format('update app_user set role = %L where id = %L', 'ADMIN', v_id), '23514', 'ck_app_user_role');
        r := r || pg_temp.expect_ok('rate_caps = 0', format('update app_user set rate_caps = 0 where id = %L', v_id));
        r := r || pg_temp.expect_ok('rate_caps = NULL', format('update app_user set rate_caps = null where id = %L', v_id));
        r := r || pg_temp.expect_err('rate_caps = -1',
            format('update app_user set rate_caps = -1 where id = %L', v_id), '23514', 'app_user_rate_caps_check');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-09', 'FR-26, FR-29, FR-34', 'app_user: uq_app_user_login_ci, ck_app_user_role, app_user_rate_caps_check', r);
end $$;

-- =====================================================================================================
-- checkpoint  <- Checkpoint (@Entity, V1)
-- =====================================================================================================

-- CASE DB-10 | FR-5 | checkpoint: первичный ключ, поля класса Checkpoint, NOT NULL | Ожидается: checkpoint_pkey(id uuid); 5 колонок = 5 полей (+map_x,map_y из V12); NULL в NOT NULL -> 23502; повтор id -> 23505/checkpoint_pkey
do $$
declare
    r text[] := '{}'; v_id uuid := gen_random_uuid(); k text := pg_temp.k();
    c text[] := array['id', 'code', 'name', 'map_x', 'map_y'];
    v text[];
begin
    begin
        v := array[quote_literal(v_id), quote_literal('DBT_' || k), '''DBT точка''', '14', '58'];
        r := r || pg_temp.check_pk('checkpoint', array['id']);
        r := r || pg_temp.check_columns('checkpoint', array[
            'id|uuid|NN|Checkpoint.id: UUID',
            'code|character varying(64)|NN|Checkpoint.code: String',
            'name|character varying(255)|NN|Checkpoint.name: String',
            'map_x|integer|NN|Checkpoint.mapX: Integer',
            'map_y|integer|NN|Checkpoint.mapY: Integer']);
        r := r || pg_temp.check_not_null('checkpoint', c, v);
        execute pg_temp.sql_ins('checkpoint', c, v);
        r := r || pg_temp.expect_err('повторная вставка id',
            format('insert into checkpoint (id, code, name, map_x, map_y) values (%L, %L, %L, 14, 58)', v_id, 'DBT2_' || k, 'DBT'),
            '23505', 'checkpoint_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-10', 'FR-5', 'checkpoint: PK, поля класса Checkpoint, NOT NULL', r);
end $$;

-- CASE DB-11 | FR-5 | checkpoint: UNIQUE code и граница длины кода | Ожидается: повтор кода -> 23505/checkpoint_code_key; код длиной 64 принят, 65 -> 22001
do $$
declare r text[] := '{}'; k text := pg_temp.k(); v_code text;
begin
    begin
        v_code := 'DBT_' || k;
        insert into checkpoint (id, code, name, map_x, map_y) values (gen_random_uuid(), v_code, 'DBT', 14, 58);
        r := r || pg_temp.expect_err('повтор code',
            format('insert into checkpoint (id, code, name, map_x, map_y) values (%L, %L, %L, 14, 58)', gen_random_uuid(), v_code, 'DBT'),
            '23505', 'checkpoint_code_key');
        r := r || pg_temp.expect_ok('code, отличающийся одним символом',
            format('insert into checkpoint (id, code, name, map_x, map_y) values (%L, %L, %L, 14, 58)', gen_random_uuid(), v_code || 'X', 'DBT'));
        r := r || pg_temp.expect_ok('code длиной 64',
            format('insert into checkpoint (id, code, name, map_x, map_y) values (%L, %L, %L, 14, 58)', gen_random_uuid(), rpad(v_code, 64, 'Z'), 'DBT'));
        r := r || pg_temp.expect_err('code длиной 65',
            format('insert into checkpoint (id, code, name, map_x, map_y) values (%L, %L, %L, 14, 58)', gen_random_uuid(), rpad(v_code, 65, 'Z'), 'DBT'),
            '22001', null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-11', 'FR-5', 'checkpoint: UNIQUE checkpoint_code_key, длина кода', r);
end $$;

-- =====================================================================================================
-- route  <- Route (@Entity, V1, V3, V4, V8)
-- =====================================================================================================

-- CASE DB-12 | FR-5, FR-23 | route: первичный ключ, поля класса Route, NOT NULL | Ожидается: route_pkey(id uuid); 5 колонок = 5 полей (segments — обратная сторона связи mappedBy, колонки не требует); NULL в NOT NULL -> 23502; повтор id -> 23505/route_pkey
do $$
declare
    r text[] := '{}'; v_id uuid := gen_random_uuid(); k text := pg_temp.k(); v_org uuid;
    c text[] := array['id', 'code', 'name', 'is_template', 'organization_id'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v := array[quote_literal(v_id), quote_literal('DBT-' || k), '''DBT маршрут''', 'false', quote_literal(v_org)];
        r := r || pg_temp.check_pk('route', array['id']);
        r := r || pg_temp.check_columns('route', array[
            'id|uuid|NN|Route.id: UUID',
            'code|character varying(32)|NN|Route.code: String',
            'name|character varying(255)|NN|Route.name: String',
            'is_template|boolean|NN|Route.template: boolean',
            'organization_id|uuid|N|Route.organizationId: UUID']);
        r := r || pg_temp.check_not_null('route', c, v);
        execute pg_temp.sql_ins('route', c, v);
        r := r || pg_temp.expect_err('повторная вставка id',
            format('insert into route (id, code, name) values (%L, %L, %L)', v_id, 'DBT2-' || k, 'DBT'),
            '23505', 'route_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-12', 'FR-5, FR-23', 'route: PK, поля класса Route, NOT NULL', r);
end $$;

-- CASE DB-13 | FR-24 | route: внешний ключ organization_id | Ожидается: FK -> organization(id) ON DELETE NO ACTION; отсутствующая организация -> 23503/route_organization_id_fkey; NULL допустим (шаблон); удаление организации с маршрутом -> 23503
do $$
declare
    r text[] := '{}'; k text := pg_temp.k(); v_org uuid;
    c text[] := array['id', 'code', 'name', 'is_template', 'organization_id'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v := array[quote_literal(gen_random_uuid()), quote_literal('DBT-' || k), '''DBT''', 'false', quote_literal(v_org)];
        r := r || pg_temp.check_fk('route', 'route_organization_id_fkey', 'organization_id', 'organization', 'id', 'a', c, v);
        r := r || pg_temp.expect_ok('organization_id = NULL (шаблон маршрута)',
            pg_temp.sql_ins('route', c, array[quote_literal(gen_random_uuid()), quote_literal('DBT-T' || k), '''DBT''', 'true', 'null']));
        execute pg_temp.sql_ins('route', c, v);
        r := r || pg_temp.check_on_delete('route_organization_id_fkey', 'a', format('delete from organization where id = %L', v_org), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-13', 'FR-24', 'route: FK organization_id', r);
end $$;

-- CASE DB-14 | FR-5 | route: уникальность кода маршрута RT-N и последовательность route_code_seq | Ожидается: повтор code -> 23505/uq_route_code; следующее значение route_code_seq больше любого существующего номера RT-N
do $$
declare r text[] := '{}'; k text := pg_temp.k(); v_last bigint; v_called boolean; v_max bigint; v_next bigint;
begin
    begin
        insert into route (id, code, name) values (gen_random_uuid(), 'DBT-' || k, 'DBT');
        r := r || pg_temp.expect_err('повтор code',
            format('insert into route (id, code, name) values (%L, %L, %L)', gen_random_uuid(), 'DBT-' || k, 'DBT'),
            '23505', 'uq_route_code');
        r := r || pg_temp.expect_ok('code, отличающийся одним символом',
            format('insert into route (id, code, name) values (%L, %L, %L)', gen_random_uuid(), 'DBT-' || k || 'x', 'DBT'));
        select last_value, is_called into v_last, v_called from route_code_seq;
        v_next := v_last + case when v_called then 1 else 0 end;
        select coalesce(max(substring(code from 4)::bigint), 0) into v_max from route where code ~ '^RT-[0-9]+$';
        r := r || pg_temp.expect_true('route_code_seq: следующее ' || v_next || ' > max RT-N ' || v_max,
                                      v_next > v_max, v_next::text);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-14', 'FR-5', 'route: uq_route_code, route_code_seq', r);
end $$;

-- =====================================================================================================
-- route_segment  <- RouteSegment (@Entity, V1)
-- =====================================================================================================

-- CASE DB-15 | FR-5 | route_segment: первичный ключ, поля класса RouteSegment, NOT NULL | Ожидается: route_segment_pkey(id uuid); 6 колонок = 6 полей; NULL в NOT NULL -> 23502; повтор id -> 23505/route_segment_pkey
do $$
declare
    r text[] := '{}'; v_id uuid := gen_random_uuid(); v_route uuid; v_a uuid; v_b uuid;
    c text[] := array['id', 'route_id', 'ord', 'from_checkpoint_id', 'to_checkpoint_id', 'distance_km'];
    v text[];
begin
    begin
        v_route := pg_temp.f_route(pg_temp.f_org());
        v_a := pg_temp.f_cp();
        v_b := pg_temp.f_cp();
        v := array[quote_literal(v_id), quote_literal(v_route), '1', quote_literal(v_a), quote_literal(v_b), '12.5'];
        r := r || pg_temp.check_pk('route_segment', array['id']);
        r := r || pg_temp.check_columns('route_segment', array[
            'id|uuid|NN|RouteSegment.id: UUID',
            'route_id|uuid|NN|RouteSegment.route: ManyToOne Route',
            'ord|integer|NN|RouteSegment.ord: int',
            'from_checkpoint_id|uuid|NN|RouteSegment.from: ManyToOne Checkpoint',
            'to_checkpoint_id|uuid|NN|RouteSegment.to: ManyToOne Checkpoint',
            'distance_km|double precision|NN|RouteSegment.distanceKm: double']);
        r := r || pg_temp.check_not_null('route_segment', c, v);
        execute pg_temp.sql_ins('route_segment', c, v);
        r := r || pg_temp.expect_err('повторная вставка id',
            pg_temp.sql_ins('route_segment', c, v, 'ord', '2'), '23505', 'route_segment_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-15', 'FR-5', 'route_segment: PK, поля класса RouteSegment, NOT NULL', r);
end $$;

-- CASE DB-16 | FR-5 | route_segment: внешние ключи route_id, from_checkpoint_id, to_checkpoint_id | Ожидается: три FK ON DELETE NO ACTION; отсутствующая ссылка -> 23503 с именем FK; удаление маршрута или точки участка -> 23503
do $$
declare
    r text[] := '{}'; v_route uuid; v_a uuid; v_b uuid;
    c text[] := array['id', 'route_id', 'ord', 'from_checkpoint_id', 'to_checkpoint_id', 'distance_km'];
    v text[];
begin
    begin
        v_route := pg_temp.f_route(pg_temp.f_org());
        v_a := pg_temp.f_cp();
        v_b := pg_temp.f_cp();
        v := array[quote_literal(gen_random_uuid()), quote_literal(v_route), '1', quote_literal(v_a), quote_literal(v_b), '10'];
        r := r || pg_temp.check_fk('route_segment', 'route_segment_route_id_fkey', 'route_id', 'route', 'id', 'a', c, v);
        r := r || pg_temp.check_fk('route_segment', 'route_segment_from_checkpoint_id_fkey', 'from_checkpoint_id', 'checkpoint', 'id', 'a', c, v);
        r := r || pg_temp.check_fk('route_segment', 'route_segment_to_checkpoint_id_fkey', 'to_checkpoint_id', 'checkpoint', 'id', 'a', c, v);
        execute pg_temp.sql_ins('route_segment', c, v);
        r := r || pg_temp.check_on_delete('route_segment_route_id_fkey', 'a', format('delete from route where id = %L', v_route), null);
        r := r || pg_temp.check_on_delete('route_segment_from_checkpoint_id_fkey', 'a', format('delete from checkpoint where id = %L', v_a), null);
        r := r || pg_temp.check_on_delete('route_segment_to_checkpoint_id_fkey', 'a', format('delete from checkpoint where id = %L', v_b), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-16', 'FR-5', 'route_segment: FK route_id, from_checkpoint_id, to_checkpoint_id', r);
end $$;

-- CASE DB-17 | FR-5 | route_segment: ограничения по SAD — UNIQUE (route_id, ord) и CHECK (distance_km > 0) | Ожидается: повтор порядкового номера участка -> 23505; distance_km = 0 и -1 -> 23514; 0.001 принято
-- Ограничения заданы даталогической моделью SAD (DB_Datalogical_ImplementationView, route_segment). Дефект прогона
-- от 15.12.2026 (в V1…V10 их не было) устранён миграцией V11__sad_constraints.sql: uq_route_segment_route_ord,
-- ck_route_segment_distance.
do $$
declare r text[] := '{}'; v_route uuid; v_a uuid; v_b uuid;
begin
    begin
        v_route := pg_temp.f_route(pg_temp.f_org());
        v_a := pg_temp.f_cp();
        v_b := pg_temp.f_cp();
        insert into route_segment (id, route_id, ord, from_checkpoint_id, to_checkpoint_id, distance_km)
        values (gen_random_uuid(), v_route, 1, v_a, v_b, 10);
        r := r || pg_temp.expect_err('повтор (route_id, ord)',
            format('insert into route_segment values (%L, %L, 1, %L, %L, 5)', gen_random_uuid(), v_route, v_b, v_a), '23505',
            'uq_route_segment_route_ord');
        r := r || pg_temp.expect_ok('ord = 2 того же маршрута',
            format('insert into route_segment values (%L, %L, 2, %L, %L, 5)', gen_random_uuid(), v_route, v_b, v_a));
        r := r || pg_temp.expect_ok('distance_km = 0.001',
            format('insert into route_segment values (%L, %L, 3, %L, %L, 0.001)', gen_random_uuid(), v_route, v_b, v_a));
        r := r || pg_temp.expect_err('distance_km = 0',
            format('insert into route_segment values (%L, %L, 4, %L, %L, 0)', gen_random_uuid(), v_route, v_b, v_a), '23514',
            'ck_route_segment_distance');
        r := r || pg_temp.expect_err('distance_km = -1',
            format('insert into route_segment values (%L, %L, 5, %L, %L, -1)', gen_random_uuid(), v_route, v_b, v_a), '23514',
            'ck_route_segment_distance');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-17', 'FR-5', 'route_segment: UNIQUE (route_id, ord), CHECK distance_km > 0 по SAD', r);
end $$;

-- =====================================================================================================
-- caravan_request  <- CaravanRequest (@Entity, V1, V3, V4, V5, V8)
-- =====================================================================================================

-- CASE DB-18 | FR-1, FR-2, FR-7, FR-13 | caravan_request: первичный ключ, поля класса CaravanRequest, NOT NULL | Ожидается: caravan_request_pkey(id uuid); 16 колонок = 16 полей; NULL в NOT NULL -> 23502; повтор id -> 23505/caravan_request_pkey
do $$
declare
    r text[] := '{}'; v_id uuid := gen_random_uuid(); v_org uuid; v_route uuid;
    c text[] := array['id', 'origin', 'destination', 'departure_date', 'cargo_description', 'cargo_value_caps', 'route_id',
                      'eta_hours', 'risk_score', 'risk_status', 'recommendation', 'status', 'created_at',
                      'organization_id', 'departure_time', 'legacy_in_progress'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_route := pg_temp.f_route(v_org);
        v := array[quote_literal(v_id), '''Primm''', '''Novac''', 'current_date + 3', '''Ящики''', '500', quote_literal(v_route),
                   '7.5', '40', '''OK''', '''2 охранника''', '''DRAFT''', 'now()', quote_literal(v_org), '''08:00''', 'false'];
        r := r || pg_temp.check_pk('caravan_request', array['id']);
        r := r || pg_temp.check_columns('caravan_request', array[
            'id|uuid|NN|CaravanRequest.id: UUID',
            'origin|character varying(255)|NN|CaravanRequest.origin: String',
            'destination|character varying(255)|NN|CaravanRequest.destination: String',
            'departure_date|date|NN|CaravanRequest.departureDate: LocalDate',
            'cargo_description|character varying(2000)|N|CaravanRequest.cargoDescription: String',
            'cargo_value_caps|integer|NN|CaravanRequest.cargoValueCaps: int',
            'route_id|uuid|N|CaravanRequest.route: ManyToOne Route',
            'eta_hours|double precision|N|CaravanRequest.etaHours: Double',
            'risk_score|integer|N|CaravanRequest.riskScore: Integer',
            'risk_status|character varying(16)|NN|CaravanRequest.riskStatus: String',
            'recommendation|character varying(2000)|N|CaravanRequest.recommendation: String',
            'status|character varying(32)|NN|CaravanRequest.status: enum RequestStatus',
            'created_at|timestamp with time zone|NN|CaravanRequest.createdAt: OffsetDateTime',
            'organization_id|uuid|NN|CaravanRequest.organization: ManyToOne Organization',
            'departure_time|time without time zone|N|CaravanRequest.departureTime: LocalTime',
            'legacy_in_progress|boolean|NN|CaravanRequest.legacyInProgress: boolean']);
        r := r || pg_temp.check_not_null('caravan_request', c, v);
        execute pg_temp.sql_ins('caravan_request', c, v);
        r := r || pg_temp.expect_err('повторная вставка id',
            format('insert into caravan_request (id, origin, destination, departure_date, organization_id) values (%L, %L, %L, current_date, %L)',
                   v_id, 'A', 'B', v_org), '23505', 'caravan_request_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-18', 'FR-1, FR-2, FR-7, FR-13', 'caravan_request: PK, поля класса CaravanRequest, NOT NULL', r);
end $$;

-- CASE DB-19 | FR-1, FR-24 | caravan_request: внешние ключи organization_id и route_id | Ожидается: два FK ON DELETE NO ACTION; отсутствующая ссылка -> 23503 с именем FK; route_id = NULL допустим; удаление организации или маршрута заявки -> 23503
do $$
declare
    r text[] := '{}'; v_org uuid; v_route uuid;
    c text[] := array['id', 'origin', 'destination', 'departure_date', 'route_id', 'organization_id'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_route := pg_temp.f_route(null);  -- маршрут без организации: удаление организации упирается только в заявку
        v := array[quote_literal(gen_random_uuid()), '''Primm''', '''Novac''', 'current_date', quote_literal(v_route), quote_literal(v_org)];
        r := r || pg_temp.check_fk('caravan_request', 'caravan_request_organization_id_fkey', 'organization_id', 'organization', 'id', 'a', c, v);
        r := r || pg_temp.check_fk('caravan_request', 'caravan_request_route_id_fkey', 'route_id', 'route', 'id', 'a', c, v);
        r := r || pg_temp.expect_ok('route_id = NULL', pg_temp.sql_ins('caravan_request', c, v, 'route_id'));
        execute pg_temp.sql_ins('caravan_request', c, v);
        r := r || pg_temp.check_on_delete('caravan_request_organization_id_fkey', 'a', format('delete from organization where id = %L', v_org), null);
        r := r || pg_temp.check_on_delete('caravan_request_route_id_fkey', 'a', format('delete from route where id = %L', v_route), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-19', 'FR-1, FR-24', 'caravan_request: FK organization_id, route_id', r);
end $$;

-- CASE DB-20 | FR-2 | caravan_request: CHECK статусной модели и умолчания | Ожидается: 7 статусов глоссария приняты; 'draft' и 'ARCHIVED' -> 23514/ck_caravan_request_status; умолчания status = DRAFT, risk_status = NA, cargo_value_caps = 0, legacy_in_progress = false, created_at заполнен
do $$
declare r text[] := '{}'; v_id uuid; v_st text; v_rs text; v_caps int; v_leg boolean; v_ca timestamptz; s text;
begin
    begin
        insert into caravan_request (origin, destination, departure_date, organization_id)
        values ('Primm', 'Novac', current_date, pg_temp.f_org())
        returning id, status, risk_status, cargo_value_caps, legacy_in_progress, created_at into v_id, v_st, v_rs, v_caps, v_leg, v_ca;
        r := r || pg_temp.expect_true('умолчания DRAFT/NA/0/false/now()',
            v_st = 'DRAFT' and v_rs = 'NA' and v_caps = 0 and not v_leg and v_ca is not null,
            concat_ws('/', v_st, v_rs, v_caps, v_leg, v_ca));
        foreach s in array array['DRAFT', 'READY', 'EN_ROUTE', 'DELAYED', 'DELIVERED', 'CLOSED', 'CANCELLED'] loop
            r := r || pg_temp.expect_ok('status = ' || s, format('update caravan_request set status = %L where id = %L', s, v_id));
        end loop;
        r := r || pg_temp.expect_err('status = draft (регистр)',
            format('update caravan_request set status = %L where id = %L', 'draft', v_id), '23514', 'ck_caravan_request_status');
        r := r || pg_temp.expect_err('status = ARCHIVED',
            format('update caravan_request set status = %L where id = %L', 'ARCHIVED', v_id), '23514', 'ck_caravan_request_status');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-20', 'FR-2', 'caravan_request: ck_caravan_request_status, умолчания', r);
end $$;

-- CASE DB-21 | FR-7, FR-13 | caravan_request: CHECK по SAD — risk_status IN (OK, STALE, NA), risk_score BETWEEN 0 AND 100, cargo_value_caps >= 0 | Ожидается: границы 0/100/OK/STALE/NA приняты; 101, -1, 'HIGH', cargo_value_caps = -1 -> 23514
-- CHECK заданы даталогической моделью SAD (caravan_request). Дефект прогона от 15.12.2026 (в V1…V10 был только
-- ck_caravan_request_status из V5) устранён миграцией V11__sad_constraints.sql: ck_caravan_request_risk_status,
-- ck_caravan_request_risk_score, ck_caravan_request_cargo_value.
do $$
declare r text[] := '{}'; v_id uuid; s text;
begin
    begin
        v_id := pg_temp.f_req(pg_temp.f_org());
        foreach s in array array['OK', 'STALE', 'NA'] loop
            r := r || pg_temp.expect_ok('risk_status = ' || s, format('update caravan_request set risk_status = %L where id = %L', s, v_id));
        end loop;
        r := r || pg_temp.expect_err('risk_status = HIGH',
            format('update caravan_request set risk_status = %L where id = %L', 'HIGH', v_id), '23514',
            'ck_caravan_request_risk_status');
        r := r || pg_temp.expect_ok('risk_score = 0', format('update caravan_request set risk_score = 0 where id = %L', v_id));
        r := r || pg_temp.expect_ok('risk_score = 100', format('update caravan_request set risk_score = 100 where id = %L', v_id));
        r := r || pg_temp.expect_err('risk_score = 101',
            format('update caravan_request set risk_score = 101 where id = %L', v_id), '23514', 'ck_caravan_request_risk_score');
        r := r || pg_temp.expect_err('risk_score = -1',
            format('update caravan_request set risk_score = -1 where id = %L', v_id), '23514', 'ck_caravan_request_risk_score');
        r := r || pg_temp.expect_ok('cargo_value_caps = 0', format('update caravan_request set cargo_value_caps = 0 where id = %L', v_id));
        r := r || pg_temp.expect_err('cargo_value_caps = -1',
            format('update caravan_request set cargo_value_caps = -1 where id = %L', v_id), '23514',
            'ck_caravan_request_cargo_value');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-21', 'FR-7, FR-13', 'caravan_request: CHECK risk_status, risk_score, cargo_value_caps по SAD', r);
end $$;

-- =====================================================================================================
-- request_status_history  <- RequestStatusHistory (@Entity, V5)
-- =====================================================================================================

-- CASE DB-22 | FR-3 | request_status_history: первичный ключ, поля класса RequestStatusHistory, NOT NULL | Ожидается: request_status_history_pkey(id uuid); 8 колонок = 8 полей; NULL в NOT NULL -> 23502; повтор id -> 23505/request_status_history_pkey
do $$
declare
    r text[] := '{}'; v_id uuid := gen_random_uuid(); v_req uuid;
    c text[] := array['id', 'request_id', 'from_status', 'to_status', 'actor_role', 'actor_name', 'reason', 'occurred_at'];
    v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_id), quote_literal(v_req), '''DRAFT''', '''READY''', '''DISPATCHER''', '''DBT''', '''Готов''', 'now()'];
        r := r || pg_temp.check_pk('request_status_history', array['id']);
        r := r || pg_temp.check_columns('request_status_history', array[
            'id|uuid|NN|RequestStatusHistory.id: UUID',
            'request_id|uuid|NN|RequestStatusHistory.request: ManyToOne CaravanRequest',
            'from_status|character varying(32)|N|RequestStatusHistory.fromStatus: enum RequestStatus',
            'to_status|character varying(32)|NN|RequestStatusHistory.toStatus: enum RequestStatus',
            'actor_role|character varying(32)|NN|RequestStatusHistory.actorRole: enum ActorRole',
            'actor_name|character varying(255)|N|RequestStatusHistory.actorName: String',
            'reason|character varying(1000)|N|RequestStatusHistory.reason: String',
            'occurred_at|timestamp with time zone|NN|RequestStatusHistory.occurredAt: OffsetDateTime']);
        r := r || pg_temp.check_not_null('request_status_history', c, v);
        execute pg_temp.sql_ins('request_status_history', c, v);
        r := r || pg_temp.expect_err('повторная вставка id',
            pg_temp.sql_ins('request_status_history', c, v, 'to_status', '''CANCELLED'''), '23505', 'request_status_history_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-22', 'FR-3', 'request_status_history: PK, поля класса RequestStatusHistory, NOT NULL', r);
end $$;

-- CASE DB-23 | FR-3, FR-4 | request_status_history: внешний ключ request_id | Ожидается: FK -> caravan_request(id) ON DELETE NO ACTION; отсутствующая заявка -> 23503/request_status_history_request_id_fkey; удаление заявки с историей -> 23503 (история не теряется)
do $$
declare
    r text[] := '{}'; v_req uuid;
    c text[] := array['id', 'request_id', 'to_status', 'actor_role'];
    v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(gen_random_uuid()), quote_literal(v_req), '''DRAFT''', '''DISPATCHER'''];
        r := r || pg_temp.check_fk('request_status_history', 'request_status_history_request_id_fkey', 'request_id', 'caravan_request', 'id', 'a', c, v);
        execute pg_temp.sql_ins('request_status_history', c, v);
        r := r || pg_temp.check_on_delete('request_status_history_request_id_fkey', 'a', format('delete from caravan_request where id = %L', v_req), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-23', 'FR-3, FR-4', 'request_status_history: FK request_id', r);
end $$;

-- =====================================================================================================
-- trip_crew_member  <- TripPreparationStore.saveCrew / crew (Assignment, CrewMember; V8)
-- =====================================================================================================

-- CASE DB-24 | FR-9, FR-11 | trip_crew_member: первичный ключ (request_id, user_id), колонки по TripPreparation.Assignment, NOT NULL | Ожидается: trip_crew_member_pkey(request_id uuid, user_id uuid); 4 колонки = 4 поля; NULL в NOT NULL -> 23502; повтор (заявка, сотрудник) -> 23505/trip_crew_member_pkey
do $$
declare
    r text[] := '{}'; v_org uuid; v_req uuid; v_user uuid;
    c text[] := array['request_id', 'role', 'user_id', 'extra_guard'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_user := pg_temp.f_user(v_org, 'GUARD');
        v := array[quote_literal(v_req), '''GUARD''', quote_literal(v_user), 'false'];
        r := r || pg_temp.check_pk('trip_crew_member', array['request_id', 'user_id']);
        r := r || pg_temp.check_columns('trip_crew_member', array[
            'request_id|uuid|NN|TripPreparationStore.saveCrew(requestId): UUID',
            'role|character varying(32)|NN|Assignment.role: enum Role',
            'user_id|uuid|NN|Assignment.userId: UUID',
            'extra_guard|boolean|NN|Assignment.extraGuard: boolean']);
        r := r || pg_temp.check_not_null('trip_crew_member', c, v);
        execute pg_temp.sql_ins('trip_crew_member', c, v);
        r := r || pg_temp.expect_err('повтор (request_id, user_id)',
            pg_temp.sql_ins('trip_crew_member', c, v, 'role', '''MEDIC'''), '23505', 'trip_crew_member_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-24', 'FR-9, FR-11', 'trip_crew_member: PK, колонки Assignment, NOT NULL', r);
end $$;

-- CASE DB-25 | FR-9, FR-30 | trip_crew_member: внешние ключи request_id (CASCADE) и user_id (NO ACTION) | Ожидается: отсутствующие заявка/сотрудник -> 23503 с именем FK; удаление заявки удаляет команду; удаление назначенного сотрудника -> 23503
do $$
declare
    r text[] := '{}'; v_org uuid; v_req uuid; v_user uuid;
    c text[] := array['request_id', 'role', 'user_id', 'extra_guard'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_user := pg_temp.f_user(v_org, 'MEDIC');
        v := array[quote_literal(v_req), '''MEDIC''', quote_literal(v_user), 'false'];
        r := r || pg_temp.check_fk('trip_crew_member', 'trip_crew_member_request_id_fkey', 'request_id', 'caravan_request', 'id', 'c', c, v);
        r := r || pg_temp.check_fk('trip_crew_member', 'trip_crew_member_user_id_fkey', 'user_id', 'app_user', 'id', 'a', c, v);
        execute pg_temp.sql_ins('trip_crew_member', c, v);
        r := r || pg_temp.check_on_delete('trip_crew_member_request_id_fkey', 'c', format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from trip_crew_member where request_id = %L', v_req));
        r := r || pg_temp.check_on_delete('trip_crew_member_user_id_fkey', 'a', format('delete from app_user where id = %L', v_user), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-25', 'FR-9, FR-30', 'trip_crew_member: FK request_id (CASCADE), user_id (NO ACTION)', r);
end $$;

-- CASE DB-26 | FR-9, FR-10 | trip_crew_member: CHECK роли, CHECK доп. охраны, уникальность ведущей роли uq_trip_crew_lead | Ожидается: CARAVAN_MASTER/GUARD/MEDIC приняты, DISPATCHER -> 23514/trip_crew_member_role_check; extra_guard у MEDIC -> 23514/trip_crew_member_check; второй основной GUARD -> 23505/uq_trip_crew_lead, второй GUARD с extra_guard принят
do $$
declare r text[] := '{}'; v_org uuid; v_req uuid; u1 uuid; u2 uuid; u3 uuid; s text;
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        u1 := pg_temp.f_user(v_org, 'GUARD');
        u2 := pg_temp.f_user(v_org, 'GUARD');
        u3 := pg_temp.f_user(v_org, 'MEDIC');
        foreach s in array array['CARAVAN_MASTER', 'GUARD', 'MEDIC'] loop
            r := r || pg_temp.expect_ok('role = ' || s,
                format('insert into trip_crew_member (request_id, role, user_id) values (%L, %L, %L)', v_req, s, u3));
        end loop;
        r := r || pg_temp.expect_err('role = DISPATCHER',
            format('insert into trip_crew_member (request_id, role, user_id) values (%L, %L, %L)', v_req, 'DISPATCHER', u3),
            '23514', 'trip_crew_member_role_check');
        r := r || pg_temp.expect_err('extra_guard = true у MEDIC',
            format('insert into trip_crew_member (request_id, role, user_id, extra_guard) values (%L, %L, %L, true)', v_req, 'MEDIC', u3),
            '23514', 'trip_crew_member_check');
        insert into trip_crew_member (request_id, role, user_id) values (v_req, 'GUARD', u1);
        r := r || pg_temp.expect_err('второй основной GUARD',
            format('insert into trip_crew_member (request_id, role, user_id) values (%L, %L, %L)', v_req, 'GUARD', u2),
            '23505', 'uq_trip_crew_lead');
        r := r || pg_temp.expect_ok('второй GUARD с extra_guard = true',
            format('insert into trip_crew_member (request_id, role, user_id, extra_guard) values (%L, %L, %L, true)', v_req, 'GUARD', u2));
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-26', 'FR-9, FR-10', 'trip_crew_member: trip_crew_member_role_check, trip_crew_member_check, uq_trip_crew_lead', r);
end $$;

-- =====================================================================================================
-- cargo_manifest, cargo_manifest_item  <- TripPreparationStore.saveManifest / manifest (Manifest, CargoItem; V8)
-- =====================================================================================================

-- CASE DB-27 | FR-12 | cargo_manifest: первичный ключ request_id, колонки по TripPreparation.Manifest, NOT NULL | Ожидается: cargo_manifest_pkey(request_id uuid); 2 колонки = 2 поля; NULL в NOT NULL -> 23502; второй манифест заявки -> 23505/cargo_manifest_pkey
do $$
declare r text[] := '{}'; v_req uuid; c text[] := array['request_id', 'note']; v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_req), '''Пломбы целы'''];
        r := r || pg_temp.check_pk('cargo_manifest', array['request_id']);
        r := r || pg_temp.check_columns('cargo_manifest', array[
            'request_id|uuid|NN|TripPreparationStore.saveManifest(requestId): UUID',
            'note|character varying(2000)|NN|Manifest.note: String']);
        r := r || pg_temp.check_not_null('cargo_manifest', c, v);
        execute pg_temp.sql_ins('cargo_manifest', c, v);
        r := r || pg_temp.expect_err('второй манифест той же заявки',
            pg_temp.sql_ins('cargo_manifest', c, v, 'note', '''другой'''), '23505', 'cargo_manifest_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-27', 'FR-12', 'cargo_manifest: PK, колонки Manifest, NOT NULL', r);
end $$;

-- CASE DB-28 | FR-12 | cargo_manifest: внешний ключ request_id | Ожидается: FK -> caravan_request(id) ON DELETE CASCADE; отсутствующая заявка -> 23503/cargo_manifest_request_id_fkey; удаление заявки удаляет манифест
do $$
declare r text[] := '{}'; v_req uuid; c text[] := array['request_id', 'note']; v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_req), '''DBT'''];
        r := r || pg_temp.check_fk('cargo_manifest', 'cargo_manifest_request_id_fkey', 'request_id', 'caravan_request', 'id', 'c', c, v);
        execute pg_temp.sql_ins('cargo_manifest', c, v);
        r := r || pg_temp.check_on_delete('cargo_manifest_request_id_fkey', 'c', format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from cargo_manifest where request_id = %L', v_req));
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-28', 'FR-12', 'cargo_manifest: FK request_id (CASCADE)', r);
end $$;

-- CASE DB-29 | FR-12 | cargo_manifest_item: первичный ключ (request_id, position), колонки по TripPreparation.CargoItem, NOT NULL | Ожидается: cargo_manifest_item_pkey(request_id uuid, position integer); 7 колонок = 7 полей; NULL в NOT NULL -> 23502; повтор позиции -> 23505/cargo_manifest_item_pkey
do $$
declare
    r text[] := '{}'; v_req uuid;
    c text[] := array['request_id', 'position', 'name', 'quantity', 'unit', 'packaging', 'seal_code'];
    v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        insert into cargo_manifest (request_id, note) values (v_req, 'DBT');
        v := array[quote_literal(v_req), '1', '''Вода''', '10', '''бут''', '''ящик''', '''S-1'''];
        r := r || pg_temp.check_pk('cargo_manifest_item', array['request_id', 'position']);
        r := r || pg_temp.check_columns('cargo_manifest_item', array[
            'request_id|uuid|NN|TripPreparationStore.saveManifest(requestId): UUID',
            'position|integer|NN|TripPreparationStore.saveManifest(position): int',
            'name|character varying(255)|NN|CargoItem.name: String',
            'quantity|integer|NN|CargoItem.quantity: Integer',
            'unit|character varying(32)|NN|CargoItem.unit: String',
            'packaging|character varying(255)|NN|CargoItem.packaging: String',
            'seal_code|character varying(64)|NN|CargoItem.sealCode: String']);
        r := r || pg_temp.check_not_null('cargo_manifest_item', c, v);
        execute pg_temp.sql_ins('cargo_manifest_item', c, v);
        r := r || pg_temp.expect_err('повтор позиции',
            pg_temp.sql_ins('cargo_manifest_item', c, v, 'name', '''Еда'''), '23505', 'cargo_manifest_item_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-29', 'FR-12', 'cargo_manifest_item: PK, колонки CargoItem, NOT NULL', r);
end $$;

-- CASE DB-30 | FR-12 | cargo_manifest_item: внешний ключ request_id -> cargo_manifest | Ожидается: FK -> cargo_manifest(request_id) ON DELETE CASCADE; позиция без манифеста -> 23503/cargo_manifest_item_request_id_fkey; удаление манифеста и (цепочкой) заявки удаляет позиции
do $$
declare
    r text[] := '{}'; v_req uuid;
    c text[] := array['request_id', 'position', 'name', 'quantity', 'unit', 'packaging', 'seal_code'];
    v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        insert into cargo_manifest (request_id, note) values (v_req, 'DBT');
        v := array[quote_literal(v_req), '1', '''Вода''', '10', '''бут''', '''ящик''', '''S-1'''];
        r := r || pg_temp.check_fk('cargo_manifest_item', 'cargo_manifest_item_request_id_fkey', 'request_id', 'cargo_manifest', 'request_id', 'c', c, v);
        execute pg_temp.sql_ins('cargo_manifest_item', c, v);
        r := r || pg_temp.check_on_delete('cargo_manifest_item_request_id_fkey', 'c', format('delete from cargo_manifest where request_id = %L', v_req),
            format('select count(*) from cargo_manifest_item where request_id = %L', v_req));
        r := r || pg_temp.check_on_delete('caravan_request -> cargo_manifest -> cargo_manifest_item', 'c',
            format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from cargo_manifest_item where request_id = %L', v_req));
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-30', 'FR-12', 'cargo_manifest_item: FK request_id -> cargo_manifest (CASCADE)', r);
end $$;

-- CASE DB-31 | FR-12 | cargo_manifest_item: CHECK position > 0 и quantity > 0 | Ожидается: 1 принято; 0 -> 23514 (cargo_manifest_item_position_check, cargo_manifest_item_quantity_check)
do $$
declare r text[] := '{}'; v_req uuid; tpl text;
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        insert into cargo_manifest (request_id, note) values (v_req, 'DBT');
        tpl := 'insert into cargo_manifest_item values (%L, %s, ''Вода'', %s, ''бут'', ''ящик'', ''S-1'')';
        r := r || pg_temp.expect_ok('position = 1, quantity = 1', format(tpl, v_req, 1, 1));
        r := r || pg_temp.expect_err('position = 0', format(tpl, v_req, 0, 1), '23514', 'cargo_manifest_item_position_check');
        r := r || pg_temp.expect_err('quantity = 0', format(tpl, v_req, 2, 0), '23514', 'cargo_manifest_item_quantity_check');
        r := r || pg_temp.expect_err('quantity = -1', format(tpl, v_req, 3, -1), '23514', 'cargo_manifest_item_quantity_check');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-31', 'FR-12', 'cargo_manifest_item: CHECK position > 0, quantity > 0', r);
end $$;

-- =====================================================================================================
-- supply_stock, trip_supply_reservation  <- TripPreparationStore (SupplyLine, SupplyBalance; V8)
-- =====================================================================================================

-- CASE DB-32 | FR-8, FR-10 | supply_stock: первичный ключ (organization_id, kind), колонки по SupplyLine/SupplyBalance, NOT NULL | Ожидается: supply_stock_pkey(organization_id uuid, kind varchar(32)); 3 колонки = 3 поля; NULL в NOT NULL -> 23502; повтор (организация, вид) -> 23505/supply_stock_pkey
do $$
declare r text[] := '{}'; v_org uuid; c text[] := array['organization_id', 'kind', 'quantity']; v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v := array[quote_literal(v_org), '''WATER''', '100'];
        r := r || pg_temp.check_pk('supply_stock', array['organization_id', 'kind']);
        r := r || pg_temp.check_columns('supply_stock', array[
            'organization_id|uuid|NN|TripPreparationStore.receiveStock(organizationId): UUID',
            'kind|character varying(32)|NN|SupplyLine.kind: enum SupplyKind',
            'quantity|bigint|NN|TripPreparationStore.availableStock: long']);
        r := r || pg_temp.check_not_null('supply_stock', c, v);
        execute pg_temp.sql_ins('supply_stock', c, v);
        r := r || pg_temp.expect_err('повтор (organization_id, kind)',
            pg_temp.sql_ins('supply_stock', c, v, 'quantity', '5'), '23505', 'supply_stock_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-32', 'FR-8, FR-10', 'supply_stock: PK, колонки SupplyLine/SupplyBalance, NOT NULL', r);
end $$;

-- CASE DB-33 | FR-24 | supply_stock: внешний ключ organization_id | Ожидается: FK -> organization(id) ON DELETE NO ACTION; отсутствующая организация -> 23503/supply_stock_organization_id_fkey; удаление организации со складом -> 23503
do $$
declare r text[] := '{}'; v_org uuid; c text[] := array['organization_id', 'kind', 'quantity']; v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v := array[quote_literal(v_org), '''FOOD''', '1'];
        r := r || pg_temp.check_fk('supply_stock', 'supply_stock_organization_id_fkey', 'organization_id', 'organization', 'id', 'a', c, v);
        execute pg_temp.sql_ins('supply_stock', c, v);
        r := r || pg_temp.check_on_delete('supply_stock_organization_id_fkey', 'a', format('delete from organization where id = %L', v_org), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-33', 'FR-24', 'supply_stock: FK organization_id', r);
end $$;

-- CASE DB-34 | FR-8, FR-10 | supply_stock: CHECK вида припаса и неотрицательного остатка | Ожидается: 5 видов SupplyKind приняты, 'AMMO' -> 23514/supply_stock_kind_check; quantity 0 принято, -1 -> 23514/supply_stock_quantity_check
do $$
declare r text[] := '{}'; v_org uuid; s text;
begin
    begin
        v_org := pg_temp.f_org();
        foreach s in array array['WATER', 'FOOD', 'AMMUNITION', 'REPAIR_KIT', 'MEDICAL'] loop
            r := r || pg_temp.expect_ok('kind = ' || s, format('insert into supply_stock values (%L, %L, 1)', v_org, s));
        end loop;
        r := r || pg_temp.expect_err('kind = AMMO', format('insert into supply_stock values (%L, %L, 1)', v_org, 'AMMO'),
            '23514', 'supply_stock_kind_check');
        r := r || pg_temp.expect_ok('quantity = 0', format('insert into supply_stock values (%L, %L, 0)', v_org, 'WATER'));
        r := r || pg_temp.expect_err('quantity = -1', format('insert into supply_stock values (%L, %L, -1)', v_org, 'WATER'),
            '23514', 'supply_stock_quantity_check');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-34', 'FR-8, FR-10', 'supply_stock: supply_stock_kind_check, supply_stock_quantity_check', r);
end $$;

-- CASE DB-35 | FR-8, FR-10 | trip_supply_reservation: первичный ключ (request_id, kind), колонки по SupplyLine, NOT NULL | Ожидается: trip_supply_reservation_pkey(request_id uuid, kind varchar(32)); 3 колонки = 3 поля; NULL в NOT NULL -> 23502; повтор (заявка, вид) -> 23505/trip_supply_reservation_pkey
do $$
declare r text[] := '{}'; v_req uuid; c text[] := array['request_id', 'kind', 'quantity']; v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_req), '''WATER''', '10'];
        r := r || pg_temp.check_pk('trip_supply_reservation', array['request_id', 'kind']);
        r := r || pg_temp.check_columns('trip_supply_reservation', array[
            'request_id|uuid|NN|TripPreparationStore.saveSupplies(requestId): UUID',
            'kind|character varying(32)|NN|SupplyLine.kind: enum SupplyKind',
            'quantity|integer|NN|SupplyLine.quantity: Integer']);
        r := r || pg_temp.check_not_null('trip_supply_reservation', c, v);
        execute pg_temp.sql_ins('trip_supply_reservation', c, v);
        r := r || pg_temp.expect_err('повтор (request_id, kind)',
            pg_temp.sql_ins('trip_supply_reservation', c, v, 'quantity', '3'), '23505', 'trip_supply_reservation_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-35', 'FR-8, FR-10', 'trip_supply_reservation: PK, колонки SupplyLine, NOT NULL', r);
end $$;

-- CASE DB-36 | FR-10 | trip_supply_reservation: внешний ключ request_id | Ожидается: FK -> caravan_request(id) ON DELETE CASCADE; отсутствующая заявка -> 23503/trip_supply_reservation_request_id_fkey; удаление заявки удаляет резерв
do $$
declare r text[] := '{}'; v_req uuid; c text[] := array['request_id', 'kind', 'quantity']; v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_req), '''FOOD''', '2'];
        r := r || pg_temp.check_fk('trip_supply_reservation', 'trip_supply_reservation_request_id_fkey', 'request_id', 'caravan_request', 'id', 'c', c, v);
        execute pg_temp.sql_ins('trip_supply_reservation', c, v);
        r := r || pg_temp.check_on_delete('trip_supply_reservation_request_id_fkey', 'c', format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from trip_supply_reservation where request_id = %L', v_req));
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-36', 'FR-10', 'trip_supply_reservation: FK request_id (CASCADE)', r);
end $$;

-- CASE DB-37 | FR-8, FR-10 | trip_supply_reservation: CHECK вида припаса и положительного количества | Ожидается: MEDICAL принято, 'medical' -> 23514/trip_supply_reservation_kind_check; quantity 1 принято, 0 -> 23514/trip_supply_reservation_quantity_check
do $$
declare r text[] := '{}'; v_req uuid;
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        r := r || pg_temp.expect_ok('kind = MEDICAL, quantity = 1', format('insert into trip_supply_reservation values (%L, %L, 1)', v_req, 'MEDICAL'));
        r := r || pg_temp.expect_err('kind = medical (регистр)', format('insert into trip_supply_reservation values (%L, %L, 1)', v_req, 'medical'),
            '23514', 'trip_supply_reservation_kind_check');
        r := r || pg_temp.expect_err('quantity = 0', format('insert into trip_supply_reservation values (%L, %L, 0)', v_req, 'WATER'),
            '23514', 'trip_supply_reservation_quantity_check');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-37', 'FR-8, FR-10', 'trip_supply_reservation: kind_check, quantity_check', r);
end $$;

-- =====================================================================================================
-- delivery_confirmation  <- TripPreparationStore.insertDelivery / delivery (TripPreparation.Delivery; V8)
-- =====================================================================================================

-- CASE DB-38 | FR-15 | delivery_confirmation: первичный ключ request_id, колонки по TripPreparation.Delivery, NOT NULL | Ожидается: delivery_confirmation_pkey(request_id uuid); 11 колонок = 11 полей; NULL в NOT NULL -> 23502; второе подтверждение заявки -> 23505/delivery_confirmation_pkey
do $$
declare
    r text[] := '{}'; v_org uuid; v_req uuid; v_user uuid;
    c text[] := array['request_id', 'event_id', 'actor_id', 'seal_code', 'seal_intact', 'seal_matches', 'recipient', 'note',
                      'delivered_at', 'latitude', 'longitude'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_user := pg_temp.f_user(v_org, 'CARAVAN_MASTER');
        v := array[quote_literal(v_req), quote_literal(gen_random_uuid()), quote_literal(v_user), '''S-1''', 'true', 'true',
                   '''Склад Novac''', '''Принято''', 'now()', '36.1', '-115.1'];
        r := r || pg_temp.check_pk('delivery_confirmation', array['request_id']);
        r := r || pg_temp.check_columns('delivery_confirmation', array[
            'request_id|uuid|NN|TripPreparationStore.insertDelivery(requestId): UUID',
            'event_id|uuid|NN|Delivery.eventId: UUID',
            'actor_id|uuid|NN|Delivery.actorId: UUID',
            'seal_code|character varying(64)|NN|Delivery.sealCode: String',
            'seal_intact|boolean|NN|Delivery.sealIntact: boolean',
            'seal_matches|boolean|NN|Delivery.sealMatches: boolean',
            'recipient|character varying(255)|NN|Delivery.recipient: String',
            'note|character varying(2000)|NN|Delivery.note: String',
            'delivered_at|timestamp with time zone|NN|Delivery.deliveredAt: OffsetDateTime',
            'latitude|double precision|NN|Delivery.latitude: double',
            'longitude|double precision|NN|Delivery.longitude: double']);
        r := r || pg_temp.check_not_null('delivery_confirmation', c, v);
        execute pg_temp.sql_ins('delivery_confirmation', c, v);
        r := r || pg_temp.expect_err('второе подтверждение той же заявки',
            pg_temp.sql_ins('delivery_confirmation', c, v, 'event_id', quote_literal(gen_random_uuid())), '23505', 'delivery_confirmation_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-38', 'FR-15', 'delivery_confirmation: PK, колонки Delivery, NOT NULL', r);
end $$;

-- CASE DB-39 | FR-15 | delivery_confirmation: внешние ключи request_id (CASCADE) и actor_id (NO ACTION) | Ожидается: отсутствующие заявка/исполнитель -> 23503 с именем FK; удаление заявки удаляет подтверждение; удаление исполнителя -> 23503
do $$
declare
    r text[] := '{}'; v_org uuid; v_req uuid; v_user uuid;
    c text[] := array['request_id', 'event_id', 'actor_id', 'seal_code', 'seal_intact', 'seal_matches', 'recipient', 'note',
                      'delivered_at', 'latitude', 'longitude'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_user := pg_temp.f_user(v_org, 'CARAVAN_MASTER');
        v := array[quote_literal(v_req), quote_literal(gen_random_uuid()), quote_literal(v_user), '''S-1''', 'true', 'true',
                   '''Склад''', '''Принято''', 'now()', '0', '0'];
        r := r || pg_temp.check_fk('delivery_confirmation', 'delivery_confirmation_request_id_fkey', 'request_id', 'caravan_request', 'id', 'c', c, v);
        r := r || pg_temp.check_fk('delivery_confirmation', 'delivery_confirmation_actor_id_fkey', 'actor_id', 'app_user', 'id', 'a', c, v);
        execute pg_temp.sql_ins('delivery_confirmation', c, v);
        r := r || pg_temp.check_on_delete('delivery_confirmation_request_id_fkey', 'c', format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from delivery_confirmation where request_id = %L', v_req));
        r := r || pg_temp.check_on_delete('delivery_confirmation_actor_id_fkey', 'a', format('delete from app_user where id = %L', v_user), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-39', 'FR-15', 'delivery_confirmation: FK request_id (CASCADE), actor_id (NO ACTION)', r);
end $$;

-- CASE DB-40 | FR-15, RL-3 | delivery_confirmation: UNIQUE event_id (повторная отправка с устройства) и CHECK координат | Ожидается: тот же event_id у другой заявки -> 23505/delivery_confirmation_event_id_key; широта ±90 и долгота ±180 приняты; 90.000001 / -90.000001 / 180.000001 / -180.000001 -> 23514 (latitude_check, longitude_check)
do $$
declare r text[] := '{}'; v_org uuid; v_req uuid; v_req2 uuid; v_user uuid; v_ev uuid := gen_random_uuid(); tpl text;
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_req2 := pg_temp.f_req(v_org);
        v_user := pg_temp.f_user(v_org, 'CARAVAN_MASTER');
        tpl := 'insert into delivery_confirmation values (%L, %L, %L, ''S'', true, true, ''R'', ''N'', now(), %s, %s)';
        execute format(tpl, v_req, v_ev, v_user, 0, 0);
        r := r || pg_temp.expect_err('тот же event_id у другой заявки', format(tpl, v_req2, v_ev, v_user, 0, 0),
            '23505', 'delivery_confirmation_event_id_key');
        r := r || pg_temp.expect_ok('latitude = 90, longitude = 180', format(tpl, v_req2, gen_random_uuid(), v_user, 90, 180));
        r := r || pg_temp.expect_ok('latitude = -90, longitude = -180', format(tpl, v_req2, gen_random_uuid(), v_user, -90, -180));
        r := r || pg_temp.expect_err('latitude = 90.000001', format(tpl, v_req2, gen_random_uuid(), v_user, 90.000001, 0),
            '23514', 'delivery_confirmation_latitude_check');
        r := r || pg_temp.expect_err('latitude = -90.000001', format(tpl, v_req2, gen_random_uuid(), v_user, -90.000001, 0),
            '23514', 'delivery_confirmation_latitude_check');
        r := r || pg_temp.expect_err('longitude = 180.000001', format(tpl, v_req2, gen_random_uuid(), v_user, 0, 180.000001),
            '23514', 'delivery_confirmation_longitude_check');
        r := r || pg_temp.expect_err('longitude = -180.000001', format(tpl, v_req2, gen_random_uuid(), v_user, 0, -180.000001),
            '23514', 'delivery_confirmation_longitude_check');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-40', 'FR-15, RL-3', 'delivery_confirmation: event_id_key, latitude_check, longitude_check', r);
end $$;

-- =====================================================================================================
-- trip_field_event  <- TripOperationsStore.addEvent / events (TripOperations.Event; V9)
-- =====================================================================================================

-- CASE DB-41 | FR-18, FR-19, RL-3 | trip_field_event: первичный ключ event_id, колонки по TripOperations.Event, NOT NULL | Ожидается: trip_field_event_pkey(event_id uuid); 7 колонок = 7 полей; NULL в NOT NULL -> 23502; повтор event_id (повторная отправка) -> 23505/trip_field_event_pkey
do $$
declare
    r text[] := '{}'; v_org uuid; v_req uuid; v_user uuid; v_id uuid := gen_random_uuid();
    c text[] := array['event_id', 'request_id', 'actor_id', 'kind', 'occurred_at', 'document'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_user := pg_temp.f_user(v_org, 'CARAVAN_MASTER');
        v := array[quote_literal(v_id), quote_literal(v_req), quote_literal(v_user), '''CHECKPOINT''', 'now()', '''{"note": "DBT"}'''];
        r := r || pg_temp.check_pk('trip_field_event', array['event_id']);
        r := r || pg_temp.check_columns('trip_field_event', array[
            'event_id|uuid|NN|Event.eventId: UUID',
            'request_id|uuid|NN|TripOperationsStore.addEvent(requestId): UUID',
            'actor_id|uuid|NN|Event.actorId: UUID',
            'kind|character varying(16)|NN|Event.kind: enum Kind',
            'occurred_at|timestamp with time zone|NN|Event.occurredAt: OffsetDateTime',
            'sequence_no|bigint|NN|TripOperationsStore.events (order by sequence_no): long',
            'document|jsonb|NN|TripOperationsStore.write(Event): JSON Event']);
        r := r || pg_temp.check_not_null('trip_field_event', c, v);
        execute pg_temp.sql_ins('trip_field_event', c, v);
        r := r || pg_temp.expect_err('повтор event_id',
            pg_temp.sql_ins('trip_field_event', c, v, 'kind', '''GATE'''), '23505', 'trip_field_event_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-41', 'FR-18, FR-19, RL-3', 'trip_field_event: PK, колонки Event, NOT NULL', r);
end $$;

-- CASE DB-42 | FR-18 | trip_field_event: внешние ключи request_id (CASCADE) и actor_id (NO ACTION) | Ожидается: отсутствующие заявка/исполнитель -> 23503 с именем FK; удаление заявки удаляет события; удаление исполнителя -> 23503
do $$
declare
    r text[] := '{}'; v_org uuid; v_req uuid; v_user uuid;
    c text[] := array['event_id', 'request_id', 'actor_id', 'kind', 'occurred_at', 'document'];
    v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_user := pg_temp.f_user(v_org, 'CARAVAN_MASTER');
        v := array[quote_literal(gen_random_uuid()), quote_literal(v_req), quote_literal(v_user), '''CHECKPOINT''', 'now()', '''{}'''];
        r := r || pg_temp.check_fk('trip_field_event', 'trip_field_event_request_id_fkey', 'request_id', 'caravan_request', 'id', 'c', c, v);
        r := r || pg_temp.check_fk('trip_field_event', 'trip_field_event_actor_id_fkey', 'actor_id', 'app_user', 'id', 'a', c, v);
        execute pg_temp.sql_ins('trip_field_event', c, v);
        r := r || pg_temp.check_on_delete('trip_field_event_request_id_fkey', 'c', format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from trip_field_event where request_id = %L', v_req));
        r := r || pg_temp.check_on_delete('trip_field_event_actor_id_fkey', 'a', format('delete from app_user where id = %L', v_user), null);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-42', 'FR-18', 'trip_field_event: FK request_id (CASCADE), actor_id (NO ACTION)', r);
end $$;

-- CASE DB-43 | FR-18, RL-3 | trip_field_event: CHECK вида события, однократность этапов LOADED/DEPARTED (uq_trip_field_stage), identity sequence_no | Ожидается: 5 видов Kind приняты, 'DELIVERY' -> 23514/trip_field_event_kind_check; повтор LOADED или DEPARTED заявки -> 23505/uq_trip_field_stage, повтор CHECKPOINT, GATE и INCIDENT принят; явный sequence_no -> 428C9; sequence_no растёт
do $$
declare r text[] := '{}'; v_org uuid; v_req uuid; v_user uuid; s text; n1 bigint; n2 bigint; tpl text;
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_user := pg_temp.f_user(v_org, 'CARAVAN_MASTER');
        tpl := 'insert into trip_field_event (event_id, request_id, actor_id, kind, occurred_at, document) values (%L, %L, %L, %L, now(), ''{}'')';
        foreach s in array array['LOADED', 'DEPARTED', 'CHECKPOINT', 'GATE', 'INCIDENT'] loop
            r := r || pg_temp.expect_ok('kind = ' || s, format(tpl, gen_random_uuid(), v_req, v_user, s));
        end loop;
        r := r || pg_temp.expect_err('kind = DELIVERY', format(tpl, gen_random_uuid(), v_req, v_user, 'DELIVERY'),
            '23514', 'trip_field_event_kind_check');
        foreach s in array array['LOADED', 'DEPARTED'] loop
            execute format(tpl, gen_random_uuid(), v_req, v_user, s);
            r := r || pg_temp.expect_err('второй ' || s || ' той же заявки',
                format(tpl, gen_random_uuid(), v_req, v_user, s), '23505', 'uq_trip_field_stage');
        end loop;
        foreach s in array array['CHECKPOINT', 'GATE', 'INCIDENT'] loop
            execute format(tpl, gen_random_uuid(), v_req, v_user, s);
            r := r || pg_temp.expect_ok('второй ' || s || ' той же заявки',
                format(tpl, gen_random_uuid(), v_req, v_user, s));
        end loop;
        r := r || pg_temp.expect_err('явное значение sequence_no',
            format('insert into trip_field_event values (%L, %L, %L, %L, now(), 1, ''{}'')', gen_random_uuid(), v_req, v_user, 'GATE'),
            '428C9', null);
        select min(sequence_no), max(sequence_no) into n1, n2 from trip_field_event where request_id = v_req;
        r := r || pg_temp.expect_true('sequence_no назначен и растёт (' || n1 || ' < ' || n2 || ')', n1 < n2, n1 || '/' || n2);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-43', 'FR-18, RL-3', 'trip_field_event: kind_check, uq_trip_field_stage, identity sequence_no', r);
end $$;

-- =====================================================================================================
-- trip_reception, trip_recovery_request, trip_finance_report  <- TripOperationsStore (JSON-документы; V9)
-- =====================================================================================================

-- CASE DB-44 | FR-16, FR-17 | trip_reception: первичный ключ request_id, колонки по TripOperations.Reception, NOT NULL | Ожидается: trip_reception_pkey(request_id uuid); 2 колонки = 2 поля; NULL в NOT NULL -> 23502; вторая сверка заявки -> 23505/trip_reception_pkey
do $$
declare r text[] := '{}'; v_req uuid; c text[] := array['request_id', 'document']; v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_req), '''{"matches": true}'''];
        r := r || pg_temp.check_pk('trip_reception', array['request_id']);
        r := r || pg_temp.check_columns('trip_reception', array[
            'request_id|uuid|NN|TripOperationsStore.addReception(requestId): UUID',
            'document|jsonb|NN|TripOperationsStore.write(Reception): JSON Reception']);
        r := r || pg_temp.check_not_null('trip_reception', c, v);
        execute pg_temp.sql_ins('trip_reception', c, v);
        r := r || pg_temp.expect_err('вторая сверка той же заявки', pg_temp.sql_ins('trip_reception', c, v, 'document', '''{}'''),
            '23505', 'trip_reception_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-44', 'FR-16, FR-17', 'trip_reception: PK, колонки Reception, NOT NULL', r);
end $$;

-- CASE DB-45 | FR-16 | trip_reception: внешний ключ request_id | Ожидается: FK -> caravan_request(id) ON DELETE CASCADE; отсутствующая заявка -> 23503/trip_reception_request_id_fkey; удаление заявки удаляет сверку
do $$
declare r text[] := '{}'; v_req uuid; c text[] := array['request_id', 'document']; v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_req), '''{}'''];
        r := r || pg_temp.check_fk('trip_reception', 'trip_reception_request_id_fkey', 'request_id', 'caravan_request', 'id', 'c', c, v);
        execute pg_temp.sql_ins('trip_reception', c, v);
        r := r || pg_temp.check_on_delete('trip_reception_request_id_fkey', 'c', format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from trip_reception where request_id = %L', v_req));
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-45', 'FR-16', 'trip_reception: FK request_id (CASCADE)', r);
end $$;

-- CASE DB-46 | FR-21 | trip_recovery_request: первичный ключ incident_id, колонки по TripOperations.Recovery, NOT NULL | Ожидается: trip_recovery_request_pkey(incident_id uuid); 2 колонки = 2 поля; NULL в NOT NULL -> 23502; второй RecoveryRequest на инцидент -> 23505/trip_recovery_request_pkey
do $$
declare r text[] := '{}'; v_org uuid; v_req uuid; v_ev uuid; c text[] := array['incident_id', 'document']; v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_ev := pg_temp.f_event(v_req, pg_temp.f_user(v_org, 'CARAVAN_MASTER'), 'INCIDENT');
        v := array[quote_literal(v_ev), '''{"kind": "EVACUATION"}'''];
        r := r || pg_temp.check_pk('trip_recovery_request', array['incident_id']);
        r := r || pg_temp.check_columns('trip_recovery_request', array[
            'incident_id|uuid|NN|Recovery.incidentId: UUID',
            'document|jsonb|NN|TripOperationsStore.write(Recovery): JSON Recovery']);
        r := r || pg_temp.check_not_null('trip_recovery_request', c, v);
        execute pg_temp.sql_ins('trip_recovery_request', c, v);
        r := r || pg_temp.expect_err('второй RecoveryRequest на тот же инцидент',
            pg_temp.sql_ins('trip_recovery_request', c, v, 'document', '''{}'''), '23505', 'trip_recovery_request_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-46', 'FR-21', 'trip_recovery_request: PK, колонки Recovery, NOT NULL', r);
end $$;

-- CASE DB-47 | FR-19, FR-21 | trip_recovery_request: внешний ключ incident_id -> trip_field_event | Ожидается: FK -> trip_field_event(event_id) ON DELETE CASCADE; отсутствующий инцидент -> 23503/trip_recovery_request_incident_id_fkey; удаление события и (цепочкой) заявки удаляет запрос
do $$
declare r text[] := '{}'; v_org uuid; v_req uuid; v_ev uuid; c text[] := array['incident_id', 'document']; v text[];
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        v_ev := pg_temp.f_event(v_req, pg_temp.f_user(v_org, 'CARAVAN_MASTER'), 'INCIDENT');
        v := array[quote_literal(v_ev), '''{}'''];
        r := r || pg_temp.check_fk('trip_recovery_request', 'trip_recovery_request_incident_id_fkey', 'incident_id', 'trip_field_event', 'event_id', 'c', c, v);
        execute pg_temp.sql_ins('trip_recovery_request', c, v);
        r := r || pg_temp.check_on_delete('trip_recovery_request_incident_id_fkey', 'c', format('delete from trip_field_event where event_id = %L', v_ev),
            format('select count(*) from trip_recovery_request where incident_id = %L', v_ev));
        r := r || pg_temp.check_on_delete('caravan_request -> trip_field_event -> trip_recovery_request', 'c',
            format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from trip_recovery_request where incident_id = %L', v_ev));
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-47', 'FR-19, FR-21', 'trip_recovery_request: FK incident_id (CASCADE)', r);
end $$;

-- CASE DB-48 | FR-22 | trip_finance_report: первичный ключ request_id, колонки по TripOperations.FinanceReport, NOT NULL | Ожидается: trip_finance_report_pkey(request_id uuid); 2 колонки = 2 поля; NULL в NOT NULL -> 23502; второй отчёт заявки -> 23505/trip_finance_report_pkey
do $$
declare r text[] := '{}'; v_req uuid; c text[] := array['request_id', 'document']; v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_req), '''{"totalCaps": 100}'''];
        r := r || pg_temp.check_pk('trip_finance_report', array['request_id']);
        r := r || pg_temp.check_columns('trip_finance_report', array[
            'request_id|uuid|NN|TripOperationsStore.saveReport(requestId): UUID',
            'document|jsonb|NN|TripOperationsStore.write(FinanceReport): JSON FinanceReport']);
        r := r || pg_temp.check_not_null('trip_finance_report', c, v);
        execute pg_temp.sql_ins('trip_finance_report', c, v);
        r := r || pg_temp.expect_err('второй отчёт той же заявки', pg_temp.sql_ins('trip_finance_report', c, v, 'document', '''{}'''),
            '23505', 'trip_finance_report_pkey');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-48', 'FR-22', 'trip_finance_report: PK, колонки FinanceReport, NOT NULL', r);
end $$;

-- CASE DB-49 | FR-22 | trip_finance_report: внешний ключ request_id | Ожидается: FK -> caravan_request(id) ON DELETE CASCADE; отсутствующая заявка -> 23503/trip_finance_report_request_id_fkey; удаление заявки удаляет отчёт
do $$
declare r text[] := '{}'; v_req uuid; c text[] := array['request_id', 'document']; v text[];
begin
    begin
        v_req := pg_temp.f_req(pg_temp.f_org());
        v := array[quote_literal(v_req), '''{}'''];
        r := r || pg_temp.check_fk('trip_finance_report', 'trip_finance_report_request_id_fkey', 'request_id', 'caravan_request', 'id', 'c', c, v);
        execute pg_temp.sql_ins('trip_finance_report', c, v);
        r := r || pg_temp.check_on_delete('trip_finance_report_request_id_fkey', 'c', format('delete from caravan_request where id = %L', v_req),
            format('select count(*) from trip_finance_report where request_id = %L', v_req));
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-49', 'FR-22', 'trip_finance_report: FK request_id (CASCADE)', r);
end $$;

-- =====================================================================================================
-- Индексы, обязательные по SAD и миграциям
-- =====================================================================================================

-- CASE DB-50 | FR-4, PF-1 | Индекс реестра рейсов ix_caravan_request_org_created (V6; SAD 10, Vision 9.3) и индекс истории статусов | Ожидается: (organization_id, created_at DESC); запрос реестра «заявки организации, сначала новые» и свёртка истории по списку заявок идут по индексам без сортировки
do $$
declare r text[] := '{}'; v_org uuid; v_req uuid; p text;
begin
    begin
        v_org := pg_temp.f_org();
        v_req := pg_temp.f_req(v_org);
        r := r || pg_temp.check_index('ix_caravan_request_org_created',
            'CREATE INDEX ix_caravan_request_org_created ON public.caravan_request USING btree (organization_id, created_at DESC)');
        r := r || pg_temp.check_index('ix_request_status_history_request',
            'CREATE INDEX ix_request_status_history_request ON public.request_status_history USING btree (request_id, occurred_at)');
        -- планировщику запрещено полное сканирование, чтобы на малом объёме проверить пригодность индекса для запроса
        perform set_config('enable_seqscan', 'off', true);
        p := pg_temp.plan(format('select id from caravan_request where organization_id = %L order by created_at desc limit 50', v_org));
        r := r || pg_temp.expect_true('план реестра: Index Scan по ix_caravan_request_org_created без Sort',
            p like '%ix_caravan_request_org_created%' and p not like '%Sort%', p);
        p := pg_temp.plan(format('select request_id, to_status from request_status_history where request_id = any (array[%L]::uuid[]) order by request_id, occurred_at', v_req));
        r := r || pg_temp.expect_true('план истории: используется ix_request_status_history_request',
            p like '%ix_request_status_history_request%', p);
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-50', 'FR-4, PF-1', 'индексы реестра рейсов и истории статусов', r);
end $$;

-- CASE DB-51 | FR-11, FR-18, FR-26, FR-23 | Прочие индексы миграций: уникальные без учёта регистра, частичные уникальные, индексы выборок | Ожидается: определения uq_organization_name_ci, uq_app_user_login_ci, uq_route_code, uq_trip_crew_lead, uq_trip_field_stage, ix_app_user_org_role, ix_trip_crew_user, ix_trip_field_event_request совпадают с миграциями
do $$
declare r text[] := '{}';
begin
    begin
        r := r || pg_temp.check_index('uq_organization_name_ci',
            'CREATE UNIQUE INDEX uq_organization_name_ci ON public.organization USING btree (lower((name)::text))');
        r := r || pg_temp.check_index('uq_app_user_login_ci',
            'CREATE UNIQUE INDEX uq_app_user_login_ci ON public.app_user USING btree (lower((login)::text))');
        r := r || pg_temp.check_index('uq_route_code',
            'CREATE UNIQUE INDEX uq_route_code ON public.route USING btree (code)');
        r := r || pg_temp.check_index('uq_trip_crew_lead',
            'CREATE UNIQUE INDEX uq_trip_crew_lead ON public.trip_crew_member USING btree (request_id, role) WHERE (NOT extra_guard)');
        -- После pg_dump и восстановления PostgreSQL может привести к text каждый элемент массива отдельно.
        r := r || pg_temp.check_index('uq_trip_field_stage',
            'CREATE UNIQUE INDEX uq_trip_field_stage ON public.trip_field_event USING btree (request_id, kind) WHERE ((kind)::text = ANY ((ARRAY[''LOADED''::character varying, ''DEPARTED''::character varying])::text[]))',
            'CREATE UNIQUE INDEX uq_trip_field_stage ON public.trip_field_event USING btree (request_id, kind) WHERE ((kind)::text = ANY (ARRAY[(''LOADED''::character varying)::text, (''DEPARTED''::character varying)::text]))');
        -- SAD: ix_app_user_org_role (organization_id, role_id); в коде роль хранится строкой (примечание SAD) -> (organization_id, role)
        r := r || pg_temp.check_index('ix_app_user_org_role',
            'CREATE INDEX ix_app_user_org_role ON public.app_user USING btree (organization_id, role) WHERE active');
        r := r || pg_temp.check_index('ix_trip_crew_user',
            'CREATE INDEX ix_trip_crew_user ON public.trip_crew_member USING btree (user_id, request_id)');
        r := r || pg_temp.check_index('ix_trip_field_event_request',
            'CREATE INDEX ix_trip_field_event_request ON public.trip_field_event USING btree (request_id, sequence_no)');
        raise exception using errcode = 'ZZ999';
    exception
        when sqlstate 'ZZ999' then null;
        when others then r := r || ('FAIL:непредвиденная ошибка ' || sqlstate || ' ' || sqlerrm);
    end;
    perform pg_temp.report('DB-51', 'FR-11, FR-18, FR-23, FR-26', 'индексы миграций V3, V4, V8, V9, V10', r);
end $$;

rollback;

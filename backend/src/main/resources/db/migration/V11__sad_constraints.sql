-- Ограничения даталогической модели SAD (DB_Datalogical_ImplementationView), которых не было в V1…V10:
--   caravan_request: CHECK (risk_status IN ('OK', 'STALE', 'NA')), CHECK (risk_score BETWEEN 0 AND 100),
--                    CHECK (cargo_value_caps >= 0);
--   route_segment:   UNIQUE (route_id, ord), CHECK (distance_km > 0).
-- Приложение и раньше не записывало таких значений (RiskService ограничивает балл 0…100, RequestController
-- отклоняет отрицательную ценность груза, RoutePlanner нумерует участки подряд и требует положительную длину);
-- ограничения закрепляют правила на уровне СУБД (тест-кейсы DB-17, DB-21 сценария tests/db/postgresql.sql).
--
-- Миграция идемпотентна и безопасна для существующих данных:
--   * итоги риска вне модели — производные данные, их можно пересчитать: такая заявка переводится в «Н/Д,
--     требует пересчёта» (risk_status = 'NA', балл и рекомендация сброшены), как при недоступном Wasteland Intel;
--   * повтор порядкового номера участка в маршруте устраняется перенумерацией участков этого маршрута подряд
--     с сохранением прежнего порядка (при равных номерах — по id), иначе уникальность не создать;
--   * CHECK по ценности груза и длине участка создаются NOT VALID и проверяются (VALIDATE) сразу, если нарушающих
--     строк нет; иначе ограничение уже действует для новых и изменяемых строк, а миграция пишет WARNING с числом
--     строк и командой VALIDATE CONSTRAINT, которую выполняет администратор после исправления данных.

-- 1. Итоги риска вне модели -> «Н/Д, требует пересчёта».
update caravan_request
   set risk_status = 'NA', risk_score = null, recommendation = null
 where risk_status not in ('OK', 'STALE', 'NA')
    or risk_score not between 0 and 100;

-- 2. Повторы порядкового номера участка внутри маршрута -> перенумерация участков такого маршрута 1, 2, 3…
with duplicated as (
    select distinct route_id from route_segment group by route_id, ord having count(*) > 1
), renumbered as (
    select s.id, row_number() over (partition by s.route_id order by s.ord, s.id) as new_ord
      from route_segment s
     where s.route_id in (select route_id from duplicated)
)
update route_segment s
   set ord = r.new_ord
  from renumbered r
 where s.id = r.id and s.ord <> r.new_ord;

-- 3. UNIQUE (route_id, ord).
do $$
begin
    if not exists (select 1 from pg_constraint
                    where conrelid = 'route_segment'::regclass and conname = 'uq_route_segment_route_ord') then
        alter table route_segment add constraint uq_route_segment_route_ord unique (route_id, ord);
    end if;
end $$;

-- 4. CHECK-ограничения: создаются NOT VALID и проверяются, если нарушающих строк нет.
do $$
declare
    c record;
    v_bad bigint;
begin
    for c in select * from (values
        ('caravan_request', 'ck_caravan_request_risk_status', $c$risk_status in ('OK', 'STALE', 'NA')$c$),
        ('caravan_request', 'ck_caravan_request_risk_score', $c$risk_score between 0 and 100$c$),
        ('caravan_request', 'ck_caravan_request_cargo_value', $c$cargo_value_caps >= 0$c$),
        ('route_segment', 'ck_route_segment_distance', $c$distance_km > 0$c$)
    ) as t(tbl, con, expr)
    loop
        if not exists (select 1 from pg_constraint where conrelid = c.tbl::regclass and conname = c.con) then
            execute format('alter table %I add constraint %I check (%s) not valid', c.tbl, c.con, c.expr);
        end if;
        if exists (select 1 from pg_constraint
                    where conrelid = c.tbl::regclass and conname = c.con and not convalidated) then
            execute format('select count(*) from %I where not (%s)', c.tbl, c.expr) into v_bad;
            if v_bad = 0 then
                execute format('alter table %I validate constraint %I', c.tbl, c.con);
            else
                raise warning '%', format('V11: %s.%s не проверено для существующих строк: нарушают %s строк(и); '
                    'ограничение действует для новых и изменяемых строк, после исправления данных выполните '
                    'ALTER TABLE %I VALIDATE CONSTRAINT %I', c.tbl, c.con, v_bad, c.tbl, c.con);
            end if;
        end if;
    end loop;
end $$;

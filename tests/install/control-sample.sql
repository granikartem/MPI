-- Контрольная выборка PostgreSQL для INSTALL-02…05 (TestPlan 5.2.12, п. 5).
-- Снимается ОДНИМ И ТЕМ ЖЕ запросом до остановки и после запуска; результаты сравниваются diff.
-- Использует только столбцы, существующие в схеме V9 (предыдущая версия 4d90d4d), поэтому
-- одинаково выполняется до и после миграции V10 и после отката. Столбцы V10 проверяются отдельно (в конце).
--
-- Запуск (локальная репетиция):  docker exec -i mpitest-inst-postgres-1 psql -U karavany -d karavany -At -F '|' < tests/install/control-sample.sql
-- Запуск («Гелиос»):             psql -h 127.0.0.1 -p {PG_PORT} -U karavany -d karavany -At -F '|' -f control-sample.sql

select 'organization', count(*),
       md5(coalesce(string_agg(id::text || '/' || tenant_key || '/' || name || '/' || subscription_tier || '/' || status,
                               ',' order by id), ''))
from organization;

select 'app_user', count(*),
       md5(coalesce(string_agg(id::text || '/' || lower(login) || '/' || role || '/' || active::text || '/' || password_hash,
                               ',' order by id), ''))
from app_user;

select 'caravan_request', count(*),
       md5(coalesce(string_agg(id::text || '/' || organization_id::text || '/' || status || '/' || cargo_value_caps
                               || '/' || coalesce(route_id::text, '-') || '/' || coalesce(eta_hours::text, '-'),
                               ',' order by id), ''))
from caravan_request;

select 'request_status_history', count(*),
       md5(coalesce(string_agg(id::text || '/' || request_id::text || '/' || coalesce(from_status, '-') || '/' || to_status,
                               ',' order by id), ''))
from request_status_history;

select 'trip_crew_member', count(*) from trip_crew_member;
select 'cargo_manifest_item', count(*) from cargo_manifest_item;
select 'trip_field_event', count(*), md5(coalesce(string_agg(event_id::text || '/' || kind, ',' order by event_id), ''))
from trip_field_event;
select 'delivery_confirmation', count(*) from delivery_confirmation;
select 'route', count(*) from route;
select 'checkpoint', count(*) from checkpoint;

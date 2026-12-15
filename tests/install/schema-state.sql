-- Состояние схемы для INSTALL-01, 03, 04 (TestPlan 5.2.12): применённые миграции Flyway
-- и наличие объектов миграции V10. Выполняется отдельно от control-sample.sql: результат
-- ожидаемо меняется при обновлении и НЕ меняется при откате (V10 не откатывается).
--
-- docker exec -i mpitest-inst-postgres-1 psql -U karavany -d karavany -At -F '|' < tests/install/schema-state.sql

select 'flyway', installed_rank, version, description, success
from flyway_schema_history order by installed_rank;

select 'v10_columns', table_name, column_name
from information_schema.columns
where (table_name, column_name) in (('app_user', 'rate_caps'),
                                    ('organization', 'subscription_status'),
                                    ('organization', 'subscription_period_end'))
order by table_name, column_name;

select 'v10_index', indexname from pg_indexes where indexname = 'ix_app_user_org_role';

-- UC-31: ставка сотрудника в крышках за сутки рейса; NULL — ставка не назначена.
alter table app_user
    add column rate_caps integer check (rate_caps is null or rate_caps >= 0);

-- UC-34: состояние подписки отдельно от статуса организации.
-- Срок NULL означает бессрочную подписку: так остаются рабочими организации, созданные до V10.
alter table organization
    add column subscription_status varchar(16) not null default 'ACTIVE'
        check (subscription_status in ('ACTIVE', 'EXPIRED', 'BLOCKED')),
    add column subscription_period_end date;

create index ix_app_user_org_role on app_user (organization_id, role) where active;

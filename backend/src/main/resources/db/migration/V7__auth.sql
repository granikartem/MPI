-- UC-25: аутентификация. Сессия хранится в приложении, в БД — только то, что переживает рестарт.

-- Суперпользователь (FR-25) не принадлежит ни одной организации.
alter table app_user
    alter column organization_id drop not null;

alter table app_user
    add column must_change_password boolean not null default false,
    add column last_login_at        timestamptz;

-- Роль ограничена ролевой моделью глоссария.
alter table app_user
    add constraint ck_app_user_role
    check (role in ('SUPERUSER', 'DISPATCHER', 'CARAVAN_MASTER', 'WAREHOUSE_KEEPER', 'GUARD'));

-- Стартовый суперпользователь: без него в систему некому войти, а саморегистрации нет (FR-27).
-- Пароль «admin», подлежит смене при первом входе.
insert into app_user (organization_id, full_name, login, password_hash, role, must_change_password)
values (null, 'Суперпользователь', 'admin',
        'sha256:f5ba893990e87fb1fd998bfa31a562b2f2d8b9f1ced4a3fc4343c082765e5850',
        'SUPERUSER', true)
on conflict do nothing;

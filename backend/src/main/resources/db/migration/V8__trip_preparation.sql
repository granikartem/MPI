alter table caravan_request add column departure_time time;
alter table caravan_request add column legacy_in_progress boolean not null default false;
update caravan_request set legacy_in_progress = true where status in ('EN_ROUTE', 'DELAYED');

create sequence route_code_seq;
select setval('route_code_seq', coalesce(max(substring(code from 4)::bigint), 0) + 1, false)
from route where code ~ '^RT-[0-9]+$';

alter table app_user drop constraint ck_app_user_role;
alter table app_user add constraint ck_app_user_role
    check (role in ('SUPERUSER', 'DISPATCHER', 'CARAVAN_MASTER', 'WAREHOUSE_KEEPER', 'GUARD', 'MEDIC'));

create table trip_crew_member (
    request_id uuid references caravan_request(id) on delete cascade,
    role varchar(32) not null check (role in ('CARAVAN_MASTER', 'GUARD', 'MEDIC')),
    user_id uuid not null references app_user(id),
    extra_guard boolean not null default false check (not extra_guard or role = 'GUARD'),
    primary key (request_id, user_id)
);
create unique index uq_trip_crew_lead on trip_crew_member(request_id, role) where not extra_guard;
create index ix_trip_crew_user on trip_crew_member(user_id, request_id);

create table cargo_manifest (
    request_id uuid primary key references caravan_request(id) on delete cascade,
    note varchar(2000) not null
);
create table cargo_manifest_item (
    request_id uuid references cargo_manifest(request_id) on delete cascade,
    position integer check (position > 0),
    name varchar(255) not null,
    quantity integer not null check (quantity > 0),
    unit varchar(32) not null,
    packaging varchar(255) not null,
    seal_code varchar(64) not null,
    primary key (request_id, position)
);

create table supply_stock (
    organization_id uuid references organization(id),
    kind varchar(32) check (kind in ('WATER', 'FOOD', 'AMMUNITION', 'REPAIR_KIT', 'MEDICAL')),
    quantity bigint not null check (quantity >= 0),
    primary key (organization_id, kind)
);
create table trip_supply_reservation (
    request_id uuid references caravan_request(id) on delete cascade,
    kind varchar(32) check (kind in ('WATER', 'FOOD', 'AMMUNITION', 'REPAIR_KIT', 'MEDICAL')),
    quantity integer not null check (quantity > 0),
    primary key (request_id, kind)
);

create table delivery_confirmation (
    request_id uuid primary key references caravan_request(id) on delete cascade,
    event_id uuid not null unique,
    actor_id uuid not null references app_user(id),
    seal_code varchar(64) not null,
    seal_intact boolean not null,
    seal_matches boolean not null,
    recipient varchar(255) not null,
    note varchar(2000) not null,
    delivered_at timestamptz not null,
    latitude double precision not null check (latitude between -90 and 90),
    longitude double precision not null check (longitude between -180 and 180)
);

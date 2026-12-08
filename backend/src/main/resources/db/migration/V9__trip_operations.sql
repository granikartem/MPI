create table trip_field_event (
    event_id uuid primary key,
    request_id uuid not null references caravan_request(id) on delete cascade,
    actor_id uuid not null references app_user(id),
    kind varchar(16) not null check (kind in ('LOADED', 'DEPARTED', 'CHECKPOINT', 'GATE', 'INCIDENT')),
    occurred_at timestamptz not null,
    sequence_no bigint generated always as identity,
    document jsonb not null
);
create index ix_trip_field_event_request on trip_field_event(request_id, sequence_no);
create unique index uq_trip_field_stage on trip_field_event(request_id, kind)
    where kind in ('LOADED', 'DEPARTED');

create table trip_reception (
    request_id uuid primary key references caravan_request(id) on delete cascade,
    document jsonb not null
);

create table trip_recovery_request (
    incident_id uuid primary key references trip_field_event(event_id) on delete cascade,
    document jsonb not null
);

create table trip_finance_report (
    request_id uuid primary key references caravan_request(id) on delete cascade,
    document jsonb not null
);

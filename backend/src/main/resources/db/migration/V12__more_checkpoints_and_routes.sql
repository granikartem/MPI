-- Расширение карты Мохава (UC-5, UC-6): новые контрольные точки с координатами для схемы маршрутов
-- и новые шаблоны маршрутов. Существующие точки и шаблоны RT-1/RT-2 не изменяются.

-- Координаты условной карты: map_x 0..100 запад→восток, map_y 0..100 север→юг.
alter table checkpoint add column map_x integer;
alter table checkpoint add column map_y integer;

update checkpoint set map_x = 14, map_y = 58 where code = 'GOODSPRINGS';
update checkpoint set map_x = 24, map_y = 69 where code = 'PRIMM';
update checkpoint set map_x = 38, map_y = 82 where code = 'NIPTON';
update checkpoint set map_x = 55, map_y = 75 where code = 'NOVAC';
update checkpoint set map_x = 73, map_y = 32 where code = 'NEW_VEGAS';

insert into checkpoint (id, code, name, map_x, map_y) values
    ('aaaaaaaa-0000-0000-0000-000000000006', 'MOJAVE_OUTPOST', 'Mojave Outpost', 6, 62),
    ('aaaaaaaa-0000-0000-0000-000000000007', 'REPCONN', 'Repconn Test Site', 48, 61),
    ('aaaaaaaa-0000-0000-0000-000000000008', 'JACOBSTOWN', 'Jacobstown', 9, 18),
    ('aaaaaaaa-0000-0000-0000-000000000009', 'HIDDEN_VALLEY', 'Hidden Valley', 31, 20),
    ('aaaaaaaa-0000-0000-0000-000000000010', 'RED_ROCK', 'Red Rock Canyon', 19, 33),
    ('aaaaaaaa-0000-0000-0000-000000000011', 'QUARRY_JUNCTION', 'Quarry Junction', 47, 15),
    ('aaaaaaaa-0000-0000-0000-000000000012', 'SLOAN', 'Sloan', 50, 26),
    ('aaaaaaaa-0000-0000-0000-000000000013', 'BLACK_MOUNTAIN', 'Black Mountain', 55, 20),
    ('aaaaaaaa-0000-0000-0000-000000000014', 'BOULDER_CITY', 'Boulder City', 68, 60),
    ('aaaaaaaa-0000-0000-0000-000000000015', 'FREESIDE', 'Freeside', 73, 42),
    ('aaaaaaaa-0000-0000-0000-000000000016', 'CAMP_MCCARRAN', 'Camp McCarran', 70, 52),
    ('aaaaaaaa-0000-0000-0000-000000000017', 'CAMP_FORLORN_HOPE', 'Camp Forlorn Hope', 82, 52),
    ('aaaaaaaa-0000-0000-0000-000000000018', 'NELSON', 'Nelson', 82, 66),
    ('aaaaaaaa-0000-0000-0000-000000000019', 'COTTONWOOD_COVE', 'Cottonwood Cove', 89, 80),
    ('aaaaaaaa-0000-0000-0000-000000000020', 'SEARCHLIGHT', 'Camp Searchlight', 67, 86),
    ('aaaaaaaa-0000-0000-0000-000000000021', 'THE_FORT', 'The Fort', 95, 64);

alter table checkpoint alter column map_x set not null;
alter table checkpoint alter column map_y set not null;
alter table checkpoint add constraint ck_checkpoint_map_range check (map_x between 0 and 100 and map_y between 0 and 100);

-- Новые шаблонные маршруты. Номера RT-N назначаются от текущего максимума: на чистой БД это RT-3…RT-18,
-- на базе с уже созданными ручными маршрутами — следующие свободные (конфликта uq_route_code нет).
insert into route (id, name, is_template, code)
select v.id, v.name, true,
       'RT-' || (base.max_code + row_number() over (order by v.ord))
from (values
    (1, 'bbbbbbbb-0000-0000-0000-000000000003'::uuid, 'Goodsprings -> Novac (южная дорога)'),
    (2, 'bbbbbbbb-0000-0000-0000-000000000004'::uuid, 'Mojave Outpost -> New Vegas (через I-15)'),
    (3, 'bbbbbbbb-0000-0000-0000-000000000005'::uuid, 'New Vegas -> Cottonwood Cove'),
    (4, 'bbbbbbbb-0000-0000-0000-000000000006'::uuid, 'New Vegas -> Camp Forlorn Hope'),
    (5, 'bbbbbbbb-0000-0000-0000-000000000007'::uuid, 'Primm -> Jacobstown (северная петля)'),
    (6, 'bbbbbbbb-0000-0000-0000-000000000008'::uuid, 'Goodsprings -> Hidden Valley'),
    (7, 'bbbbbbbb-0000-0000-0000-000000000009'::uuid, 'Sloan -> New Vegas'),
    (8, 'bbbbbbbb-0000-0000-0000-000000000010'::uuid, 'Novac -> Freeside (через Boulder City)'),
    (9, 'bbbbbbbb-0000-0000-0000-000000000011'::uuid, 'Camp Searchlight -> The Fort'),
    (10, 'bbbbbbbb-0000-0000-0000-000000000012'::uuid, 'Hidden Valley -> New Vegas'),
    (11, 'bbbbbbbb-0000-0000-0000-000000000013'::uuid, 'Mojave Outpost -> Goodsprings'),
    (12, 'bbbbbbbb-0000-0000-0000-000000000014'::uuid, 'Novac -> New Vegas (через Camp McCarran)'),
    (13, 'bbbbbbbb-0000-0000-0000-000000000015'::uuid, 'Primm -> Searchlight'),
    (14, 'bbbbbbbb-0000-0000-0000-000000000016'::uuid, 'The Fort -> Camp Forlorn Hope'),
    (15, 'bbbbbbbb-0000-0000-0000-000000000017'::uuid, 'Jacobstown -> Goodsprings'),
    (16, 'bbbbbbbb-0000-0000-0000-000000000018'::uuid, 'Sloan -> Quarry Junction -> Black Mountain')
) as v(ord, id, name)
cross join (select coalesce(max(substring(code from 4)::bigint), 0) as max_code
            from route where code ~ '^RT-[0-9]+$') as base;

insert into route_segment (id, route_id, ord, from_checkpoint_id, to_checkpoint_id, distance_km) values
    ('cccccccc-0000-0000-0000-000000000007', 'bbbbbbbb-0000-0000-0000-000000000003', 1, 'aaaaaaaa-0000-0000-0000-000000000001', 'aaaaaaaa-0000-0000-0000-000000000002', 35),
    ('cccccccc-0000-0000-0000-000000000008', 'bbbbbbbb-0000-0000-0000-000000000003', 2, 'aaaaaaaa-0000-0000-0000-000000000002', 'aaaaaaaa-0000-0000-0000-000000000003', 40),
    ('cccccccc-0000-0000-0000-000000000009', 'bbbbbbbb-0000-0000-0000-000000000003', 3, 'aaaaaaaa-0000-0000-0000-000000000003', 'aaaaaaaa-0000-0000-0000-000000000004', 55),
    ('cccccccc-0000-0000-0000-000000000010', 'bbbbbbbb-0000-0000-0000-000000000004', 1, 'aaaaaaaa-0000-0000-0000-000000000006', 'aaaaaaaa-0000-0000-0000-000000000002', 20),
    ('cccccccc-0000-0000-0000-000000000011', 'bbbbbbbb-0000-0000-0000-000000000004', 2, 'aaaaaaaa-0000-0000-0000-000000000002', 'aaaaaaaa-0000-0000-0000-000000000003', 40),
    ('cccccccc-0000-0000-0000-000000000012', 'bbbbbbbb-0000-0000-0000-000000000004', 3, 'aaaaaaaa-0000-0000-0000-000000000003', 'aaaaaaaa-0000-0000-0000-000000000004', 55),
    ('cccccccc-0000-0000-0000-000000000013', 'bbbbbbbb-0000-0000-0000-000000000004', 4, 'aaaaaaaa-0000-0000-0000-000000000004', 'aaaaaaaa-0000-0000-0000-000000000005', 60),
    ('cccccccc-0000-0000-0000-000000000014', 'bbbbbbbb-0000-0000-0000-000000000005', 1, 'aaaaaaaa-0000-0000-0000-000000000005', 'aaaaaaaa-0000-0000-0000-000000000018', 45),
    ('cccccccc-0000-0000-0000-000000000015', 'bbbbbbbb-0000-0000-0000-000000000005', 2, 'aaaaaaaa-0000-0000-0000-000000000018', 'aaaaaaaa-0000-0000-0000-000000000019', 25),
    ('cccccccc-0000-0000-0000-000000000016', 'bbbbbbbb-0000-0000-0000-000000000006', 1, 'aaaaaaaa-0000-0000-0000-000000000005', 'aaaaaaaa-0000-0000-0000-000000000014', 30),
    ('cccccccc-0000-0000-0000-000000000017', 'bbbbbbbb-0000-0000-0000-000000000006', 2, 'aaaaaaaa-0000-0000-0000-000000000014', 'aaaaaaaa-0000-0000-0000-000000000017', 35),
    ('cccccccc-0000-0000-0000-000000000018', 'bbbbbbbb-0000-0000-0000-000000000007', 1, 'aaaaaaaa-0000-0000-0000-000000000002', 'aaaaaaaa-0000-0000-0000-000000000010', 60),
    ('cccccccc-0000-0000-0000-000000000019', 'bbbbbbbb-0000-0000-0000-000000000007', 2, 'aaaaaaaa-0000-0000-0000-000000000010', 'aaaaaaaa-0000-0000-0000-000000000008', 35),
    ('cccccccc-0000-0000-0000-000000000020', 'bbbbbbbb-0000-0000-0000-000000000008', 1, 'aaaaaaaa-0000-0000-0000-000000000001', 'aaaaaaaa-0000-0000-0000-000000000010', 45),
    ('cccccccc-0000-0000-0000-000000000021', 'bbbbbbbb-0000-0000-0000-000000000008', 2, 'aaaaaaaa-0000-0000-0000-000000000010', 'aaaaaaaa-0000-0000-0000-000000000009', 30),
    ('cccccccc-0000-0000-0000-000000000022', 'bbbbbbbb-0000-0000-0000-000000000009', 1, 'aaaaaaaa-0000-0000-0000-000000000012', 'aaaaaaaa-0000-0000-0000-000000000013', 30),
    ('cccccccc-0000-0000-0000-000000000023', 'bbbbbbbb-0000-0000-0000-000000000009', 2, 'aaaaaaaa-0000-0000-0000-000000000013', 'aaaaaaaa-0000-0000-0000-000000000015', 35),
    ('cccccccc-0000-0000-0000-000000000024', 'bbbbbbbb-0000-0000-0000-000000000009', 3, 'aaaaaaaa-0000-0000-0000-000000000015', 'aaaaaaaa-0000-0000-0000-000000000005', 15),
    ('cccccccc-0000-0000-0000-000000000025', 'bbbbbbbb-0000-0000-0000-000000000010', 1, 'aaaaaaaa-0000-0000-0000-000000000004', 'aaaaaaaa-0000-0000-0000-000000000014', 50),
    ('cccccccc-0000-0000-0000-000000000026', 'bbbbbbbb-0000-0000-0000-000000000010', 2, 'aaaaaaaa-0000-0000-0000-000000000014', 'aaaaaaaa-0000-0000-0000-000000000015', 25),
    ('cccccccc-0000-0000-0000-000000000027', 'bbbbbbbb-0000-0000-0000-000000000011', 1, 'aaaaaaaa-0000-0000-0000-000000000020', 'aaaaaaaa-0000-0000-0000-000000000019', 40),
    ('cccccccc-0000-0000-0000-000000000028', 'bbbbbbbb-0000-0000-0000-000000000011', 2, 'aaaaaaaa-0000-0000-0000-000000000019', 'aaaaaaaa-0000-0000-0000-000000000021', 30),
    ('cccccccc-0000-0000-0000-000000000029', 'bbbbbbbb-0000-0000-0000-000000000012', 1, 'aaaaaaaa-0000-0000-0000-000000000009', 'aaaaaaaa-0000-0000-0000-000000000013', 25),
    ('cccccccc-0000-0000-0000-000000000030', 'bbbbbbbb-0000-0000-0000-000000000012', 2, 'aaaaaaaa-0000-0000-0000-000000000013', 'aaaaaaaa-0000-0000-0000-000000000015', 35),
    ('cccccccc-0000-0000-0000-000000000031', 'bbbbbbbb-0000-0000-0000-000000000012', 3, 'aaaaaaaa-0000-0000-0000-000000000015', 'aaaaaaaa-0000-0000-0000-000000000005', 15),
    ('cccccccc-0000-0000-0000-000000000032', 'bbbbbbbb-0000-0000-0000-000000000013', 1, 'aaaaaaaa-0000-0000-0000-000000000006', 'aaaaaaaa-0000-0000-0000-000000000001', 20),
    ('cccccccc-0000-0000-0000-000000000033', 'bbbbbbbb-0000-0000-0000-000000000014', 1, 'aaaaaaaa-0000-0000-0000-000000000004', 'aaaaaaaa-0000-0000-0000-000000000007', 25),
    ('cccccccc-0000-0000-0000-000000000034', 'bbbbbbbb-0000-0000-0000-000000000014', 2, 'aaaaaaaa-0000-0000-0000-000000000007', 'aaaaaaaa-0000-0000-0000-000000000016', 40),
    ('cccccccc-0000-0000-0000-000000000035', 'bbbbbbbb-0000-0000-0000-000000000014', 3, 'aaaaaaaa-0000-0000-0000-000000000016', 'aaaaaaaa-0000-0000-0000-000000000005', 15),
    ('cccccccc-0000-0000-0000-000000000036', 'bbbbbbbb-0000-0000-0000-000000000015', 1, 'aaaaaaaa-0000-0000-0000-000000000002', 'aaaaaaaa-0000-0000-0000-000000000003', 40),
    ('cccccccc-0000-0000-0000-000000000037', 'bbbbbbbb-0000-0000-0000-000000000015', 2, 'aaaaaaaa-0000-0000-0000-000000000003', 'aaaaaaaa-0000-0000-0000-000000000020', 45),
    ('cccccccc-0000-0000-0000-000000000038', 'bbbbbbbb-0000-0000-0000-000000000016', 1, 'aaaaaaaa-0000-0000-0000-000000000021', 'aaaaaaaa-0000-0000-0000-000000000019', 30),
    ('cccccccc-0000-0000-0000-000000000039', 'bbbbbbbb-0000-0000-0000-000000000016', 2, 'aaaaaaaa-0000-0000-0000-000000000019', 'aaaaaaaa-0000-0000-0000-000000000018', 25),
    ('cccccccc-0000-0000-0000-000000000040', 'bbbbbbbb-0000-0000-0000-000000000016', 3, 'aaaaaaaa-0000-0000-0000-000000000018', 'aaaaaaaa-0000-0000-0000-000000000017', 30),
    ('cccccccc-0000-0000-0000-000000000041', 'bbbbbbbb-0000-0000-0000-000000000017', 1, 'aaaaaaaa-0000-0000-0000-000000000008', 'aaaaaaaa-0000-0000-0000-000000000010', 35),
    ('cccccccc-0000-0000-0000-000000000042', 'bbbbbbbb-0000-0000-0000-000000000017', 2, 'aaaaaaaa-0000-0000-0000-000000000010', 'aaaaaaaa-0000-0000-0000-000000000001', 45),
    ('cccccccc-0000-0000-0000-000000000043', 'bbbbbbbb-0000-0000-0000-000000000018', 1, 'aaaaaaaa-0000-0000-0000-000000000012', 'aaaaaaaa-0000-0000-0000-000000000011', 12),
    ('cccccccc-0000-0000-0000-000000000044', 'bbbbbbbb-0000-0000-0000-000000000018', 2, 'aaaaaaaa-0000-0000-0000-000000000011', 'aaaaaaaa-0000-0000-0000-000000000013', 30);

-- Ручные маршруты получают следующие свободные коды RT-N (после максимального из всех RT-N).
select setval('route_code_seq', (select max(substring(code from 4)::bigint) from route where code ~ '^RT-[0-9]+$'), true);

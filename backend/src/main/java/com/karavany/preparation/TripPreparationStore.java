package com.karavany.preparation;

import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparation.Assignment;
import com.karavany.preparation.TripPreparation.CargoItem;
import com.karavany.preparation.TripPreparation.CrewMember;
import com.karavany.preparation.TripPreparation.Delivery;
import com.karavany.preparation.TripPreparation.Manifest;
import com.karavany.preparation.TripPreparation.StaffMember;
import com.karavany.preparation.TripPreparation.SupplyKind;
import com.karavany.preparation.TripPreparation.SupplyLine;
import com.karavany.request.domain.RequestStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
public class TripPreparationStore {

    private final JdbcClient jdbc;

    public TripPreparationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<CrewMember> crew(UUID requestId) {
        return jdbc.sql("""
                select c.role, c.user_id, c.extra_guard, u.full_name,
                       (u.active and u.role = c.role and u.organization_id = r.organization_id) as active
                from trip_crew_member c join app_user u on u.id = c.user_id
                join caravan_request r on r.id = c.request_id
                where c.request_id = :requestId order by c.role, c.extra_guard, u.full_name
                """).param("requestId", requestId)
                .query((rs, row) -> new CrewMember(Role.valueOf(rs.getString("role")),
                        rs.getObject("user_id", UUID.class), rs.getString("full_name"), rs.getBoolean("active"),
                        rs.getBoolean("extra_guard")))
                .list();
    }

    public List<StaffMember> staff(UUID organizationId, UUID requestId) {
        // Не LATERAL по app_user: при generic-плане (pgjdbc prepareThreshold=5) PostgreSQL выбирает
        // Index Scan по ix_caravan_request_org_created на каждого сотрудника (1090 × ~570 строк = 2,5 млн
        // buffer hits, ~0,45 с на вызов на полном объёме). DISTINCT ON по занятым сотрудникам считает
        // «последний активный рейс» один раз и остаётся ~2 мс в обоих режимах планирования.
        return jdbc.sql("""
                select u.id, u.full_name, u.role, u.active, busy.id as busy_id, busy.status as busy_status
                from app_user u
                left join (
                    select distinct on (c.user_id) c.user_id, r.id, r.status
                    from trip_crew_member c join caravan_request r on r.id = c.request_id
                    where r.organization_id = :org and r.id is distinct from :requestId
                      and r.status in ('DRAFT', 'READY', 'EN_ROUTE', 'DELAYED')
                    order by c.user_id, r.created_at desc, r.id
                ) busy on busy.user_id = u.id
                where u.organization_id = :org and u.role in ('CARAVAN_MASTER', 'GUARD', 'MEDIC')
                order by u.full_name, u.id
                """).param("org", organizationId).param("requestId", requestId)
                .query((rs, row) -> {
                    String status = rs.getString("busy_status");
                    return new StaffMember(rs.getObject("id", UUID.class), rs.getString("full_name"),
                            Role.valueOf(rs.getString("role")), rs.getBoolean("active"),
                            rs.getObject("busy_id", UUID.class), status == null ? null : RequestStatus.valueOf(status));
                }).list();
    }

    public void lockStaff(UUID organizationId, List<UUID> userIds) {
        if (!userIds.isEmpty()) {
            jdbc.sql("""
                    select id from app_user where organization_id = :org and id in (:users) order by id for update
                    """).param("org", organizationId).param("users", userIds).query(UUID.class).list();
        }
    }

    public void saveCrew(UUID requestId, List<Assignment> assignments) {
        jdbc.sql("delete from trip_crew_member where request_id = :requestId").param("requestId", requestId).update();
        for (Assignment assignment : assignments) {
            jdbc.sql("""
                    insert into trip_crew_member (request_id, role, user_id, extra_guard)
                    values (:requestId, :role, :userId, :extra)
                    """).param("requestId", requestId).param("role", assignment.role().name())
                    .param("userId", assignment.userId()).param("extra", assignment.extraGuard()).update();
        }
    }

    public Optional<Manifest> manifest(UUID requestId) {
        return jdbc.sql("select note from cargo_manifest where request_id = :requestId")
                .param("requestId", requestId).query(String.class).optional()
                .map(note -> new Manifest(jdbc.sql("""
                        select name, quantity, unit, packaging, seal_code
                        from cargo_manifest_item where request_id = :requestId order by position
                        """).param("requestId", requestId).query((rs, row) -> new CargoItem(
                        rs.getString("name"), rs.getInt("quantity"), rs.getString("unit"),
                        rs.getString("packaging"), rs.getString("seal_code"))).list(), note));
    }

    public void saveManifest(UUID requestId, Manifest manifest) {
        jdbc.sql("""
                insert into cargo_manifest(request_id, note) values (:requestId, :note)
                on conflict (request_id) do update set note = excluded.note
                """).param("requestId", requestId).param("note", manifest.note()).update();
        jdbc.sql("delete from cargo_manifest_item where request_id = :requestId").param("requestId", requestId).update();
        int position = 1;
        for (CargoItem item : manifest.items()) {
            jdbc.sql("""
                    insert into cargo_manifest_item(request_id, position, name, quantity, unit, packaging, seal_code)
                    values (:requestId, :position, :name, :quantity, :unit, :packaging, :seal)
                    """).param("requestId", requestId).param("position", position++)
                    .param("name", item.name()).param("quantity", item.quantity()).param("unit", item.unit())
                    .param("packaging", item.packaging()).param("seal", item.sealCode()).update();
        }
    }

    public void lockStock(UUID organizationId) {
        jdbc.sql("select id from organization where id = :org for update")
                .param("org", organizationId).query(UUID.class).single();
    }

    public Map<SupplyKind, Long> availableStock(UUID organizationId, UUID requestId) {
        var result = new EnumMap<SupplyKind, Long>(SupplyKind.class);
        jdbc.sql("""
                select s.kind, s.quantity - coalesce(used.quantity, 0) as available
                from supply_stock s
                left join (
                    select p.kind, sum(p.quantity) as quantity
                    from trip_supply_reservation p join caravan_request r on r.id = p.request_id
                    where r.organization_id = :org and r.id <> :requestId and r.status <> 'CANCELLED'
                    group by p.kind
                ) used on used.kind = s.kind
                where s.organization_id = :org
                """).param("org", organizationId).param("requestId", requestId)
                .query((rs, row) -> Map.entry(SupplyKind.valueOf(rs.getString("kind")), rs.getLong("available")))
                .list().forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    public Map<SupplyKind, Integer> reservedSupplies(UUID requestId) {
        var result = new EnumMap<SupplyKind, Integer>(SupplyKind.class);
        jdbc.sql("select kind, quantity from trip_supply_reservation where request_id = :requestId")
                .param("requestId", requestId)
                .query((rs, row) -> Map.entry(SupplyKind.valueOf(rs.getString("kind")), rs.getInt("quantity")))
                .list().forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    public void receiveStock(UUID organizationId, SupplyLine line) {
        jdbc.sql("""
                insert into supply_stock(organization_id, kind, quantity) values (:org, :kind, :quantity)
                on conflict (organization_id, kind) do update set quantity = supply_stock.quantity + excluded.quantity
                """).param("org", organizationId).param("kind", line.kind().name())
                .param("quantity", line.quantity()).update();
    }

    public void saveSupplies(UUID requestId, List<SupplyLine> lines) {
        jdbc.sql("delete from trip_supply_reservation where request_id = :requestId").param("requestId", requestId).update();
        for (SupplyLine line : lines) {
            jdbc.sql("""
                    insert into trip_supply_reservation(request_id, kind, quantity)
                    values (:requestId, :kind, :quantity)
                    """).param("requestId", requestId).param("kind", line.kind().name())
                    .param("quantity", line.quantity()).update();
        }
    }

    public Optional<Delivery> delivery(UUID requestId) {
        return jdbc.sql("select * from delivery_confirmation where request_id = :requestId")
                .param("requestId", requestId).query((rs, row) -> new Delivery(
                        rs.getObject("event_id", UUID.class), rs.getObject("actor_id", UUID.class),
                        rs.getString("seal_code"), rs.getBoolean("seal_intact"), rs.getBoolean("seal_matches"),
                        rs.getString("recipient"), rs.getString("note"), rs.getObject("delivered_at", OffsetDateTime.class),
                        rs.getDouble("latitude"), rs.getDouble("longitude"))).optional();
    }

    /**
     * Момент выхода рейса на маршрут: время события {@code DEPARTED}, а при ручном переходе
     * {@code READY → EN_ROUTE} (без полевого события) — время первого перехода в {@code EN_ROUTE}
     * из истории статусов. Пусто, если ни события, ни перехода ещё не было (унаследованный рейс).
     */
    public Optional<OffsetDateTime> departureTime(UUID requestId) {
        var byEvent = jdbc.sql("""
                select occurred_at from trip_field_event
                where request_id = :requestId and kind = 'DEPARTED'
                order by sequence_no limit 1
                """).param("requestId", requestId)
                .query((rs, row) -> rs.getObject("occurred_at", OffsetDateTime.class)).list();
        if (!byEvent.isEmpty() && byEvent.get(0) != null) {
            return Optional.of(byEvent.get(0));
        }
        return jdbc.sql("""
                select occurred_at from request_status_history
                where request_id = :requestId and to_status = 'EN_ROUTE'
                order by occurred_at, id limit 1
                """).param("requestId", requestId)
                .query((rs, row) -> rs.getObject("occurred_at", OffsetDateTime.class)).list()
                .stream().filter(Objects::nonNull).findFirst();
    }

    /** Занят ли eventId полевым событием любого рейса (таблица {@code trip_field_event}). */
    public boolean fieldEventExists(UUID eventId) {
        return jdbc.sql("select exists(select 1 from trip_field_event where event_id = :eventId)")
                .param("eventId", eventId).query(Boolean.class).single();
    }

    /** Занят ли eventId подтверждением доставки любого рейса (таблица {@code delivery_confirmation}). */
    public boolean deliveryEventExists(UUID eventId) {
        return jdbc.sql("select exists(select 1 from delivery_confirmation where event_id = :eventId)")
                .param("eventId", eventId).query(Boolean.class).single();
    }

    public boolean insertDelivery(UUID requestId, Delivery delivery) {
        return jdbc.sql("""
                insert into delivery_confirmation
                    (request_id, event_id, actor_id, seal_code, seal_intact, seal_matches, recipient,
                     note, delivered_at, latitude, longitude)
                values (:requestId, :eventId, :actorId, :seal, :intact, :matches, :recipient,
                        :note, :deliveredAt, :latitude, :longitude)
                on conflict do nothing
                """).param("requestId", requestId).param("eventId", delivery.eventId())
                .param("actorId", delivery.actorId()).param("seal", delivery.sealCode())
                .param("intact", delivery.sealIntact()).param("matches", delivery.sealMatches())
                .param("recipient", delivery.recipient()).param("note", delivery.note())
                .param("deliveredAt", delivery.deliveredAt())
                .param("latitude", delivery.latitude()).param("longitude", delivery.longitude()).update() == 1;
    }
}

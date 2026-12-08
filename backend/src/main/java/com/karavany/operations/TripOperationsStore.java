package com.karavany.operations;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.karavany.operations.TripOperations.Event;
import com.karavany.operations.TripOperations.FinanceReport;
import com.karavany.operations.TripOperations.IncidentNotice;
import com.karavany.operations.TripOperations.Reception;
import com.karavany.operations.TripOperations.Recovery;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class TripOperationsStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public TripOperationsStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    List<Event> events(UUID requestId) {
        return jdbc.sql("select document from trip_field_event where request_id = :id order by sequence_no")
                .param("id", requestId).query((rs, row) -> read(rs.getString(1), Event.class)).list();
    }

    List<IncidentNotice> incidentNotices(UUID organizationId) {
        return jdbc.sql("""
                select e.request_id, e.document from trip_field_event e
                join caravan_request r on r.id = e.request_id
                where r.organization_id = :id and e.kind = 'INCIDENT'
                order by e.sequence_no desc limit 10
                """).param("id", organizationId).query((rs, row) -> {
            var event = read(rs.getString("document"), Event.class);
            return new IncidentNotice(rs.getObject("request_id", UUID.class), event.eventId(),
                    event.incident().severity(), event.incident().description(), event.occurredAt());
        }).list();
    }

    boolean addEvent(UUID requestId, Event event) {
        return jdbc.sql("""
                insert into trip_field_event(event_id, request_id, actor_id, kind, occurred_at, document)
                values (:event, :request, :actor, :kind, :time, cast(:document as jsonb))
                on conflict do nothing
                """).param("event", event.eventId()).param("request", requestId).param("actor", event.actorId())
                .param("kind", event.kind().name()).param("time", event.occurredAt()).param("document", write(event))
                .update() == 1;
    }

    void updateGate(UUID requestId, Event event) {
        jdbc.sql("""
                update trip_field_event set document = cast(:document as jsonb)
                where request_id = :request and event_id = :event and kind = 'GATE'
                """).param("document", write(event)).param("request", requestId).param("event", event.eventId()).update();
    }

    List<Recovery> recoveries(UUID requestId) {
        return jdbc.sql("""
                select r.document from trip_recovery_request r
                join trip_field_event e on e.event_id = r.incident_id
                where e.request_id = :id order by e.sequence_no
                """).param("id", requestId).query((rs, row) -> read(rs.getString(1), Recovery.class)).list();
    }

    void addRecovery(Recovery recovery) {
        jdbc.sql("insert into trip_recovery_request values (:id, cast(:document as jsonb))")
                .param("id", recovery.incidentId()).param("document", write(recovery)).update();
    }

    Optional<Reception> reception(UUID requestId) {
        return jdbc.sql("select document from trip_reception where request_id = :id")
                .param("id", requestId).query((rs, row) -> read(rs.getString(1), Reception.class)).optional();
    }

    public boolean hasReception(UUID requestId) {
        return jdbc.sql("select exists(select 1 from trip_reception where request_id = :id)")
                .param("id", requestId).query(Boolean.class).single();
    }

    void addReception(UUID requestId, Reception reception) {
        jdbc.sql("insert into trip_reception values (:id, cast(:document as jsonb))")
                .param("id", requestId).param("document", write(reception)).update();
    }

    Optional<FinanceReport> report(UUID requestId) {
        return jdbc.sql("select document from trip_finance_report where request_id = :id")
                .param("id", requestId).query((rs, row) -> read(rs.getString(1), FinanceReport.class)).optional();
    }

    void saveReport(UUID requestId, FinanceReport report) {
        jdbc.sql("""
                insert into trip_finance_report(request_id, document) values (:id, cast(:document as jsonb))
                on conflict (request_id) do update set document = excluded.document
                """).param("id", requestId).param("document", write(report)).update();
    }

    Map<String, Object> auditDocument(Object value) {
        return json.convertValue(value, new TypeReference<>() {});
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Не удалось сохранить документ рейса", e);
        }
    }

    private <T> T read(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Не удалось прочитать документ рейса", e);
        }
    }
}

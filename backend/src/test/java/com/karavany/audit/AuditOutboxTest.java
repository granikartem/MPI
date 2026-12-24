package com.karavany.audit;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoClients;
import com.mongodb.client.model.ReplaceOptions;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.UuidRepresentation;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditOutboxTest {

    @Test
    void enqueuesTypedBsonWithoutMongoConnection() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuxiliaryWrites writes = new AuxiliaryWrites(Duration.ofMinutes(15), Clock.systemUTC());
        var settings = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=100"))
                .uuidRepresentation(UuidRepresentation.JAVA_LEGACY).build();
        try (var client = MongoClients.create(settings)) {
            MongoTemplate mongo = new MongoTemplate(client, "audit_test");
            AuditOutbox outbox = new AuditOutbox(jdbc, mongo, writes);
            UUID organization = UUID.randomUUID();
            UUID request = UUID.randomUUID();
            AuditEvent event = new AuditEvent("REQUEST_CREATED", "DISPATCHER", organization, null,
                    Map.of("requestId", request), Instant.parse("2026-12-23T00:00:00Z"));
            event.assignId();

            outbox.enqueue(event);

            ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
            verify(jdbc).update(eq("INSERT INTO audit_outbox (event_id, payload) VALUES (?, ?)"),
                    eq(event.getId()), payload.capture());
            BsonDocument document = BsonDocument.parse(payload.getValue());
            assertThat(document.getObjectId("_id").getValue().toHexString()).isEqualTo(event.getId());
            assertThat(document.getBinary("organizationId").asUuid(UuidRepresentation.JAVA_LEGACY)).isEqualTo(organization);
            assertThat(document.getDocument("details").getBinary("requestId").asUuid(UuidRepresentation.JAVA_LEGACY))
                    .isEqualTo(request);
            assertThat(document.getDateTime("occurredAt").getValue()).isEqualTo(event.getOccurredAt().toEpochMilli());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void retainsFailedDeliveryAndRetriesWithSameMongoId() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        MongoCollection<Document> documents = mock(MongoCollection.class);
        MongoCollection<BsonDocument> bson = mock(MongoCollection.class);
        when(mongo.getCollection("audit_event")).thenReturn(documents);
        when(documents.withDocumentClass(BsonDocument.class)).thenReturn(bson);

        String id = "6855dd2ad9416722f0903300";
        String payload = "{\"_id\":{\"$oid\":\"" + id + "\"},\"type\":\"REQUEST_CREATED\"}";
        ResultSet row = mock(ResultSet.class);
        when(row.getString("event_id")).thenReturn(id);
        when(row.getString("payload")).thenReturn(payload);
        doAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(1);
            return List.of(mapper.mapRow(row, 0));
        }).when(jdbc).query(anyString(), any(RowMapper.class), anyInt());

        AuxiliaryWrites writes = new AuxiliaryWrites(Duration.ofMinutes(15), Clock.systemUTC());
        AuditOutbox outbox = new AuditOutbox(jdbc, mongo, writes);
        BsonDocument document = BsonDocument.parse(payload);
        BsonDocument filter = new BsonDocument("_id", document.get("_id"));

        doThrow(new IllegalStateException("Mongo unavailable")).when(bson)
                .replaceOne(eq(filter), eq(document), any(ReplaceOptions.class));
        outbox.retryPending();
        verify(jdbc, never()).update("DELETE FROM audit_outbox WHERE event_id = ?", id);
        assertThat(writes.failures(AuxiliaryStore.AUDIT)).isEqualTo(1);

        reset(bson);
        outbox.retryPending();
        verify(bson).replaceOne(eq(filter), eq(document), any(ReplaceOptions.class));
        verify(jdbc).update("DELETE FROM audit_outbox WHERE event_id = ?", id);
        assertThat(writes.failures(AuxiliaryStore.AUDIT)).isEqualTo(1);
    }
}

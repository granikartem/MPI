package com.karavany.operations;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class TripOperations {
    private TripOperations() {}

    public enum Kind { LOADED, DEPARTED, CHECKPOINT, GATE, INCIDENT }
    public enum Severity { LOW, MEDIUM, HIGH, CRITICAL }
    public enum IncidentType { ATTACK, BREAKDOWN, CARGO_LOSS, INJURY, WEATHER, OTHER }
    public enum RecoveryKind { EVACUATION, SUPPORT, REDELIVERY }

    public record RoutePoint(int position, String code, String name) {}
    public record Gate(String code, String name, String checkpointCode) {}
    public record Toll(String gateCode, String name, BigDecimal amount, String currency, OffsetDateTime asOf) {}
    public record GateInput(String code, BigDecimal amount, String currency, String receipt) {}
    public record GatePassage(String code, String name, BigDecimal amount, String currency, String receipt,
                              OffsetDateTime tariffAsOf) {}
    public record Incident(IncidentType type, Severity severity, String description, List<UUID> participants) {}
    public record EventInput(UUID eventId, Kind kind, OffsetDateTime occurredAt, Double latitude, Double longitude,
                             Integer position, String note, GateInput gate, Incident incident) {}
    public record Event(UUID eventId, Kind kind, UUID actorId, String actorName, OffsetDateTime occurredAt,
                        double latitude, double longitude, RoutePoint point, String note, GatePassage gate,
                        Incident incident) {}
    public record RecoveryInput(RecoveryKind kind, String detail) {}
    public record Recovery(UUID incidentId, RecoveryKind kind, String detail, UUID actorId, String actorName,
                           OffsetDateTime createdAt) {}
    public record IncidentNotice(UUID requestId, UUID eventId, Severity severity, String description,
                                 OffsetDateTime occurredAt) {}
    public record ReceptionInput(List<Integer> quantities, Boolean sealIntact, String sealCode, String note,
                                 boolean noReceivingWarehouseKeeper) {}
    public record ReceptionLine(int position, String name, String unit, int expected, int received) {}
    public record Reception(List<ReceptionLine> lines, String sealCode, boolean sealIntact, boolean matches, String note,
                            UUID actorId, String actorName, OffsetDateTime receivedAt, boolean noReceivingWarehouseKeeper) {}
    public record Overview(List<RoutePoint> points, List<Gate> gates, List<Event> events, List<Recovery> recoveries,
                           Reception reception, boolean mayReceive) {}
    public record FinanceEntry(String label, BigDecimal amount, String currency, BigDecimal rate, BigDecimal caps) {}
    public record FinanceReport(OffsetDateTime generatedAt, List<FinanceEntry> entries, BigDecimal totalCaps) {}
    public record Money(BigDecimal amount, String currency) {}
    /** Данные, которых нет в системе и которые вводит диспетчер: стоимость перевозки, цены припасов, курсы (UC-21). */
    public record FinanceInput(Money deliveryFee, Map<String, BigDecimal> supplyPrices,
                               Map<String, BigDecimal> rates, boolean replace) {}
    public record FinanceOverview(FinanceReport report, List<GatePassage> tolls, boolean receptionRecorded,
                                  List<String> missing, List<String> supplyKinds, List<String> tollCurrencies) {}
}

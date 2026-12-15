package com.karavany.risk;

import com.karavany.audit.AuxiliaryStore;
import com.karavany.audit.AuxiliaryWrites;
import com.karavany.risk.WastelandIntelClient.SegmentThreat;
import com.karavany.risk.WastelandIntelClient.ThreatReport;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * UC-7: расчёт risk_score маршрута на основе данных Wasteland Intel и ценности груза.
 */
@Service
public class RiskService {

    private final WastelandIntelClient intelClient;
    private final RiskAssessmentRepository assessmentRepository;
    private final AuxiliaryWrites auxiliaryWrites;

    public RiskService(WastelandIntelClient intelClient, RiskAssessmentRepository assessmentRepository,
                       AuxiliaryWrites auxiliaryWrites) {
        this.intelClient = intelClient;
        this.assessmentRepository = assessmentRepository;
        this.auxiliaryWrites = auxiliaryWrites;
    }

    public RiskResult calculate(Route route, int cargoValueCaps) {
        List<String> keys = route.getSegments().stream()
                .map(RouteSegment::segmentKey)
                .toList();

        Optional<ThreatReport> maybeReport = intelClient.fetchThreats(keys);
        if (maybeReport.isEmpty()) {
            return RiskResult.unavailable();
        }
        ThreatReport report = maybeReport.get();

        OffsetDateTime asOf;
        try {
            if (report.asOf() == null || report.segments() == null || keys.isEmpty()) {
                return RiskResult.unavailable();
            }
            asOf = OffsetDateTime.parse(report.asOf());
        } catch (DateTimeParseException e) {
            return RiskResult.unavailable();
        }
        var requested = Set.copyOf(keys);
        var byKey = new HashMap<String, SegmentThreat>();
        for (SegmentThreat threat : report.segments()) {
            if (threat == null || threat.segment() == null) {
                return RiskResult.unavailable();
            }
            if (!requested.contains(threat.segment())) {
                continue;
            }
            if (threat.threatLevel() == null || threat.threatLevel() < 0 || threat.threats() == null
                    || threat.threats().stream().anyMatch(label -> label == null || label.isBlank())) {
                return RiskResult.unavailable();
            }
            if (byKey.putIfAbsent(threat.segment(), threat) != null) {
                return RiskResult.unavailable();
            }
        }
        if (byKey.size() != requested.size()) {
            return RiskResult.unavailable();
        }
        List<RiskResult.SegmentRisk> segments = keys.stream()
                .map(byKey::get)
                .map(t -> new RiskResult.SegmentRisk(t.segment(), t.threatLevel(), t.threats()))
                .toList();

        int threatSum = (int) Math.min(Integer.MAX_VALUE,
                segments.stream().mapToLong(RiskResult.SegmentRisk::threatLevel).sum());
        int base = (int) Math.min(100, threatSum * 6L);
        int cargoFactor = cargoFactor(cargoValueCaps);
        int score = Math.min(100, base + cargoFactor);

        String status = asOf.isBefore(OffsetDateTime.now().minusHours(24)) ? "STALE" : "OK";
        return new RiskResult(score, status, RiskRecommendation.from(score, status).message(), report.asOf(),
                threatSum, base, cargoFactor, segments);
    }

    /**
     * Сохраняет снимок оценки риска в MongoDB после коммита транзакции заявки (SAD, раздел 9: итоги риска хранятся
     * в самой заявке, снимок — вспомогательные данные). Отказ MongoDB не отменяет расчёт и сохранение итогов в
     * PostgreSQL, а учитывается в {@link AuxiliaryWrites} (раздел {@code riskSnapshots} в {@code /api/health}).
     */
    public void saveAssessment(java.util.UUID requestId, RiskResult result) {
        RiskAssessment snapshot = new RiskAssessment(requestId, result, Instant.now());
        auxiliaryWrites.afterCommit(AuxiliaryStore.RISK_SNAPSHOTS, "снимок риска заявки " + requestId,
                () -> assessmentRepository.save(snapshot));
    }

    public Optional<RiskAssessment> latestAssessment(java.util.UUID requestId) {
        return assessmentRepository.findFirstByRequestIdOrderByComputedAtDesc(requestId);
    }

    /**
     * Удаляет все снимки оценки риска по заявке — после коммита транзакции, сбросившей итоги риска в заявке. Отказ
     * MongoDB учитывается как деградация {@code riskSnapshots} и сброс риска в PostgreSQL не отменяет.
     */
    public void deleteAssessments(java.util.UUID requestId) {
        auxiliaryWrites.afterCommit(AuxiliaryStore.RISK_SNAPSHOTS, "удаление снимков риска заявки " + requestId,
                () -> assessmentRepository.deleteByRequestId(requestId));
    }

    private int cargoFactor(int caps) {
        if (caps >= 20_000) return 30;
        if (caps >= 5_000) return 20;
        if (caps >= 1_000) return 10;
        return 0;
    }

}

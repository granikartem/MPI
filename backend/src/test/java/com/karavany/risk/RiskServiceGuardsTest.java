package com.karavany.risk;

import com.karavany.testsupport.TestAudit;
import com.karavany.risk.WastelandIntelClient.SegmentThreat;
import com.karavany.risk.WastelandIntelClient.ThreatReport;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-55 / UC-7, UC-23 / FR-6: недостоверный ответ Wasteland Intel не превращается в числовой риск. */
class RiskServiceGuardsTest {

    private final WastelandIntelClient intel = mock(WastelandIntelClient.class);
    private final RiskAssessmentRepository repository = mock(RiskAssessmentRepository.class);
    private final RiskService service = new RiskService(intel, repository, TestAudit.writes());
    private final Route route = new Route("RT", "Тест", true);

    @BeforeEach
    void setUp() {
        for (String key : List.of("A-B", "B-C")) {
            RouteSegment segment = mock(RouteSegment.class);
            when(segment.segmentKey()).thenReturn(key);
            route.getSegments().add(segment);
        }
    }

    private static String now() {
        return OffsetDateTime.now().toString();
    }

    private RiskResult calculate(ThreatReport report) {
        when(intel.fetchThreats(any())).thenReturn(Optional.of(report));
        return service.calculate(route, 0);
    }

    private static SegmentThreat threat(String key, Integer level, List<String> labels) {
        return new SegmentThreat(key, level, labels);
    }

    @Test
    @DisplayName("FUNC-55 / UC-7 / FR-6 — корректный и свежий ответ даёт статус OK")
    void validFreshReportIsOk() {
        RiskResult result = calculate(new ThreatReport(now(),
                List.of(threat("A-B", 2, List.of("рейдеры")), threat("B-C", 1, List.of()))));

        assertThat(result.status()).isEqualTo("OK");
        assertThat(result.score()).isEqualTo(18);
        assertThat(result.segments()).hasSize(2);
    }

    @Test
    @DisplayName("FUNC-55 / UC-7 / FR-6 — данные старше 24 часов помечаются STALE")
    void oldReportIsStale() {
        RiskResult result = calculate(new ThreatReport(OffsetDateTime.now().minusHours(30).toString(),
                List.of(threat("A-B", 1, List.of()), threat("B-C", 1, List.of()))));

        assertThat(result.status()).isEqualTo("STALE");
    }

    @Test
    @DisplayName("FUNC-55 / UC-7 / FR-6 — отсутствие даты, участков, неверная дата, пустой маршрут дают NA")
    void structurallyBrokenReportIsUnavailable() {
        assertThat(calculate(new ThreatReport(null, List.of())).status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport(now(), null)).status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport("вчера", List.of())).status()).isEqualTo("NA");
    }

    @Test
    @DisplayName("FUNC-55 / UC-7 / FR-6 — неполные, дублирующиеся и некорректные участки дают NA")
    void brokenSegmentsAreUnavailable() {
        assertThat(calculate(new ThreatReport(now(), List.of(threat("A-B", 1, List.of())))).status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport(now(), java.util.Arrays.asList(null, threat("B-C", 1, List.of()))))
                .status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport(now(), List.of(threat(null, 1, List.of())))).status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport(now(), List.of(threat("A-B", null, List.of()),
                threat("B-C", 1, List.of())))).status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport(now(), List.of(threat("A-B", -1, List.of()),
                threat("B-C", 1, List.of())))).status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport(now(), List.of(threat("A-B", 1, null),
                threat("B-C", 1, List.of())))).status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport(now(), List.of(threat("A-B", 1, List.of(" ")),
                threat("B-C", 1, List.of())))).status()).isEqualTo("NA");
        assertThat(calculate(new ThreatReport(now(), List.of(threat("A-B", 1, List.of()),
                threat("A-B", 2, List.of()), threat("B-C", 1, List.of())))).status()).isEqualTo("NA");
    }

    @Test
    @DisplayName("FUNC-55 / UC-7 / FR-6 — лишние участки в ответе игнорируются")
    void extraSegmentsAreIgnored() {
        RiskResult result = calculate(new ThreatReport(now(), List.of(threat("A-B", 1, List.of()),
                threat("B-C", 1, List.of()), threat("X-Y", 9, List.of()))));

        assertThat(result.threatSum()).isEqualTo(2);
    }

    @Test
    @DisplayName("FUNC-55 / UC-7 / FR-6 — снимки оценки сохраняются, читаются и удаляются через репозиторий")
    void assessmentSnapshotsDelegateToRepository() {
        UUID id = UUID.randomUUID();
        RiskResult result = new RiskResult(70, "OK", "r", "now", 5, 30, 40, List.of(
                new RiskResult.SegmentRisk("A-B", 2, List.of("x"))));

        service.saveAssessment(id, result);
        service.latestAssessment(id);
        service.deleteAssessments(id);

        verify(repository).save(any(RiskAssessment.class));
        verify(repository).findFirstByRequestIdOrderByComputedAtDesc(id);
        verify(repository).deleteByRequestId(id);
        RiskAssessment snapshot = new RiskAssessment(id, result, java.time.Instant.EPOCH);
        assertThat(snapshot.getScore()).isEqualTo(70);
        assertThat(snapshot.getStatus()).isEqualTo("OK");
        assertThat(snapshot.getRecommendation()).isEqualTo("r");
        assertThat(snapshot.getAsOf()).isEqualTo("now");
        assertThat(snapshot.getThreatSum()).isEqualTo(5);
        assertThat(snapshot.getBase()).isEqualTo(30);
        assertThat(snapshot.getCargoFactor()).isEqualTo(40);
        assertThat(snapshot.getRequestId()).isEqualTo(id);
        assertThat(snapshot.getSegments()).hasSize(1);
        assertThat(snapshot.getComputedAt()).isEqualTo(java.time.Instant.EPOCH);
        assertThat(snapshot.getId()).isNull();
    }
}

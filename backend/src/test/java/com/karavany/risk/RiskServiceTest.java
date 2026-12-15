package com.karavany.risk;

import com.karavany.testsupport.TestAudit;
import com.karavany.risk.WastelandIntelClient.SegmentThreat;
import com.karavany.risk.WastelandIntelClient.ThreatReport;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RiskServiceTest {

    private static final List<String> SEGMENT_KEYS = List.of(
            "GOODSPRINGS-PRIMM", "PRIMM-NIPTON", "NIPTON-NOVAC", "NOVAC-NEW_VEGAS");

    private final WastelandIntelClient intelClient = mock(WastelandIntelClient.class);
    private final RiskService riskService = new RiskService(intelClient, mock(RiskAssessmentRepository.class), TestAudit.writes());
    private final Route route = new Route("GS-NV", "Goodsprings — New Vegas", true);

    @BeforeEach
    void setUpRoute() {
        for (String key : SEGMENT_KEYS) {
            RouteSegment segment = mock(RouteSegment.class);
            when(segment.segmentKey()).thenReturn(key);
            route.getSegments().add(segment);
        }
    }

    @ParameterizedTest(name = "{displayName} [{0} крышек → {1} баллов]")
    @CsvSource({
            "0, 60",
            "999, 60", "1000, 70", "1001, 70",
            "4999, 70", "5000, 80", "5001, 80",
            "19999, 80", "20000, 90", "20001, 90"
    })
    @DisplayName("FUNC-03 / UC-7 / FR-14 — ценность груза повышает оценку на заданных порогах")
    void appliesCargoFactorAtValueThresholds(int cargoValueCaps, int expectedScore) {
        stubThreatReport(2, 4, 3, 1);

        RiskResult result = riskService.calculate(route, cargoValueCaps);

        assertEquals(expectedScore, result.score());
    }

    @ParameterizedTest(name = "{displayName} [{0} крышек → {1} баллов]")
    @CsvSource({"0, 90", "1000, 100", "5000, 100"})
    @DisplayName("FUNC-05 / UC-7 / FR-7 — итоговая оценка риска ограничена 100 баллами")
    void capsFinalRiskScoreAtOneHundred(int cargoValueCaps, int expectedScore) {
        stubThreatReport(4, 4, 4, 3);

        RiskResult result = riskService.calculate(route, cargoValueCaps);

        assertEquals(expectedScore, result.score());
    }

    @Test
    @DisplayName("FUNC-06 / UC-7 / FR-6 — при недоступности Wasteland Intel оценка получает статус «Н/Д»")
    void returnsUnavailableRiskWhenIntelIsDown() {
        when(intelClient.fetchThreats(SEGMENT_KEYS)).thenReturn(Optional.empty());

        RiskResult result = riskService.calculate(route, 5_000);

        assertThat(result).extracting(RiskResult::score, RiskResult::status).containsExactly(null, "NA");
    }

    @Test
    void incompleteIntelNeverProducesACalculatedScore() {
        when(intelClient.fetchThreats(SEGMENT_KEYS)).thenReturn(Optional.of(
                new ThreatReport("2026-12-08T12:00:00Z",
                        List.of(new SegmentThreat(SEGMENT_KEYS.getFirst(), 2, List.of())))));
        assertThat(riskService.calculate(route, 5_000).status()).isEqualTo("NA");
    }

    @Test
    void unknownDateDoesNotMakeAnIntelReportCurrent() {
        when(intelClient.fetchThreats(SEGMENT_KEYS)).thenReturn(Optional.of(new ThreatReport("unknown",
                SEGMENT_KEYS.stream().map(key -> new SegmentThreat(key, 0, List.of())).toList())));
        assertThat(riskService.calculate(route, 0).status()).isEqualTo("NA");
    }

    @Test
    void validOlderIntelIsMarkedStale() {
        when(intelClient.fetchThreats(SEGMENT_KEYS)).thenReturn(Optional.of(new ThreatReport("2020-01-01T00:00:00Z",
                SEGMENT_KEYS.stream().map(key -> new SegmentThreat(key, 0, List.of())).toList())));
        assertThat(riskService.calculate(route, 0).status()).isEqualTo("STALE");
    }

    private void stubThreatReport(int firstLevel, int secondLevel, int thirdLevel, int fourthLevel) {
        var report = new ThreatReport("2287-10-21T08:00:00Z", List.of(
                new SegmentThreat(SEGMENT_KEYS.get(0), firstLevel, List.of()),
                new SegmentThreat(SEGMENT_KEYS.get(1), secondLevel, List.of()),
                new SegmentThreat(SEGMENT_KEYS.get(2), thirdLevel, List.of()),
                new SegmentThreat(SEGMENT_KEYS.get(3), fourthLevel, List.of())));
        when(intelClient.fetchThreats(SEGMENT_KEYS)).thenReturn(Optional.of(report));
    }
}

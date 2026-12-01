package com.karavany.request.service;

import com.karavany.route.domain.Checkpoint;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class EtaServiceTest {

    @Test
    @DisplayName("FUNC-07 / UC-6 / FR-5 — ETA учитывает длину всех участков и сохраняет доли часа")
    void computesHoursFromTotalRouteDistance() {
        var route = new Route("GS-NIP", "Goodsprings — Nipton", true);
        Checkpoint origin = mock(Checkpoint.class);
        Checkpoint stop = mock(Checkpoint.class);
        Checkpoint destination = mock(Checkpoint.class);
        route.getSegments().add(new RouteSegment(route, 1, origin, stop, 14.5));
        route.getSegments().add(new RouteSegment(route, 2, stop, destination, 10));

        double etaHours = new EtaService().computeHours(route);

        assertEquals(6.125, etaHours);
    }
}

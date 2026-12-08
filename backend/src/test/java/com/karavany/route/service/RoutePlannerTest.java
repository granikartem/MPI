package com.karavany.route.service;

import com.karavany.route.domain.Checkpoint;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RoutePlannerTest {

    private final Route route = new Route("RT-4", "Primm → Novac", false);

    @Test
    @DisplayName("FUNC-32 / UC-5 — выбранные контрольные точки образуют непрерывный маршрут")
    void acceptsContinuousRoute() {
        var a = point("PRIMM");
        var b = point("NIPTON");
        var c = point("NOVAC");

        assertDoesNotThrow(() -> RoutePlanner.validate("Primm", "Novac",
                List.of(new RouteSegment(route, 1, a, b, 13.5), new RouteSegment(route, 2, b, c, 5))));
    }

    @Test
    @DisplayName("FUNC-32 / UC-5 — несвязанные участки отклоняются")
    void rejectsDisconnectedSegments() {
        var a = point("PRIMM");
        var b = point("NIPTON");
        var c = point("NOVAC");

        assertThrows(IllegalArgumentException.class, () -> RoutePlanner.validate("Primm", "Nipton",
                List.of(new RouteSegment(route, 1, a, b, 5), new RouteSegment(route, 2, c, b, 5))));
    }

    @ParameterizedTest(name = "{displayName} — {0} км")
    @ValueSource(doubles = {0, -1, Double.NaN, Double.POSITIVE_INFINITY})
    @DisplayName("FUNC-32 / UC-5 — участку нужна конечная положительная длина")
    void rejectsInvalidDistance(double distance) {
        var a = point("PRIMM");
        var b = point("NOVAC");

        assertThrows(IllegalArgumentException.class, () -> RoutePlanner.validate("Primm", "Novac",
                List.of(new RouteSegment(route, 1, a, b, distance))));
    }

    private static Checkpoint point(String code) {
        Checkpoint checkpoint = mock(Checkpoint.class);
        when(checkpoint.getCode()).thenReturn(code);
        return checkpoint;
    }
}

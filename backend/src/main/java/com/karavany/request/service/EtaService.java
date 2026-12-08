package com.karavany.request.service;

import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/** UC-1, FR-5: расчёт ETA по длине маршрута и средней скорости каравана. */
@Service
public class EtaService {

    /** Средняя скорость гужевого каравана, км/ч. */
    public static final double CARAVAN_SPEED_KMH = 4.0;

    public double computeHours(Route route) {
        double totalKm = route.getSegments().stream()
                .mapToDouble(RouteSegment::getDistanceKm)
                .sum();
        return totalKm / CARAVAN_SPEED_KMH;
    }

    public static LocalDateTime arrival(LocalDate date, LocalTime time, Double hours) {
        if (date == null || hours == null) {
            return null;
        }
        return date.atTime(time == null ? LocalTime.MIDNIGHT : time).plusMinutes(Math.round(hours * 60));
    }
}

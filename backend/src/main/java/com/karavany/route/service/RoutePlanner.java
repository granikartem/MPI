package com.karavany.route.service;

import com.karavany.request.service.EtaService;
import com.karavany.route.domain.Checkpoint;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import com.karavany.route.repository.CheckpointRepository;
import com.karavany.route.repository.RouteRepository;
import com.karavany.route.repository.RouteSegmentRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class RoutePlanner {

    public record SegmentSpec(String fromCode, String toCode, Double distanceKm) {}

    private final RouteRepository routes;
    private final RouteSegmentRepository segments;
    private final CheckpointRepository checkpoints;

    public RoutePlanner(RouteRepository routes, RouteSegmentRepository segments, CheckpointRepository checkpoints) {
        this.routes = routes;
        this.segments = segments;
        this.checkpoints = checkpoints;
    }

    public Route select(UUID organizationId, String origin, String destination, UUID templateId,
                        String routeName, List<SegmentSpec> specs) {
        if (templateId != null) {
            if (specs != null && !specs.isEmpty()) {
                throw new IllegalArgumentException("Выберите шаблон или укажите участки ручного маршрута");
            }
            Route template = routes.findByIdAndTemplateTrue(templateId)
                    .orElseThrow(() -> new IllegalArgumentException("Шаблон маршрута не найден"));
            validate(origin, destination, template.getSegments());
            return template;
        }
        if (specs == null || specs.isEmpty()) {
            throw new IllegalArgumentException("Укажите хотя бы один участок маршрута");
        }
        String name = routeName == null || routeName.isBlank()
                ? "Ручной маршрут: " + origin + " → " + destination : routeName.strip();
        if (name.length() > 255) {
            throw new IllegalArgumentException("Название маршрута должно содержать до 255 символов");
        }
        Route route = new Route("RT-" + routes.nextCodeNumber(), name, organizationId);
        List<RouteSegment> planned = new ArrayList<>();
        for (SegmentSpec spec : specs) {
            if (spec == null || spec.distanceKm() == null) {
                throw new IllegalArgumentException("Заполните контрольные точки и расстояние каждого участка");
            }
            planned.add(new RouteSegment(route, planned.size() + 1,
                    checkpoint(spec.fromCode()), checkpoint(spec.toCode()), spec.distanceKm()));
        }
        validate(origin, destination, planned);
        routes.save(route);
        segments.saveAll(planned);
        route.getSegments().addAll(planned);
        return route;
    }

    static void validate(String origin, String destination, List<RouteSegment> segments) {
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("В маршруте нет участков");
        }
        Checkpoint previous = null;
        double totalKm = 0;
        for (RouteSegment segment : segments) {
            if (segment.getFrom().getCode().equals(segment.getTo().getCode())
                    || !Double.isFinite(segment.getDistanceKm()) || segment.getDistanceKm() <= 0) {
                throw new IllegalArgumentException("Участок " + segment.getOrd()
                        + " должен соединять разные точки и иметь положительную длину");
            }
            if (previous != null && !previous.getCode().equals(segment.getFrom().getCode())) {
                throw new IllegalArgumentException("Участок " + segment.getOrd() + " не связан с предыдущим");
            }
            totalKm += segment.getDistanceKm();
            previous = segment.getTo();
        }
        if (!Double.isFinite(totalKm) || totalKm / EtaService.CARAVAN_SPEED_KMH * 60 > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Длина маршрута выходит за пределы расчёта ETA");
        }
        if (!matches(origin, segments.getFirst().getFrom()) || !matches(destination, segments.getLast().getTo())) {
            throw new IllegalArgumentException("Первая и последняя контрольные точки должны совпадать с пунктами заявки");
        }
    }

    private static boolean matches(String value, Checkpoint checkpoint) {
        return value != null && (value.strip().equalsIgnoreCase(checkpoint.getCode())
                || value.strip().equalsIgnoreCase(checkpoint.getName()));
    }

    private Checkpoint checkpoint(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Укажите контрольную точку");
        }
        return checkpoints.findByCode(code.strip())
                .orElseThrow(() -> new IllegalArgumentException("Контрольная точка не найдена: " + code));
    }
}

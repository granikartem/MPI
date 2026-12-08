package com.karavany.route.web;

import com.karavany.route.repository.RouteRepository;
import com.karavany.route.domain.RouteSegment;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/routes")
public class RouteController {

    private final RouteRepository routeRepository;

    public RouteController(RouteRepository routeRepository) {
        this.routeRepository = routeRepository;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public List<RouteOption> templates() {
        return routeRepository.findByTemplateTrue().stream()
                .map(r -> new RouteOption(r.getId(), r.getCode(), r.getName(),
                        r.getSegments().stream().map(Segment::from).toList()))
                .toList();
    }

    public record RouteOption(UUID id, String code, String name, List<Segment> segments) {
    }

    public record Segment(String fromCode, String fromName, String toCode, String toName, double distanceKm) {
        public static Segment from(RouteSegment segment) {
            return new Segment(segment.getFrom().getCode(), segment.getFrom().getName(),
                    segment.getTo().getCode(), segment.getTo().getName(), segment.getDistanceKm());
        }
    }
}

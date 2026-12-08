package com.karavany.route.service;

import com.karavany.request.service.EtaService;
import com.karavany.route.domain.Checkpoint;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import com.karavany.route.repository.CheckpointRepository;
import com.karavany.route.repository.RouteRepository;
import com.karavany.route.repository.RouteSegmentRepository;
import com.karavany.route.service.RoutePlanner.SegmentSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-56 / UC-5 / FR-1: выбор шаблона и ручной маршрут. */
class RoutePlannerSelectTest {

    private static final UUID ORG_ID = UUID.randomUUID();

    private final RouteRepository routes = mock(RouteRepository.class);
    private final RouteSegmentRepository segments = mock(RouteSegmentRepository.class);
    private final CheckpointRepository checkpoints = mock(CheckpointRepository.class);
    private final RoutePlanner planner = new RoutePlanner(routes, segments, checkpoints);

    @BeforeEach
    void setUp() {
        when(routes.nextCodeNumber()).thenReturn(7L);
        point("PRIMM", "Primm");
        point("NIPTON", "Nipton");
        point("NOVAC", "Novac");
    }

    private Checkpoint point(String code, String name) {
        Checkpoint checkpoint = mock(Checkpoint.class);
        when(checkpoint.getCode()).thenReturn(code);
        when(checkpoint.getName()).thenReturn(name);
        when(checkpoints.findByCode(code)).thenReturn(Optional.of(checkpoint));
        return checkpoint;
    }

    private Route select(String origin, String destination, UUID templateId, String name, List<SegmentSpec> specs) {
        return planner.select(ORG_ID, origin, destination, templateId, name, specs);
    }

    @Test
    @DisplayName("FUNC-56 / UC-5 / FR-1 — ручной маршрут сохраняется с кодом из последовательности и участками по порядку")
    void manualRouteIsSaved() {
        Route route = select("Primm", "Novac", null, " Мой маршрут ", List.of(
                new SegmentSpec("PRIMM", "NIPTON", 13.5), new SegmentSpec(" NIPTON ", "NOVAC", 5.0)));

        assertThat(route.getCode()).isEqualTo("RT-7");
        assertThat(route.getName()).isEqualTo("Мой маршрут");
        assertThat(route.getSegments()).hasSize(2);
        assertThat(route.getSegments().get(1).getOrd()).isEqualTo(2);
        verify(routes).save(route);
        verify(segments).saveAll(any());
    }

    @Test
    @DisplayName("FUNC-56 / UC-5 / FR-1 — без названия берётся «Ручной маршрут: откуда → куда»")
    void defaultName() {
        Route route = select("Primm", "Nipton", null, " ", List.of(new SegmentSpec("PRIMM", "NIPTON", 4.0)));

        assertThat(route.getName()).isEqualTo("Ручной маршрут: Primm → Nipton");
    }

    @Test
    @DisplayName("FUNC-56 / UC-5 / FR-1 — шаблон выбирается по идентификатору и проверяется на совпадение пунктов")
    void templateIsSelected() {
        UUID templateId = UUID.randomUUID();
        Route template = new Route("RT-1", "Primm → Novac", true);
        template.getSegments().add(new RouteSegment(template, 1, point("PRIMM", "Primm"), point("NOVAC", "Novac"), 20));
        when(routes.findByIdAndTemplateTrue(templateId)).thenReturn(Optional.of(template));

        assertThat(select("primm", "NOVAC", templateId, null, null)).isSameAs(template);
        assertThat(select("Primm", "Novac", templateId, null, List.of())).isSameAs(template);
        assertThatThrownBy(() -> select("Nipton", "Novac", templateId, null, null))
                .hasMessageContaining("совпадать с пунктами заявки");
    }

    @Test
    @DisplayName("FUNC-56 / UC-5 / FR-1 — шаблон вместе с ручными участками, неизвестный шаблон, пустой список")
    void selectionRejections() {
        UUID templateId = UUID.randomUUID();
        when(routes.findByIdAndTemplateTrue(templateId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> select("A", "B", templateId, null, List.of(new SegmentSpec("PRIMM", "NIPTON", 1.0))))
                .hasMessage("Выберите шаблон или укажите участки ручного маршрута");
        assertThatThrownBy(() -> select("A", "B", templateId, null, null))
                .hasMessage("Шаблон маршрута не найден");
        assertThatThrownBy(() -> select("A", "B", null, null, null))
                .hasMessage("Укажите хотя бы один участок маршрута");
        assertThatThrownBy(() -> select("A", "B", null, null, List.of()))
                .hasMessage("Укажите хотя бы один участок маршрута");
    }

    @Test
    @DisplayName("FUNC-56 / UC-5 / FR-1 — недостающие данные участка и неизвестная точка отклоняются, маршрут не сохраняется")
    void manualRouteValidation() {
        assertThatThrownBy(() -> select("Primm", "Nipton", null, null, java.util.Arrays.asList((SegmentSpec) null)))
                .hasMessageContaining("Заполните контрольные точки");
        assertThatThrownBy(() -> select("Primm", "Nipton", null, null, List.of(new SegmentSpec("PRIMM", "NIPTON", null))))
                .hasMessageContaining("Заполните контрольные точки");
        assertThatThrownBy(() -> select("Primm", "Nipton", null, null, List.of(new SegmentSpec(" ", "NIPTON", 1.0))))
                .hasMessage("Укажите контрольную точку");
        assertThatThrownBy(() -> select("Primm", "Nipton", null, null, List.of(new SegmentSpec("MARS", "NIPTON", 1.0))))
                .hasMessage("Контрольная точка не найдена: MARS");
        assertThatThrownBy(() -> select("Primm", "Nipton", null, "x".repeat(256),
                List.of(new SegmentSpec("PRIMM", "NIPTON", 1.0))))
                .hasMessageContaining("до 255 символов");
        assertThatThrownBy(() -> select("Primm", "Novac", null, null,
                List.of(new SegmentSpec("PRIMM", "NIPTON", 1.0))))
                .hasMessageContaining("совпадать с пунктами заявки");
        verify(routes, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-56 / UC-5 / FR-1 — проверка маршрута: пустой, петля, разрыв, слишком длинный")
    void validationRules() {
        Route route = new Route("RT", "T", false);
        Checkpoint a = point("PRIMM", "Primm");
        Checkpoint b = point("NIPTON", "Nipton");
        Checkpoint c = point("NOVAC", "Novac");

        assertThatThrownBy(() -> RoutePlanner.validate("Primm", "Nipton", List.of()))
                .hasMessage("В маршруте нет участков");
        assertThatThrownBy(() -> RoutePlanner.validate("Primm", "Primm", List.of(new RouteSegment(route, 1, a, a, 5))))
                .hasMessageContaining("разные точки");
        assertThatThrownBy(() -> RoutePlanner.validate("Primm", "Novac",
                List.of(new RouteSegment(route, 1, a, b, 5), new RouteSegment(route, 2, a, c, 5))))
                .hasMessageContaining("не связан с предыдущим");
        assertThatThrownBy(() -> RoutePlanner.validate("Primm", "Nipton",
                List.of(new RouteSegment(route, 1, a, b, Double.MAX_VALUE))))
                .hasMessageContaining("выходит за пределы");
        assertThatThrownBy(() -> RoutePlanner.validate(null, "Nipton", List.of(new RouteSegment(route, 1, a, b, 5))))
                .hasMessageContaining("совпадать с пунктами заявки");
    }

    @Test
    @DisplayName("FUNC-56 / UC-6 / FR-5 — момент прибытия: дата, время выхода и ETA; без данных — пусто")
    void arrivalTime() {
        assertThat(EtaService.arrival(LocalDate.of(2026, 12, 10), LocalTime.of(8, 0), 6.5))
                .isEqualTo(java.time.LocalDateTime.of(2026, 12, 10, 14, 30));
        assertThat(EtaService.arrival(LocalDate.of(2026, 12, 10), null, 1.0))
                .isEqualTo(java.time.LocalDateTime.of(2026, 12, 10, 1, 0));
        assertThat(EtaService.arrival(null, null, 1.0)).isNull();
        assertThat(EtaService.arrival(LocalDate.of(2026, 12, 10), null, null)).isNull();
    }
}

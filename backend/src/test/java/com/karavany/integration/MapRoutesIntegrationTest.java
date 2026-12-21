package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Карта маршрутов Мохава (UC-5, UC-6, UC-7): расширение V12/V13 — новые контрольные точки
 * с координатами для SVG-схемы и новые шаблонные маршруты RT-N.
 *
 * <p>Проверяется: справочник отдаёт все локации с координатами; шаблоны связны, уникальны,
 * покрывают новые точки; заявка по новому шаблону получает ETA и risk_score по данным Intel;
 * ручной маршрут по новым точкам тоже сохраняется и считается.
 */
@DisplayName("INT-294…INT-296 / UC-5, UC-6, UC-7 — карта маршрутов: новые локации, шаблоны и расчёт по ним")
class MapRoutesIntegrationTest extends TripIntegrationTestBase {

    private static final int EXPECTED_CHECKPOINTS = 21;
    private static final int EXPECTED_TEMPLATES = 18;

    @Test
    @DisplayName("INT-294 / UC-5 — справочник карты: 21 контрольная точка с координатами 0..100, 18 шаблонов, 44 участка; коды и маршруты уникальны, цепочки связны")
    void mapCatalogHasAllLocationsAndTemplates() throws Exception {
        TestOrg org = newOrganization();

        JsonNode checkpoints = body(getJson(org.as("DISPATCHER"), "/api/checkpoints").andExpect(status().isOk()));
        assertThat(checkpoints).hasSize(EXPECTED_CHECKPOINTS);
        Set<String> codes = new LinkedHashSet<>();
        for (JsonNode point : checkpoints) {
            String code = point.get("code").asText();
            assertThat(codes.add(code)).as("код точки %s уникален", code).isTrue();
            assertThat(point.get("name").asText()).as("имя точки %s", code).isNotBlank();
            assertThat(point.has("mapX") && !point.get("mapX").isNull())
                    .as("у точки %s есть mapX для карты", code).isTrue();
            assertThat(point.get("mapX").asInt()).as("mapX %s в 0..100", code).isBetween(0, 100);
            assertThat(point.get("mapY").asInt()).as("mapY %s в 0..100", code).isBetween(0, 100);
        }
        assertThat(codes).contains("GOODSPRINGS", "PRIMM", "NIPTON", "NOVAC", "NEW_VEGAS",
                "MOJAVE_OUTPOST", "RED_ROCK", "HIDDEN_VALLEY", "JACOBSTOWN", "SLOAN", "BLACK_MOUNTAIN",
                "BOULDER_CITY", "FREESIDE", "CAMP_MCCARRAN", "NELSON", "COTTONWOOD_COVE", "SEARCHLIGHT",
                "THE_FORT", "REPCONN", "QUARRY_JUNCTION", "CAMP_FORLORN_HOPE");

        JsonNode routes = body(getJson(org.as("DISPATCHER"), "/api/routes").andExpect(status().isOk()));
        assertThat(routes).hasSize(EXPECTED_TEMPLATES);
        Set<String> routeCodes = new LinkedHashSet<>();
        int totalSegments = 0;
        for (JsonNode route : routes) {
            String code = route.get("code").asText();
            assertThat(routeCodes.add(code)).as("код шаблона %s уникален", code).isTrue();
            assertThat(code).matches("RT-\\d+");
            assertThat(route.get("name").asText()).isNotBlank();
            JsonNode segments = route.get("segments");
            assertThat(segments.size()).as("в шаблоне %s есть участки", code).isGreaterThanOrEqualTo(1);
            String previousTo = null;
            for (JsonNode segment : segments) {
                totalSegments++;
                assertThat(codes).as("точка fromCode %s есть в справочнике", segment.get("fromCode").asText())
                        .contains(segment.get("fromCode").asText());
                assertThat(codes).as("точка toCode %s есть в справочнике", segment.get("toCode").asText())
                        .contains(segment.get("toCode").asText());
                assertThat(segment.get("distanceKm").asDouble()).isPositive();
                assertThat(segment.get("fromCode").asText())
                        .as("участки шаблона %s образуют цепочку", code)
                        .isEqualTo(previousTo == null ? route.get("segments").get(0).get("fromCode").asText() : previousTo);
                previousTo = segment.get("toCode").asText();
            }
        }
        assertThat(totalSegments).as("всего участков в 18 шаблонах (V2: 6 + V12: 38)").isEqualTo(44);
        assertThat(routeCodes).contains("RT-1", "RT-2");

        // Новые шаблоны существуют и содержат новые точки.
        List<String> names = new ArrayList<>();
        routes.forEach(route -> names.add(route.get("name").asText()));
        assertThat(names).contains("Mojave Outpost -> New Vegas (через I-15)", "New Vegas -> Cottonwood Cove",
                "Primm -> Jacobstown (северная петля)", "Sloan -> Quarry Junction -> Black Mountain",
                "The Fort -> Camp Forlorn Hope");
        JsonNode mojaveToVegas = routeByName(routes, "Mojave Outpost -> New Vegas (через I-15)");
        assertThat(segmentChain(mojaveToVegas)).containsExactly(
                "MOJAVE_OUTPOST-PRIMM:20.0", "PRIMM-NIPTON:40.0", "NIPTON-NOVAC:55.0", "NOVAC-NEW_VEGAS:60.0");
        JsonNode quarry = routeByName(routes, "Sloan -> Quarry Junction -> Black Mountain");
        assertThat(segmentChain(quarry)).containsExactly("SLOAN-QUARRY_JUNCTION:12.0", "QUARRY_JUNCTION-BLACK_MOUNTAIN:30.0");
    }

    @Test
    @DisplayName("INT-295 / UC-1, UC-5, UC-6, UC-7 — заявка по новому шаблону Mojave Outpost → New Vegas: ETA 43,75 ч, risk_score 64 (9 уровня угроз + 10 за груз 1000), статус OK")
    void requestOnNewTemplateGetsEtaAndRisk() throws Exception {
        TestOrg org = newOrganization();
        JsonNode routes = body(getJson(org.as("DISPATCHER"), "/api/routes").andExpect(status().isOk()));
        JsonNode route = routeByName(routes, "Mojave Outpost -> New Vegas (через I-15)");
        String routeId = route.get("id").asText();
        String routeCode = route.get("code").asText();

        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", Map.of(
                "origin", "Mojave Outpost", "destination", "New Vegas",
                "departureDate", LocalDate.now().plusDays(3).toString(),
                "departureTime", "08:00", "cargoDescription", "Карта: новый шаблон",
                "cargoValueCaps", 1000, "routeId", routeId)).andExpect(status().isCreated()));
        String id = created.get("id").asText();

        assertThat(created.get("routeCode").asText()).isEqualTo(routeCode);
        assertThat(created.get("routeName").asText()).isEqualTo("Mojave Outpost -> New Vegas (через I-15)");
        assertThat(created.get("etaHours").asDouble()).isEqualTo(43.75);
        assertThat(created.get("riskScore").asInt()).isEqualTo(64);
        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");
        assertThat(created.get("recommendation").asText()).contains("Высокий риск");
        assertThat(created.get("status").asText()).isEqualTo("DRAFT");

        JsonNode risk = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id + "/risk").andExpect(status().isOk()));
        assertThat(risk.get("threatSum").asInt()).as("1+4+3+1 уровней новых участков").isEqualTo(9);
        assertThat(risk.get("base").asInt()).isEqualTo(54);
        assertThat(risk.get("cargoFactor").asInt()).isEqualTo(10);
        assertThat(risk.get("score").asInt()).isEqualTo(64);
        assertThat(risk.get("segments")).hasSize(4);
        assertThat(risk.get("segments").get(0).get("segment").asText()).isEqualTo("MOJAVE_OUTPOST-PRIMM");
        assertThat(risk.get("segments").get(2).get("segment").asText()).isEqualTo("NIPTON-NOVAC");

        JsonNode detail = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id).andExpect(status().isOk()));
        assertThat(detail.get("template").asBoolean()).isTrue();
        assertThat(detail.get("segments")).hasSize(4);
        assertThat(detail.get("segments").get(0).get("fromName").asText()).isEqualTo("Mojave Outpost");
        assertThat(detail.get("segments").get(3).get("toName").asText()).isEqualTo("New Vegas");
    }

    @Test
    @DisplayName("INT-296 / UC-5, UC-6, UC-7 — ручной маршрут по новым точкам Goodsprings → Red Rock → Hidden Valley: сохраняется, ETA 18,75 ч, risk_score 60 (уровни 2+3 → база 30, +30 за груз 20000)")
    void manualRouteOnNewCheckpointsIsAccepted() throws Exception {
        TestOrg org = newOrganization();
        Map<String, Object> body = Map.of(
                "origin", "Goodsprings", "destination", "Hidden Valley",
                "departureDate", LocalDate.now().plusDays(3).toString(), "departureTime", "08:00",
                "cargoDescription", "Карта: ручной маршрут", "cargoValueCaps", 20000,
                "routeName", "Через Red Rock", "segments", List.of(
                        Map.of("fromCode", "GOODSPRINGS", "toCode", "RED_ROCK", "distanceKm", 45),
                        Map.of("fromCode", "RED_ROCK", "toCode", "HIDDEN_VALLEY", "distanceKm", 30)));
        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", body).andExpect(status().isCreated()));
        String id = created.get("id").asText();

        assertThat(created.get("routeName").asText()).isEqualTo("Через Red Rock");
        assertThat(created.get("etaHours").asDouble()).isEqualTo(18.75);
        assertThat(created.get("riskScore").asInt()).as("GOODSPRINGS-RED_ROCK 2 + RED_ROCK-HIDDEN_VALLEY 3 = 5 → 30, +30 за 20000").isEqualTo(60);
        assertThat(created.get("riskStatus").asText()).isEqualTo("OK");

        JsonNode detail = body(getJson(org.as("DISPATCHER"), "/api/requests/" + id).andExpect(status().isOk()));
        assertThat(detail.get("template").asBoolean()).isFalse();
        assertThat(detail.get("segments")).hasSize(2);
        assertThat(detail.get("segments").get(1).get("toName").asText()).isEqualTo("Hidden Valley");
    }

    private static JsonNode routeByName(JsonNode routes, String name) {
        for (JsonNode route : routes) {
            if (name.equals(route.get("name").asText())) {
                return route;
            }
        }
        throw new AssertionError("Шаблон не найден: " + name);
    }

    private static List<String> segmentChain(JsonNode route) {
        List<String> chain = new ArrayList<>();
        route.get("segments").forEach(segment -> chain.add(segment.get("fromCode").asText() + "-"
                + segment.get("toCode").asText() + ":" + segment.get("distanceKm").asDouble()));
        return chain;
    }
}

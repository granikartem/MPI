package com.karavany.request.domain;

import com.karavany.risk.RiskLevel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchiveSearchTest {

    @Test
    @DisplayName("FUNC-31 / UC-4 / FR-4 — поиск находит термины в разных полях без учёта регистра")
    void findsTermsAcrossArchiveFields() {
        var entry = new RegistryEntry(UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001"),
                "RT-3", null, "Primm", "Novac", LocalDate.of(2287, 10, 21), "Инструменты",
                100, null, null, "NA", RiskLevel.UNKNOWN, null, RequestStatus.CLOSED,
                null, null, null, null, null);

        assertTrue(ArchiveSearch.matching(RegistryScope.COMPLETED, " PRIMM  инструменты ").test(entry));
        assertFalse(ArchiveSearch.matching(RegistryScope.COMPLETED, "Primm лекарства").test(entry));
    }

    @Test
    @DisplayName("FUNC-31 / UC-4 / FR-4 — поисковый запрос доступен только в архивном срезе")
    void rejectsQueriesForActiveTrips() {
        assertThrows(IllegalArgumentException.class, () -> ArchiveSearch.matching(RegistryScope.ACTIVE, "Primm"));
    }
}

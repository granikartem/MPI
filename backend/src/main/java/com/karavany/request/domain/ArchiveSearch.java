package com.karavany.request.domain;

import java.util.Locale;
import java.util.function.Predicate;
import java.util.stream.Stream;

public final class ArchiveSearch {

    private ArchiveSearch() {}

    public static Predicate<RegistryEntry> matching(RegistryScope scope, String rawQuery) {
        String query = rawQuery == null ? "" : rawQuery.strip().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) {
            return entry -> true;
        }
        if (scope != RegistryScope.COMPLETED || query.length() > 200) {
            throw new IllegalArgumentException("Поисковый запрос до 200 символов доступен в архиве рейсов");
        }
        String[] terms = query.split("\\s+");
        return entry -> {
            String fields = String.join(" ", Stream.of(entry.id().toString(), entry.routeCode(), entry.routeName(),
                    entry.origin(), entry.destination(), entry.cargoDescription(), entry.departureDate().toString())
                    .filter(value -> value != null).toList()).toLowerCase(Locale.ROOT);
            return Stream.of(terms).allMatch(fields::contains);
        };
    }
}

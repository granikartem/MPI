package com.karavany.operations;

import com.karavany.operations.TripOperations.Gate;
import com.karavany.operations.TripOperations.Toll;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Component
public class NcrCheckpointClient {
    static final List<Gate> GATES = List.of(
            new Gate("MOJAVE_OUTPOST", "Mojave Outpost", "PRIMM"),
            new Gate("CAMP_SEARCHLIGHT", "Camp Searchlight", "NOVAC"),
            new Gate("HOOVER_DAM", "Hoover Dam", "NEW_VEGAS")
    );

    private final RestClient client;

    public NcrCheckpointClient(@Value("${ncr.base-url}") String baseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(2000);
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    Optional<Toll> quote(Gate gate) {
        try {
            Toll quote = client.get().uri("/ncr/tolls/{code}", gate.code()).retrieve().body(Toll.class);
            return Optional.ofNullable(quote).filter(value -> gate.code().equals(value.gateCode())
                    && value.name() != null && !value.name().isBlank()
                    && validAmount(value.amount()) && validCurrency(value.currency())
                    && value.asOf() != null && !value.asOf().isBefore(OffsetDateTime.now().minusHours(24)));
        } catch (RestClientException e) {
            return Optional.empty();
        }
    }

    static boolean validAmount(java.math.BigDecimal amount) {
        return amount != null && amount.signum() >= 0
                && amount.compareTo(java.math.BigDecimal.valueOf(1_000_000_000)) <= 0
                && amount.stripTrailingZeros().scale() <= 2;
    }

    static boolean validCurrency(String currency) {
        return currency != null && currency.matches("[A-Z]{3,8}");
    }
}

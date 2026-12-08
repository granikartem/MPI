package com.karavany.risk;

public record RiskRecommendation(int minimumGuards, boolean requiresMedic, String message) {

    public static RiskRecommendation from(Integer score, String status) {
        return switch (RiskLevel.of(score, status)) {
            case CRITICAL -> new RiskRecommendation(8, true,
                    "Критический риск: охрана ≥8, медик обязателен, удвоенные припасы");
            case HIGH -> new RiskRecommendation(6, false, "Высокий риск: охрана ≥6, усиленные припасы");
            case MEDIUM -> new RiskRecommendation(4, false, "Средний риск: охрана ≥4, стандартные припасы");
            case LOW -> new RiskRecommendation(2, false, "Низкий риск: охрана ≥2, базовые припасы");
            case UNKNOWN -> null;
        };
    }
}

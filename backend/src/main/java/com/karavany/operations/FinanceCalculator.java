package com.karavany.operations;

import com.karavany.operations.TripOperations.FinanceEntry;
import com.karavany.operations.TripOperations.GatePassage;
import com.karavany.operations.TripOperations.Money;
import com.karavany.operations.TripOperations.Reception;
import com.karavany.organization.domain.Role;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Расчёт итогового финансового отчёта по рейсу (UC-21, FR-22).
 *
 * <p>Чистая функция без обращений к базе: все исходные данные приходят аргументами, поэтому
 * правила (приведение к крышкам, пробелы в данных, итог) проверяются модульными тестами.
 * Доходы входят в отчёт со знаком «+», расходы — со знаком «−»; итог — сумма строк в крышках.
 */
final class FinanceCalculator {

    static final String BASE_CURRENCY = "CAPS";
    static final int CAPS_SCALE = 2;

    private FinanceCalculator() {
    }

    record CrewLine(String name, Role role, Integer rateCaps) {
    }

    record SupplyUsage(String kind, int quantity, BigDecimal unitPriceCaps) {
    }

    record Inputs(Money deliveryFee, int tripDays, List<CrewLine> crew, List<SupplyUsage> supplies,
                  List<GatePassage> tolls, Reception reception, Map<String, BigDecimal> rates) {
    }

    /** {@code totalCaps} задан, только если пробелов в данных нет и итог можно подтвердить. */
    record Result(List<FinanceEntry> entries, BigDecimal totalCaps, List<String> missing) {
        boolean complete() {
            return missing.isEmpty();
        }
    }

    static Result calculate(Inputs in) {
        List<String> missing = new ArrayList<>();
        List<FinanceEntry> entries = new ArrayList<>();
        Set<String> missingRates = new LinkedHashSet<>();

        if (in.deliveryFee() == null) {
            missing.add("Стоимость перевозки");
        } else {
            entries.add(entry("Доход: стоимость перевозки", in.deliveryFee().amount(),
                    in.deliveryFee().currency(), in.rates(), missingRates, 1));
        }

        if (in.crew().isEmpty()) {
            missing.add("Состав команды рейса");
        }
        if (in.tripDays() <= 0 && !in.crew().isEmpty()) {
            missing.add("Время выхода и доставки рейса (для расчёта оплаты команды)");
        }
        for (CrewLine member : in.crew()) {
            if (member.rateCaps() == null) {
                missing.add("Ставка сотрудника: " + member.name() + " (UC-31)");
            } else if (in.tripDays() > 0) {
                BigDecimal pay = BigDecimal.valueOf(member.rateCaps()).multiply(BigDecimal.valueOf(in.tripDays()));
                entries.add(entry("Оплата команды: " + member.name() + " (" + member.role().label() + ") — "
                        + member.rateCaps() + " кр./сут. × " + in.tripDays() + " сут.",
                        pay, BASE_CURRENCY, in.rates(), missingRates, -1));
            }
        }

        for (SupplyUsage supply : in.supplies()) {
            if (supply.unitPriceCaps() == null) {
                missing.add("Цена припаса: " + supply.kind());
            } else {
                entries.add(entry("Припасы: " + supply.kind() + " × " + supply.quantity(),
                        supply.unitPriceCaps().multiply(BigDecimal.valueOf(supply.quantity())),
                        BASE_CURRENCY, in.rates(), missingRates, -1));
            }
        }

        for (GatePassage toll : in.tolls()) {
            if (toll.amount() == null) {
                missing.add("Подтверждённая пошлина: " + toll.name());
            } else {
                entries.add(entry("Пошлина КПП: " + toll.name(), toll.amount(), toll.currency(),
                        in.rates(), missingRates, -1));
            }
        }

        if (in.reception() == null) {
            missing.add("Результат приёмки");
        } else if (!in.reception().matches()) {
            long wrong = in.reception().lines().stream()
                    .filter(line -> line.expected() != line.received()).count();
            entries.add(new FinanceEntry("Расхождения при приёмке: позиций с расхождением — " + wrong
                    + (in.reception().sealIntact() ? "" : ", пломба нарушена"),
                    BigDecimal.ZERO, BASE_CURRENCY, BigDecimal.ONE, zero()));
        }

        for (String currency : missingRates) {
            missing.add("Курс " + currency + " к крышкам");
        }

        // Неподтверждённый итог не выдаётся (UC-21, альт. 2а и 3а): при пробелах итога нет.
        BigDecimal total = missing.isEmpty()
                ? entries.stream().map(FinanceEntry::caps).reduce(zero(), BigDecimal::add)
                : null;
        return new Result(entries, total, missing);
    }

    /** Строка отчёта: исходная сумма и валюта сохраняются, к ним добавляется курс и результат в крышках. */
    private static FinanceEntry entry(String label, BigDecimal amount, String currency,
                                      Map<String, BigDecimal> rates, Set<String> missingRates, int sign) {
        BigDecimal rate = BASE_CURRENCY.equals(currency) ? BigDecimal.ONE : rates.get(currency);
        if (rate == null) {
            missingRates.add(currency);
            // Строка без курса в отчёт не попадает: итог по ней подтвердить нельзя (UC-21, альт. 3а).
            return new FinanceEntry(label, amount, currency, null, null);
        }
        BigDecimal caps = amount.multiply(rate).setScale(CAPS_SCALE, RoundingMode.HALF_UP);
        return new FinanceEntry(label, amount, currency, rate, sign < 0 ? caps.negate() : caps);
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(CAPS_SCALE);
    }
}

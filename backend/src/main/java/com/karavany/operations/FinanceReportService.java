package com.karavany.operations;

import com.karavany.audit.RequestAudit;
import com.karavany.operations.FinanceCalculator.CrewLine;
import com.karavany.operations.FinanceCalculator.Inputs;
import com.karavany.operations.FinanceCalculator.Result;
import com.karavany.operations.FinanceCalculator.SupplyUsage;
import com.karavany.operations.TripOperations.Event;
import com.karavany.operations.TripOperations.FinanceInput;
import com.karavany.operations.TripOperations.FinanceOverview;
import com.karavany.operations.TripOperations.FinanceReport;
import com.karavany.operations.TripOperations.GatePassage;
import com.karavany.operations.TripOperations.Kind;
import com.karavany.operations.TripOperations.Money;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Role;
import com.karavany.organization.repository.AppUserRepository;
import com.karavany.preparation.TripPreparation.SupplyKind;
import com.karavany.preparation.TripPreparationStore;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.security.UserPrincipal;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Финансовый отчёт по рейсу (UC-21, FR-22): сбор исходных данных рейса и сохранение результата.
 *
 * <p>Арифметика вынесена в {@link FinanceCalculator}. Сохранённый отчёт молча не переписывается:
 * повторное формирование возможно только с явным признаком {@code replace} — ставки (UC-31) и курсы
 * со временем меняются, и прежние суммы нельзя подменять незаметно.
 */
@Service
public class FinanceReportService {

    private static final BigDecimal MAX_RATE = BigDecimal.valueOf(1_000_000);

    private final TripOperationsStore store;
    private final TripPreparationStore preparation;
    private final AppUserRepository users;
    private final RequestAudit audit;

    public FinanceReportService(TripOperationsStore store, TripPreparationStore preparation,
                                AppUserRepository users, RequestAudit audit) {
        this.store = store;
        this.preparation = preparation;
        this.users = users;
        this.audit = audit;
    }

    /** Основной поток, шаги 1–2: что уже есть в системе и каких данных не хватает. */
    FinanceOverview overview(CaravanRequest request, UserPrincipal actor) {
        requireReportable(request, actor);
        UUID id = request.getId();
        var tolls = tolls(id);
        var report = store.report(id).orElse(null);
        var gathered = gather(request, null);
        Result preview = FinanceCalculator.calculate(gathered);
        return new FinanceOverview(report, tolls, store.hasReception(id),
                report == null ? preview.missing() : List.of(),
                gathered.supplies().stream().map(SupplyUsage::kind).toList(), tollCurrencies(tolls));
    }

    /**
     * Основной поток, шаги 3–5: приведение к крышкам, итог и сохранение.
     *
     * @return отчёт — если итог подтверждён; иначе обзор со списком пробелов, ничего не сохраняется
     */
    FinanceOverview generate(CaravanRequest request, FinanceInput input, UserPrincipal actor) {
        requireReportable(request, actor);
        UUID id = request.getId();
        var existing = store.report(id);
        if (existing.isPresent() && !input.replace()) {
            throw new StatusTransitionException(
                    "Финансовый отчёт уже сформирован; для пересчёта подтвердите замену сохранённого отчёта");
        }
        Inputs inputs = gather(request, validated(input));
        Result result = FinanceCalculator.calculate(inputs);
        var tolls = tolls(id);
        if (!result.missing().isEmpty()) {
            return new FinanceOverview(existing.orElse(null), tolls, store.hasReception(id), result.missing(),
                    inputs.supplies().stream().map(SupplyUsage::kind).toList(), tollCurrencies(tolls));
        }

        var report = new FinanceReport(OffsetDateTime.now(), result.entries(), result.totalCaps());
        store.saveReport(id, report);
        audit.record(existing.isPresent() ? "FINANCE_REPORT_REPLACED" : "FINANCE_REPORT_GENERATED", request, actor,
                Map.of("totalCaps", report.totalCaps(), "entries", report.entries().size()));
        return new FinanceOverview(report, tolls, true, List.of(),
                inputs.supplies().stream().map(SupplyUsage::kind).toList(), tollCurrencies(tolls));
    }

    private void requireReportable(CaravanRequest request, UserPrincipal actor) {
        actor.requireRole(Role.DISPATCHER);
        if (request.getStatus() != RequestStatus.DELIVERED && request.getStatus() != RequestStatus.CLOSED) {
            throw new StatusTransitionException("Финансовый отчёт доступен после доставки");
        }
    }

    private Inputs gather(CaravanRequest request, FinanceInput input) {
        UUID id = request.getId();
        var crewMembers = preparation.crew(id);
        Map<UUID, Integer> rates = users.findAllById(crewMembers.stream().map(m -> m.userId()).toList()).stream()
                .filter(user -> user.getRateCaps() != null)
                .collect(Collectors.toMap(AppUser::getId, AppUser::getRateCaps));
        var crew = crewMembers.stream()
                .map(member -> new CrewLine(member.name(), member.role(), rates.get(member.userId())))
                .toList();

        Map<String, BigDecimal> prices = input == null || input.supplyPrices() == null
                ? Map.of() : input.supplyPrices();
        var supplies = new ArrayList<SupplyUsage>();
        preparation.reservedSupplies(id).forEach((kind, quantity) ->
                supplies.add(new SupplyUsage(kind.name(), quantity, prices.get(kind.name()))));

        Map<String, BigDecimal> exchange = input == null || input.rates() == null ? Map.of() : input.rates();
        return new Inputs(input == null ? null : input.deliveryFee(), tripDays(id), crew, supplies,
                tolls(id), store.reception(id).orElse(null), exchange);
    }

    /**
     * Сутки рейса: от выхода на маршрут до подтверждения доставки включительно; 0 — данных нет.
     * Выход берётся из события {@code DEPARTED}, а если рейс вышел ручным переводом статуса
     * {@code READY → EN_ROUTE} без полевого события — из времени этого перехода в истории статусов
     * (см. {@link TripPreparationStore#departureTime(java.util.UUID)}).
     */
    private int tripDays(UUID requestId) {
        var departed = preparation.departureTime(requestId);
        var delivered = preparation.delivery(requestId).map(d -> d.deliveredAt());
        if (departed.isEmpty() || delivered.isEmpty()) {
            return 0;
        }
        long days = ChronoUnit.DAYS.between(departed.get().toLocalDate(),
                delivered.get().withOffsetSameInstant(departed.get().getOffset()).toLocalDate());
        return (int) Math.max(1, days + 1);
    }

    private List<GatePassage> tolls(UUID requestId) {
        return store.events(requestId).stream().filter(event -> event.kind() == Kind.GATE)
                .map(Event::gate).toList();
    }

    private static List<String> tollCurrencies(List<GatePassage> tolls) {
        Set<String> currencies = new LinkedHashSet<>();
        for (GatePassage toll : tolls) {
            if (toll.currency() != null && !FinanceCalculator.BASE_CURRENCY.equals(toll.currency())) {
                currencies.add(toll.currency());
            }
        }
        return List.copyOf(currencies);
    }

    /** Проверка введённых диспетчером значений: суммы, валюты, курсы и названия припасов. */
    static FinanceInput validated(FinanceInput input) {
        Money fee = input.deliveryFee();
        if (fee != null) {
            if (!NcrCheckpointClient.validAmount(fee.amount()) || !NcrCheckpointClient.validCurrency(fee.currency())) {
                throw new IllegalArgumentException("Проверьте стоимость перевозки и валюту");
            }
        }
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        if (input.supplyPrices() != null) {
            input.supplyPrices().forEach((kind, price) -> {
                try {
                    SupplyKind.valueOf(kind);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Неизвестный вид припасов: " + kind);
                }
                if (!NcrCheckpointClient.validAmount(price)) {
                    throw new IllegalArgumentException("Проверьте цену припаса: " + kind);
                }
                prices.put(kind, price);
            });
        }
        Map<String, BigDecimal> rates = new LinkedHashMap<>();
        if (input.rates() != null) {
            input.rates().forEach((currency, rate) -> {
                if (!NcrCheckpointClient.validCurrency(currency) || rate == null || rate.signum() <= 0
                        || rate.compareTo(MAX_RATE) > 0 || rate.stripTrailingZeros().scale() > 4) {
                    throw new IllegalArgumentException("Проверьте курс валюты " + currency);
                }
                // Крышка — базовая валюта: её курс всегда 1 и вводу не подлежит.
                if (!FinanceCalculator.BASE_CURRENCY.equals(currency)) {
                    rates.put(currency, rate);
                }
            });
        }
        return new FinanceInput(fee, prices, rates, input.replace());
    }
}

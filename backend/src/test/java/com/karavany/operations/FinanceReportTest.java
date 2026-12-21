package com.karavany.operations;

import com.karavany.audit.RequestAudit;
import com.karavany.operations.FinanceCalculator.CrewLine;
import com.karavany.operations.FinanceCalculator.Inputs;
import com.karavany.operations.FinanceCalculator.Result;
import com.karavany.operations.FinanceCalculator.SupplyUsage;
import com.karavany.operations.TripOperations.*;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Role;
import com.karavany.organization.repository.AppUserRepository;
import com.karavany.preparation.TripPreparation.CrewMember;
import com.karavany.preparation.TripPreparation.Delivery;
import com.karavany.preparation.TripPreparation.SupplyKind;
import com.karavany.preparation.TripPreparationStore;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.UserPrincipal;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-49, FUNC-50 / UC-21, UC-31 / FR-22, FR-34: финансовый отчёт по рейсу. */
class FinanceReportTest {

    private static final OffsetDateTime DEPARTED = OffsetDateTime.parse("2026-12-01T08:00:00Z");
    private static final OffsetDateTime DELIVERED = OffsetDateTime.parse("2026-12-03T20:00:00Z");

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    private static Reception reception(boolean matches) {
        return new Reception(List.of(new ReceptionLine(1, "Вода", "шт", 10, matches ? 10 : 8)), "S-1", matches,
                matches, "", UUID.randomUUID(), "Кладовщик", DELIVERED, false);
    }

    private static GatePassage toll(String name, String amount, String currency) {
        return new GatePassage("G", name, amount == null ? null : d(amount), currency, "", null);
    }

    private static Inputs inputs(Money fee, int days, List<CrewLine> crew, List<SupplyUsage> supplies,
                                 List<GatePassage> tolls, Reception reception, Map<String, BigDecimal> rates) {
        return new Inputs(fee, days, crew, supplies, tolls, reception, rates);
    }

    // ---------- расчёт ----------

    @Test
    @DisplayName("FUNC-49 / UC-21 / FR-22 — доходы и расходы приводятся к крышкам, итог равен их сумме")
    void totalIsIncomeMinusExpenses() {
        Result result = FinanceCalculator.calculate(inputs(
                new Money(d("1000"), "CAPS"), 3,
                List.of(new CrewLine("Джо Кобб", Role.CARAVAN_MASTER, 100), new CrewLine("Элис", Role.GUARD, 50)),
                List.of(new SupplyUsage("WATER", 10, d("2.5"))),
                List.of(toll("Hoover Dam", "100", "NCR"), toll("Primm", "40", "CAPS")),
                reception(true), Map.of("NCR", d("0.5"))));

        assertThat(result.missing()).isEmpty();
        // 1000 − (100·3) − (50·3) − 25 − (100·0.5) − 40 = 435
        assertThat(result.totalCaps()).isEqualByComparingTo("435.00");
        assertThat(result.entries()).hasSize(6);
        assertThat(result.entries().get(0).caps()).isEqualByComparingTo("1000.00");
        assertThat(result.entries().get(1).caps()).isEqualByComparingTo("-300.00");
        var ncr = result.entries().stream().filter(e -> e.label().contains("Hoover")).findFirst().orElseThrow();
        assertThat(ncr.currency()).isEqualTo("NCR");
        assertThat(ncr.rate()).isEqualByComparingTo("0.5");
        assertThat(ncr.caps()).isEqualByComparingTo("-50.00");
    }

    @Test
    @DisplayName("FUNC-49 / UC-21 / FR-22 — округление до сотых крышки по правилу «половина вверх»")
    void roundsToHundredths() {
        Result result = FinanceCalculator.calculate(inputs(
                new Money(d("10"), "DEN"), 1, List.of(new CrewLine("Джо", Role.GUARD, 0)), List.of(), List.of(),
                reception(true), Map.of("DEN", d("0.3335"))));

        assertThat(result.entries().get(0).caps()).isEqualByComparingTo("3.34");
    }

    @Test
    @DisplayName("FUNC-49 / UC-21 / FR-22 — альт. 2а: пробелы перечисляются, подтверждённого итога нет")
    void gapsAreListedAndTotalIsWithheld() {
        Result result = FinanceCalculator.calculate(inputs(
                null, 0, List.of(new CrewLine("Джо Кобб", Role.GUARD, null)),
                List.of(new SupplyUsage("FOOD", 4, null)),
                List.of(toll("Hoover Dam", null, null)), null, Map.of()));

        assertThat(result.missing()).containsExactly(
                "Стоимость перевозки",
                "Время выхода и доставки рейса (для расчёта оплаты команды)",
                "Ставка сотрудника: Джо Кобб (UC-31)",
                "Цена припаса: FOOD",
                "Подтверждённая пошлина: Hoover Dam",
                "Результат приёмки");
        assertThat(result.totalCaps()).isNull();
        assertThat(result.complete()).isFalse();
    }

    @Test
    @DisplayName("FUNC-49 / UC-21 / FR-22 — альт. 3а: для валюты без курса итог не подтверждается")
    void missingExchangeRateWithholdsTotal() {
        Result result = FinanceCalculator.calculate(inputs(
                new Money(d("100"), "LEG"), 1, List.of(new CrewLine("Джо", Role.GUARD, 10)), List.of(),
                List.of(toll("Hoover", "5", "NCR"), toll("Primm", "7", "NCR")), reception(true), Map.of()));

        assertThat(result.missing()).containsExactly("Курс LEG к крышкам", "Курс NCR к крышкам");
        assertThat(result.totalCaps()).isNull();
        assertThat(result.entries().get(0).caps()).isNull();
    }

    @Test
    @DisplayName("FUNC-49 / UC-21 / FR-22 — состав команды обязателен; расхождение приёмки попадает отдельной строкой")
    void emptyCrewAndReceptionDiscrepancy() {
        Result empty = FinanceCalculator.calculate(inputs(
                new Money(d("100"), "CAPS"), 1, List.of(), List.of(), List.of(), reception(true), Map.of()));
        assertThat(empty.missing()).containsExactly("Состав команды рейса");

        Result mismatch = FinanceCalculator.calculate(inputs(
                new Money(d("100"), "CAPS"), 1, List.of(new CrewLine("Джо", Role.GUARD, 10)), List.of(), List.of(),
                reception(false), Map.of()));
        assertThat(mismatch.missing()).isEmpty();
        var line = mismatch.entries().get(mismatch.entries().size() - 1);
        assertThat(line.label()).contains("Расхождения при приёмке").contains("пломба нарушена");
        assertThat(line.caps()).isEqualByComparingTo("0");
        assertThat(mismatch.totalCaps()).isEqualByComparingTo("90.00");
    }

    // ---------- сервис ----------

    private final UUID requestId = UUID.randomUUID();
    private final UUID masterId = UUID.randomUUID();
    private final TripOperationsStore store = mock(TripOperationsStore.class);
    private final TripPreparationStore preparation = mock(TripPreparationStore.class);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final RequestAudit audit = mock(RequestAudit.class);
    private final CaravanRequest request = mock(CaravanRequest.class);
    private final FinanceReportService service = new FinanceReportService(store, preparation, users, audit);
    private final UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, UUID.randomUUID());

    @BeforeEach
    void setUp() {
        when(request.getId()).thenReturn(requestId);
        when(request.getStatus()).thenReturn(RequestStatus.DELIVERED);
        when(store.report(requestId)).thenReturn(Optional.empty());
        when(store.hasReception(requestId)).thenReturn(true);
        when(store.reception(requestId)).thenReturn(Optional.of(reception(true)));
        when(store.events(requestId)).thenReturn(List.of(departed()));
        when(preparation.departureTime(requestId)).thenReturn(Optional.of(DEPARTED));
        when(preparation.crew(requestId)).thenReturn(List.of(
                new CrewMember(Role.CARAVAN_MASTER, masterId, "Джо Кобб", true, false)));
        when(preparation.delivery(requestId)).thenReturn(Optional.of(new Delivery(UUID.randomUUID(), masterId,
                "S-1", true, true, "Получатель", "", DELIVERED, 35, -115)));
        var supplies = new EnumMap<SupplyKind, Integer>(SupplyKind.class);
        supplies.put(SupplyKind.WATER, 10);
        when(preparation.reservedSupplies(requestId)).thenReturn(supplies);
        AppUser master = TestData.user(masterId, null, Role.CARAVAN_MASTER, "joe.cobb");
        master.assignRate(100);
        when(users.findAllById(any())).thenReturn(List.of(master));
    }

    private static Event departed() {
        return new Event(UUID.randomUUID(), Kind.DEPARTED, UUID.randomUUID(), "Мастер", DEPARTED, 35, -115,
                null, null, null, null);
    }

    private static FinanceInput input(boolean replace) {
        return new FinanceInput(new Money(d("1000"), "CAPS"), Map.of("WATER", d("2")), Map.of(), replace);
    }

    @Test
    @DisplayName("FUNC-50 / UC-21 / FR-22 — рейс из трёх суток формирует отчёт, ставка берётся из UC-31")
    void generatesAndStoresReport() {
        var overview = service.generate(request, input(false), dispatcher);

        assertThat(overview.missing()).isEmpty();
        // 1000 − 100·3 суток (1 декабря 08:00 — 3 декабря 20:00) − 10·2 = 680
        assertThat(overview.report().totalCaps()).isEqualByComparingTo("680.00");
        verify(store).saveReport(eq(requestId), any(FinanceReport.class));
        verify(audit).record(eq("FINANCE_REPORT_GENERATED"), eq(request), eq(dispatcher), any());
    }

    @Test
    @DisplayName("FUNC-50 / UC-21 / FR-22 — рейс в одни сутки считается за одни сутки")
    void sameDayTripIsOneDay() {
        when(preparation.delivery(requestId)).thenReturn(Optional.of(new Delivery(UUID.randomUUID(), masterId,
                "S-1", true, true, "Получатель", "", DEPARTED.plusHours(5), 35, -115)));

        assertThat(service.generate(request, input(false), dispatcher).report().totalCaps())
                .isEqualByComparingTo("880.00");
    }

    @Test
    @DisplayName("FUNC-50 / UC-21 / FR-22 — без события DEPARTED (ручной выход READY → EN_ROUTE) сутки считаются "
            + "по времени перехода в EN_ROUTE из истории статусов")
    void manualEnRouteUsesStatusHistoryDeparture() {
        when(store.events(requestId)).thenReturn(List.of());

        var overview = service.generate(request, input(false), dispatcher);

        assertThat(overview.missing()).isEmpty();
        assertThat(overview.report().totalCaps()).isEqualByComparingTo("680.00");
        verify(store).saveReport(eq(requestId), any(FinanceReport.class));
    }

    @Test
    @DisplayName("FUNC-50 / UC-21 / FR-22 — без выхода рейса (нет ни DEPARTED, ни перехода в EN_ROUTE) сутки неизвестны: "
            + "отчёт не формируется, в пробелах время выхода и доставки")
    void unknownDepartureLeavesDurationMissing() {
        when(store.events(requestId)).thenReturn(List.of());
        when(preparation.departureTime(requestId)).thenReturn(Optional.empty());

        var overview = service.overview(request, dispatcher);

        assertThat(overview.report()).isNull();
        assertThat(overview.missing()).contains("Время выхода и доставки рейса (для расчёта оплаты команды)");
        verify(store, never()).saveReport(any(), any());
    }

    @Test
    @DisplayName("FUNC-50 / UC-31 / FR-34 — без назначенной ставки отчёт не формируется и не сохраняется")
    void missingRateBlocksReport() {
        AppUser master = TestData.user(masterId, null, Role.CARAVAN_MASTER, "joe.cobb");
        when(users.findAllById(any())).thenReturn(List.of(master));

        var overview = service.generate(request, input(false), dispatcher);

        assertThat(overview.report()).isNull();
        assertThat(overview.missing()).containsExactly("Ставка сотрудника: Джо Кобб (UC-31)");
        verify(store, never()).saveReport(any(), any());
    }

    @Test
    @DisplayName("FUNC-50 / UC-31 / FR-34 — сохранённый отчёт молча не переписывается: пересчёт только с replace")
    void savedReportIsNotReplacedSilently() {
        var saved = new FinanceReport(DELIVERED, List.of(), d("1"));
        when(store.report(requestId)).thenReturn(Optional.of(saved));

        assertThatThrownBy(() -> service.generate(request, input(false), dispatcher))
                .isInstanceOf(StatusTransitionException.class);

        var replaced = service.generate(request, input(true), dispatcher);

        assertThat(replaced.report().totalCaps()).isEqualByComparingTo("680.00");
        verify(audit).record(eq("FINANCE_REPORT_REPLACED"), eq(request), eq(dispatcher), any());
    }

    @Test
    @DisplayName("FUNC-50 / UC-21 / FR-22 — обзор показывает пробелы, виды припасов и валюты пошлин")
    void overviewListsGapsAndInputsToProvide() {
        var gate = new Event(UUID.randomUUID(), Kind.GATE, UUID.randomUUID(), "Мастер", DEPARTED, 35, -115, null,
                null, toll("Hoover Dam", "100", "NCR"), null);
        when(store.events(requestId)).thenReturn(List.of(departed(), gate));

        var overview = service.overview(request, dispatcher);

        assertThat(overview.report()).isNull();
        assertThat(overview.missing()).contains("Стоимость перевозки", "Цена припаса: WATER");
        assertThat(overview.supplyKinds()).containsExactly("WATER");
        assertThat(overview.tollCurrencies()).containsExactly("NCR");
        assertThat(overview.receptionRecorded()).isTrue();
    }

    @Test
    @DisplayName("FUNC-50 / UC-21 / FR-22 — при сохранённом отчёте обзор не требует данных; без выхода рейса сутки неизвестны")
    void overviewWithSavedReportAndUnknownDuration() {
        when(store.report(requestId)).thenReturn(Optional.of(new FinanceReport(DELIVERED, List.of(), d("5"))));
        when(store.events(requestId)).thenReturn(List.of());
        when(preparation.departureTime(requestId)).thenReturn(Optional.empty());

        var overview = service.overview(request, dispatcher);

        assertThat(overview.report().totalCaps()).isEqualByComparingTo("5");
        assertThat(overview.missing()).isEmpty();
    }

    @Test
    @DisplayName("FUNC-50 / UC-21 / FR-22 — отчёт доступен только диспетчеру и только после доставки")
    void accessAndStatusRules() {
        assertThatThrownBy(() -> service.overview(request, TestData.principal(Role.GUARD, UUID.randomUUID())))
                .isInstanceOf(AccessDeniedException.class);
        when(request.getStatus()).thenReturn(RequestStatus.EN_ROUTE);
        assertThatThrownBy(() -> service.overview(request, dispatcher))
                .isInstanceOf(StatusTransitionException.class);
        assertThatThrownBy(() -> service.generate(request, input(false), dispatcher))
                .isInstanceOf(StatusTransitionException.class);
    }

    @Test
    @DisplayName("FUNC-50 / UC-21 / FR-22 — введённые суммы, цены и курсы проверяются; курс крышки игнорируется")
    void inputValidation() {
        assertThatThrownBy(() -> FinanceReportService.validated(new FinanceInput(
                new Money(d("-1"), "CAPS"), null, null, false))).hasMessageContaining("стоимость перевозки");
        assertThatThrownBy(() -> FinanceReportService.validated(new FinanceInput(
                new Money(d("1"), "caps"), null, null, false))).hasMessageContaining("валюту");
        assertThatThrownBy(() -> FinanceReportService.validated(new FinanceInput(
                null, Map.of("GOLD", d("1")), null, false))).hasMessage("Неизвестный вид припасов: GOLD");
        assertThatThrownBy(() -> FinanceReportService.validated(new FinanceInput(
                null, Map.of("WATER", d("-2")), null, false))).hasMessage("Проверьте цену припаса: WATER");
        assertThatThrownBy(() -> FinanceReportService.validated(new FinanceInput(
                null, null, Map.of("NCR", d("0")), false))).hasMessage("Проверьте курс валюты NCR");
        assertThatThrownBy(() -> FinanceReportService.validated(new FinanceInput(
                null, null, Map.of("NCR", d("0.00001")), false))).hasMessage("Проверьте курс валюты NCR");

        var clean = FinanceReportService.validated(new FinanceInput(null, null,
                Map.of("CAPS", d("7"), "NCR", d("0.5")), true));
        assertThat(clean.rates()).containsOnlyKeys("NCR");
        assertThat(clean.supplyPrices()).isEmpty();
        assertThat(clean.replace()).isTrue();
    }
}

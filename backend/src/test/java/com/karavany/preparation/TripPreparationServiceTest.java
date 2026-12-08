package com.karavany.preparation;

import com.karavany.operations.TripOperationsStore;

import com.karavany.audit.RequestAudit;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparation.CargoItem;
import com.karavany.preparation.TripPreparation.CrewMember;
import com.karavany.preparation.TripPreparation.DeliveryInput;
import com.karavany.preparation.TripPreparation.Manifest;
import com.karavany.preparation.TripPreparation.SupplyKind;
import com.karavany.preparation.TripPreparation.SupplyLine;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.service.RequestReadinessGuard;
import com.karavany.request.service.RequestStatusService;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.security.UserPrincipal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TripPreparationServiceTest {

    private static final UUID ORGANIZATION = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID REQUEST = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002");
    private static final UUID ACTOR = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000003");
    private static final UUID EVENT = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000004");

    @Test
    @DisplayName("FUNC-33 / UC-8 / UC-9 / FR-10 — критический риск требует медика и капитана охраны")
    void additionalGuardDoesNotReplaceCaptain() {
        CaravanRequest request = new CaravanRequest(null, "Primm", "Novac", null, "", 0, null);
        request.applyRisk(80, "STALE", null);
        var guard = new RequestReadinessGuard(mock(TripPreparationStore.class), mock(TripOperationsStore.class));
        var crew = List.of(new CrewMember(Role.CARAVAN_MASTER, ACTOR, "Мастер", true, false),
                new CrewMember(Role.GUARD, EVENT, "Охранник", true, true));

        assertEquals(List.of(Role.GUARD, Role.MEDIC), guard.missingRoles(request, crew));
    }

    @Test
    @DisplayName("FUNC-34 / UC-13 — нехватка одной категории отклоняет весь резерв")
    void shortageKeepsExistingReservation() {
        var store = mock(TripPreparationStore.class);
        var audit = mock(RequestAudit.class);
        var service = new TripPreparationService(store, new RequestReadinessGuard(store, mock(TripOperationsStore.class)),
                mock(RequestStatusService.class), audit);
        CaravanRequest request = mock(CaravanRequest.class);
        Organization org = mock(Organization.class);
        when(org.getId()).thenReturn(ORGANIZATION);
        when(request.getOrganization()).thenReturn(org);
        when(request.getId()).thenReturn(REQUEST);
        when(request.getStatus()).thenReturn(RequestStatus.READY);
        when(store.availableStock(ORGANIZATION, REQUEST)).thenReturn(Map.of(SupplyKind.WATER, 10L, SupplyKind.MEDICAL, 1L));
        var actor = new UserPrincipal(ACTOR, "warehouse", "Кладовщик", Role.WAREHOUSE_KEEPER, ORGANIZATION, false);

        assertThrows(StatusTransitionException.class, () -> service.reserve(request,
                List.of(new SupplyLine(SupplyKind.WATER, 5), new SupplyLine(SupplyKind.MEDICAL, 2)), actor));
        verify(store, never()).saveSupplies(any(), anyList());
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("FUNC-35 / UC-14 / FR-15 — несовпадение номера сохраняется как результат проверки пломбы")
    void recordsSealDiscrepancy() {
        var manifest = new Manifest(List.of(new CargoItem("Груз", 1, "шт.", "ящик", "S-01")), "");
        var input = new DeliveryInput(EVENT, "S-02", true, "Получатель", "",
                OffsetDateTime.parse("2287-10-23T12:00:00Z"), 36., -115.);

        var result = TripPreparationService.verifyDelivery(input, ACTOR, manifest);

        assertFalse(result.sealMatches());
    }
}

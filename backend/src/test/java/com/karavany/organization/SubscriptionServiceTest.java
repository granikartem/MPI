package com.karavany.organization;

import com.karavany.testsupport.TestAudit;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.domain.SubscriptionStatus;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.organization.service.SubscriptionService;
import com.karavany.organization.service.SubscriptionService.SubscriptionCommand;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.UserPrincipal;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-44 / UC-34 / FR-25: подписки организаций. */
class SubscriptionServiceTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    private OrganizationRepository organizations;
    private AuditEventRepository audit;
    private SubscriptionService service;
    private Organization org;
    private UserPrincipal superuser;

    @BeforeEach
    void setUp() {
        organizations = mock(OrganizationRepository.class);
        audit = mock(AuditEventRepository.class);
        service = new SubscriptionService(organizations, TestAudit.log(audit));
        org = TestData.organization(ORG_ID, "Crimson Caravan");
        superuser = TestData.principal(Role.SUPERUSER, null);
        when(organizations.findById(ORG_ID)).thenReturn(Optional.of(org));
    }

    private Organization apply(String action, String tier, LocalDate end) {
        return service.apply(superuser, ORG_ID, new SubscriptionCommand(action, tier, end), TODAY);
    }

    private AuditEvent lastAudit() {
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).save(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — продление ставит срок и пишет в аудит прежний и новый срок")
    void renewSetsPeriodEnd() {
        apply("renew", null, TODAY.plusMonths(1));

        assertThat(org.getSubscriptionPeriodEnd()).isEqualTo(TODAY.plusMonths(1));
        assertThat(org.getSubscriptionStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        AuditEvent event = lastAudit();
        assertThat(event.getType()).isEqualTo("SUBSCRIPTION_RENEW");
        assertThat(event.getDetails()).containsEntry("periodEndFrom", null)
                .containsEntry("periodEndTo", TODAY.plusMonths(1).toString());
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — срок продления должен быть позже текущего и не в прошлом")
    void renewValidatesPeriod() {
        apply("RENEW", null, TODAY.plusDays(10));

        assertThatThrownBy(() -> apply("RENEW", null, TODAY.plusDays(10)))
                .hasMessageContaining("позже текущего");
        assertThatThrownBy(() -> apply("RENEW", null, TODAY.minusDays(1)))
                .hasMessage("Срок подписки не может быть в прошлом");
        assertThatThrownBy(() -> apply("RENEW", null, null))
                .hasMessage("Укажите срок действия подписки");
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — блокировка закрывает доступ, данные и срок сохраняются")
    void blockClosesAccess() {
        org.applySubscription(SubscriptionStatus.ACTIVE, TODAY.plusDays(5));

        apply("BLOCK", null, null);

        assertThat(org.subscriptionStatusOn(TODAY)).isEqualTo(SubscriptionStatus.BLOCKED);
        assertThat(org.getSubscriptionPeriodEnd()).isEqualTo(TODAY.plusDays(5));
        assertThatThrownBy(() -> apply("BLOCK", null, null)).hasMessage("Подписка уже заблокирована");
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — заблокированную подписку нельзя продлить, её активируют заново")
    void blockedSubscriptionIsActivatedNotRenewed() {
        org.applySubscription(SubscriptionStatus.BLOCKED, null);

        assertThatThrownBy(() -> apply("RENEW", null, TODAY.plusDays(30)))
                .hasMessageContaining("сначала активируйте");

        apply("ACTIVATE", "PRO", TODAY.plusDays(30));

        assertThat(org.subscriptionStatusOn(TODAY)).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(org.getSubscriptionTier()).isEqualTo("PRO");
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — активация без смены уровня; уже активную подписку активировать нельзя")
    void activateKeepsTierWhenNotGiven() {
        org.applySubscription(SubscriptionStatus.EXPIRED, TODAY.minusDays(1));

        apply("ACTIVATE", " ", TODAY.plusDays(30));

        assertThat(org.getSubscriptionTier()).isEqualTo("STANDARD");
        assertThatThrownBy(() -> apply("ACTIVATE", null, TODAY.plusDays(60)))
                .hasMessageContaining("уже активна");
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — истёкшую подписку можно продлить")
    void expiredSubscriptionCanBeRenewed() {
        org.applySubscription(SubscriptionStatus.ACTIVE, TODAY.minusDays(3));
        assertThat(org.subscriptionStatusOn(TODAY)).isEqualTo(SubscriptionStatus.EXPIRED);

        apply("RENEW", null, TODAY.plusDays(30));

        assertThat(org.subscriptionStatusOn(TODAY)).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — уровень меняется; неизвестный и прежний уровни отклоняются")
    void changesTier() {
        apply("CHANGE_TIER", "pro", null);

        assertThat(org.getSubscriptionTier()).isEqualTo("PRO");
        assertThatThrownBy(() -> apply("CHANGE_TIER", "PRO", null)).hasMessageContaining("уже выбран");
        assertThatThrownBy(() -> apply("CHANGE_TIER", "GOLD", null)).hasMessageContaining("Неизвестный уровень");
        assertThatThrownBy(() -> apply("CHANGE_TIER", null, null)).hasMessage("Уровень подписки обязателен");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "DELETE"})
    @DisplayName("FUNC-44 / UC-34 / FR-25 — альт. 5а: пустое или неизвестное действие отклоняется")
    void unknownActionIsRejected(String action) {
        assertThatThrownBy(() -> apply(action, null, null)).isInstanceOf(IllegalArgumentException.class);
        verify(audit, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — неизвестная организация даёт 404, не суперпользователь — отказ")
    void unknownOrganizationAndForeignActor() {
        assertThatThrownBy(() -> service.apply(superuser, UUID.randomUUID(),
                new SubscriptionCommand("BLOCK", null, null), TODAY))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.apply(TestData.principal(Role.DISPATCHER, ORG_ID), ORG_ID,
                new SubscriptionCommand("BLOCK", null, null)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — публичное действие суперпользователя пишет аудит с его ролью")
    void publicApplyUsesTodayAndAudits() {
        service.apply(superuser, ORG_ID, new SubscriptionCommand("RENEW", null, LocalDate.now().plusDays(30)));

        assertThat(lastAudit().getActor()).isEqualTo("SUPERUSER");
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — альт. 1б: подписки с вышедшим сроком истекают, событие пишется от имени системы")
    void expiryJobMarksDueSubscriptions() {
        Organization due = TestData.organization(UUID.randomUUID(), "Late Payer");
        due.applySubscription(SubscriptionStatus.ACTIVE, TODAY.minusDays(1));
        when(organizations.findAllBySubscriptionStatusAndSubscriptionPeriodEndBefore("ACTIVE", TODAY))
                .thenReturn(List.of(due));

        int expired = service.expireDue(TODAY);

        assertThat(expired).isEqualTo(1);
        assertThat(due.getSubscriptionStatus()).isEqualTo(SubscriptionStatus.EXPIRED);
        AuditEvent event = lastAudit();
        assertThat(event.getType()).isEqualTo("SUBSCRIPTION_EXPIRED");
        assertThat(event.getActor()).isEqualTo("SYSTEM");
    }

    @Test
    @DisplayName("FUNC-44 / UC-34 / FR-25 — плановая задача без просроченных подписок ничего не меняет")
    void expiryJobWithoutDueSubscriptions() {
        when(organizations.findAllBySubscriptionStatusAndSubscriptionPeriodEndBefore(any(), any()))
                .thenReturn(List.of());

        assertThat(service.expireDue()).isZero();
        verify(audit, never()).save(any());
    }
}

package com.karavany.security;

import com.karavany.testsupport.TestAudit;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Role;
import com.karavany.organization.repository.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-25…FUNC-28 / UC-25 / FR-26, FR-27, FR-30: аутентификация пользователя. */
class AuthServiceTest {

    private AppUserRepository userRepository;
    private AuditEventRepository auditEventRepository;
    private PasswordHasher passwordHasher;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        userRepository = mock(AppUserRepository.class);
        auditEventRepository = mock(AuditEventRepository.class);
        passwordHasher = new PasswordHasher();
        authService = new AuthService(userRepository, passwordHasher, TestAudit.log(auditEventRepository));
    }

    private AppUser dispatcher(String rawPassword) {
        return new AppUser(null, "Кассандра Мор", "cassandra",
                passwordHasher.hash(rawPassword), Role.DISPATCHER.name(), "radio:17");
    }

    @Test
    @DisplayName("FUNC-25 / UC-25 / FR-26 — верные логин и пароль дают контекст пользователя")
    void loginSucceeds() {
        AppUser user = dispatcher("caravan-42");
        when(userRepository.findByLoginIgnoreCase("cassandra")).thenReturn(Optional.of(user));

        UserPrincipal principal = authService.login("cassandra", "caravan-42");

        assertThat(principal.login()).isEqualTo("cassandra");
        assertThat(principal.role()).isEqualTo(Role.DISPATCHER);
        assertThat(user.getLastLoginAt()).isNotNull();
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("FUNC-25 / UC-25 / FR-26 — логин нечувствителен к регистру и внешним пробелам")
    void loginIsNormalized() {
        AppUser user = dispatcher("caravan-42");
        when(userRepository.findByLoginIgnoreCase("Cassandra")).thenReturn(Optional.of(user));

        assertThat(authService.login("  Cassandra  ", "caravan-42").login()).isEqualTo("cassandra");
    }

    @Test
    @DisplayName("FUNC-26 / UC-25 / FR-26 — альт. поток 3а: неверный пароль отклоняется и попадает в аудит")
    void wrongPasswordIsRejected() {
        when(userRepository.findByLoginIgnoreCase("cassandra"))
                .thenReturn(Optional.of(dispatcher("caravan-42")));

        assertThatThrownBy(() -> authService.login("cassandra", "caravan-43"))
                .isInstanceOf(UnauthenticatedException.class)
                .hasMessage("Неверный логин или пароль");

        verify(auditEventRepository).save(any(AuditEvent.class));
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-26 / UC-25 / FR-26 — неизвестный логин неотличим от неверного пароля")
    void unknownLoginIsIndistinguishable() {
        when(userRepository.findByLoginIgnoreCase(anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login("ghost", "caravan-42"))
                .isInstanceOf(UnauthenticatedException.class)
                .hasMessage("Неверный логин или пароль");

        verify(auditEventRepository).save(any(AuditEvent.class));
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-27 / UC-25 / FR-30 — альт. поток 3б: деактивированная учётная запись не входит")
    void inactiveAccountIsRejected() {
        AppUser user = dispatcher("caravan-42");
        user.deactivate();
        when(userRepository.findByLoginIgnoreCase("cassandra")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> authService.login("cassandra", "caravan-42"))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Учётная запись деактивирована");

        verify(userRepository, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    @DisplayName("FUNC-26 / UC-25 / FR-26 — пустой логин не доходит до репозитория")
    void blankLoginIsRejectedEarly(String login) {
        assertThatThrownBy(() -> authService.login(login, "caravan-42"))
                .isInstanceOf(UnauthenticatedException.class);

        verify(userRepository, never()).findByLoginIgnoreCase(anyString());
    }

    @Test
    @DisplayName("FUNC-26 / UC-25 / FR-26 — пустой пароль не доходит до репозитория")
    void blankPasswordIsRejectedEarly() {
        assertThatThrownBy(() -> authService.login("cassandra", ""))
                .isInstanceOf(UnauthenticatedException.class);

        verify(userRepository, never()).findByLoginIgnoreCase(anyString());
    }

    @Test
    @DisplayName("FUNC-28 / UC-25 / FR-27 — саморегистрации нет: сервис умеет только вход и выход")
    void noSelfRegistration() {
        assertThat(AuthService.class.getDeclaredMethods())
                .filteredOn(method -> java.lang.reflect.Modifier.isPublic(method.getModifiers()))
                .extracting(java.lang.reflect.Method::getName)
                .containsExactlyInAnyOrder("login", "logout");
    }
}

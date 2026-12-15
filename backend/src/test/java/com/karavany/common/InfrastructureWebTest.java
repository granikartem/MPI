package com.karavany.common;

import com.karavany.audit.AuditRetentionIndex;
import com.karavany.common.health.HealthController;
import com.karavany.common.health.MongoIndexes;
import com.karavany.organization.domain.Role;
import com.karavany.route.domain.Checkpoint;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import com.karavany.route.repository.CheckpointRepository;
import com.karavany.route.repository.RouteRepository;
import com.karavany.route.web.CheckpointController;
import com.karavany.route.web.RouteController;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.AuthController;
import com.karavany.security.AuthService;
import com.karavany.security.SecurityExceptionHandler;
import com.karavany.security.SessionGuard;
import com.karavany.security.SessionInterceptor;
import com.karavany.security.SessionUser;
import com.karavany.security.UnauthenticatedException;
import com.karavany.security.UserPrincipal;
import com.karavany.security.WebConfig;
import com.karavany.testsupport.TestAudit;
import com.karavany.testsupport.TestData;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-58 / UC-25 / FR-24, FR-26: вход, выход, здоровье сервиса, справочники и единый формат ошибок доступа. */
class InfrastructureWebTest {

    private static final UUID ORG_ID = UUID.randomUUID();

    @Test
    @DisplayName("FUNC-58 / UC-25 / FR-26 — вход создаёт новую сессию, /me обновляет контекст, выход гасит сессию")
    void authLifecycle() {
        AuthService authService = mock(AuthService.class);
        SessionGuard guard = mock(SessionGuard.class);
        AuthController controller = new AuthController(authService, guard);
        UserPrincipal principal = TestData.principal(Role.DISPATCHER, ORG_ID);
        when(authService.login("disp", "secret")).thenReturn(principal);

        MockHttpServletRequest request = new MockHttpServletRequest();
        var oldSession = request.getSession();
        AuthController.CurrentUserResponse login =
                controller.login(new AuthController.LoginRequest("disp", "secret"), request);

        assertThat(login.role()).isEqualTo("DISPATCHER");
        assertThat(login.roleLabel()).isEqualTo("Диспетчер");
        assertThat(login.organizationId()).isEqualTo(ORG_ID);
        assertThat(SessionUser.find(request)).isEqualTo(principal);
        assertThat(((org.springframework.mock.web.MockHttpSession) oldSession).isInvalid()).isTrue();

        UserPrincipal fresh = new UserPrincipal(principal.userId(), principal.login(), "Новое имя",
                Role.DISPATCHER, ORG_ID, true);
        when(guard.revalidate(principal)).thenReturn(fresh);
        AuthController.CurrentUserResponse me = controller.me(request);
        assertThat(me.fullName()).isEqualTo("Новое имя");
        assertThat(me.mustChangePassword()).isTrue();
        assertThat(SessionUser.find(request)).isEqualTo(fresh);

        assertThat(controller.logout(request).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(authService).logout(fresh);
        assertThat(SessionUser.find(request)).isNull();
    }

    @Test
    @DisplayName("FUNC-58 / UC-25 / FR-26 — вход без прежней сессии, выход и /me без сессии")
    void authWithoutSession() {
        AuthService authService = mock(AuthService.class);
        AuthController controller = new AuthController(authService, mock(SessionGuard.class));
        UserPrincipal principal = TestData.principal(Role.SUPERUSER, null);
        when(authService.login(anyString(), anyString())).thenReturn(principal);

        MockHttpServletRequest fresh = new MockHttpServletRequest();
        assertThat(controller.login(new AuthController.LoginRequest("a", "b"), fresh).organizationId()).isNull();

        MockHttpServletRequest anonymous = new MockHttpServletRequest();
        assertThat(controller.logout(anonymous).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(authService).logout(null);
        assertThatThrownBy(() -> controller.me(new MockHttpServletRequest()))
                .isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    @DisplayName("FUNC-58 / UC-25 / FR-26 — ошибки доступа: 401 для неаутентифицированных, 403 для запрещённых")
    void securityExceptionHandler() {
        SecurityExceptionHandler handler = new SecurityExceptionHandler();

        var unauthorized = handler.handleUnauthenticated(new UnauthenticatedException("нужен вход"));
        var forbidden = handler.handleAccessDenied(new AccessDeniedException("нельзя"));

        assertThat(unauthorized.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(unauthorized.getBody().code()).isEqualTo("UNAUTHENTICATED");
        assertThat(unauthorized.getBody().message()).isEqualTo("нужен вход");
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forbidden.getBody().code()).isEqualTo("ACCESS_DENIED");
    }

    @Test
    @DisplayName("FUNC-58 / UC-25 / FR-26 — перехватчик сессии подключается ко всему API, кроме входа и health")
    void webConfigRegistersInterceptor() {
        SessionInterceptor interceptor = mock(SessionInterceptor.class);
        InterceptorRegistry registry = mock(InterceptorRegistry.class);
        var registration = mock(org.springframework.web.servlet.config.annotation.InterceptorRegistration.class);
        when(registry.addInterceptor(interceptor)).thenReturn(registration);
        when(registration.addPathPatterns(anyString())).thenReturn(registration);

        new WebConfig(interceptor).addInterceptors(registry);

        verify(registration).addPathPatterns("/api/**");
        verify(registration).excludePathPatterns("/api/auth/**", "/api/health/**", "/api/health");
    }

    @Test
    @DisplayName("FUNC-58 / UC-25 — health: «ok» при доступных PostgreSQL и MongoDB, «degraded» при отказе любой")
    void healthReportsDependencies() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        HealthController controller = new HealthController(jdbc, mongo, TestAudit.writes(), ensuredIndex(),
                ensuredQueryIndexes());

        Map<String, Object> ok = controller.health();
        assertThat(ok).containsEntry("service", "karavany").containsEntry("postgres", "up")
                .containsEntry("mongo", "up").containsEntry("status", "ok");

        doThrow(new IllegalStateException("db")).when(jdbc).queryForObject("SELECT 1", Integer.class);
        Map<String, Object> pgDown = controller.health();
        assertThat(pgDown).containsEntry("postgres", "down").containsEntry("mongo", "up")
                .containsEntry("status", "degraded");

        JdbcTemplate healthyJdbc = mock(JdbcTemplate.class);
        MongoTemplate brokenMongo = mock(MongoTemplate.class);
        when(brokenMongo.executeCommand(any(Document.class))).thenThrow(new IllegalStateException("mongo"));
        Map<String, Object> mongoDown = new HealthController(healthyJdbc, brokenMongo, TestAudit.writes(),
                ensuredIndex(), ensuredQueryIndexes()).health();
        assertThat(mongoDown).containsEntry("postgres", "up").containsEntry("mongo", "down")
                .containsEntry("status", "degraded");
    }

    private static MongoIndexes ensuredQueryIndexes() {
        MongoIndexes indexes = mock(MongoIndexes.class);
        when(indexes.isEnsured()).thenReturn(true);
        return indexes;
    }

    private static AuditRetentionIndex ensuredIndex() {
        AuditRetentionIndex index = mock(AuditRetentionIndex.class);
        when(index.isEnsured()).thenReturn(true);
        when(index.retentionDays()).thenReturn(180);
        return index;
    }

    @Test
    @DisplayName("FUNC-58 / UC-5 — справочники: контрольные точки и шаблоны маршрутов с участками")
    void referenceData() {
        Checkpoint primm = mock(Checkpoint.class);
        Checkpoint novac = mock(Checkpoint.class);
        when(primm.getCode()).thenReturn("PRIMM");
        when(primm.getName()).thenReturn("Primm");
        when(novac.getCode()).thenReturn("NOVAC");
        when(novac.getName()).thenReturn("Novac");
        CheckpointRepository checkpoints = mock(CheckpointRepository.class);
        when(checkpoints.findAll()).thenReturn(List.of(primm, novac));
        Route template = new Route("RT-1", "Primm → Novac", true);
        ReflectionTestUtils.setField(template, "id", UUID.randomUUID());
        template.getSegments().add(new RouteSegment(template, 1, primm, novac, 21.5));
        RouteRepository routes = mock(RouteRepository.class);
        when(routes.findByTemplateTrue()).thenReturn(List.of(template));

        assertThat(new CheckpointController(checkpoints).list())
                .extracting(CheckpointController.CheckpointResponse::code).containsExactly("PRIMM", "NOVAC");
        List<RouteController.RouteOption> options = new RouteController(routes).templates();
        assertThat(options).singleElement().satisfies(option -> {
            assertThat(option.code()).isEqualTo("RT-1");
            assertThat(option.segments()).singleElement().satisfies(segment -> {
                assertThat(segment.fromName()).isEqualTo("Primm");
                assertThat(segment.toCode()).isEqualTo("NOVAC");
                assertThat(segment.distanceKm()).isEqualTo(21.5);
            });
        });
    }
}

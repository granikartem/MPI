package com.karavany.testsupport;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Общая тестовая инфраструктура одного прогона JVM: PostgreSQL 16 и MongoDB 7 в Testcontainers
 * и WireMock со стабами {@code mock-integrations/mappings} для Wasteland Intel и NCR.
 * <p>
 * Поднимается один раз при первом обращении к классу и переиспользуется всеми базами тестов
 * (интеграционные TestPlan 5.2.8, UI 5.2.4, конфигурационные 5.2.11), поэтому общий прогон
 * не запускает второй набор контейнеров. Контейнеры останавливает Ryuk по завершении JVM.
 */
public final class SharedContainers {

    public static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(DockerImageName.parse("postgres:16"))
            .withDatabaseName("karavany").withUsername("karavany").withPassword("karavany");
    public static final MongoDBContainer MONGO = new MongoDBContainer(DockerImageName.parse("mongo:7"));
    /** Одна заглушка для обеих внешних систем; сценарии переопределяются в тесте и сбрасываются перед каждым. */
    public static final WireMockServer EXTERNAL = new WireMockServer(WireMockConfiguration.options()
            .dynamicPort().usingFilesUnderDirectory("../mock-integrations").globalTemplating(true));

    static {
        POSTGRES.start();
        MONGO.start();
        EXTERNAL.start();
    }

    private SharedContainers() {
    }

    /** Свойства Spring, направляющие приложение на общие контейнеры и заглушку. */
    public static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.mongodb.uri", () -> MONGO.getReplicaSetUrl("karavany"));
        registry.add("intel.base-url", EXTERNAL::baseUrl);
        registry.add("ncr.base-url", EXTERNAL::baseUrl);
    }
}

package com.karavany.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Фронтенд для UI-тестов: dev-сервер Vite ({@code frontend/node_modules/vite/bin/vite.js}) на свободном
 * порту 127.0.0.1, проксирующий {@code /api} на backend тестового контекста ({@code VITE_API_PROXY}).
 * <p>
 * Node берётся из PATH либо из {@code -Dui.node=<путь к node>}. Если {@code node_modules} нет — выполните
 * {@code npm ci} в каталоге {@code frontend}. Вывод Vite пишется в {@code build/ui-evidence/vite-<порт>.log}.
 */
public final class FrontendServer implements AutoCloseable {

    /** Каталог фронтенда относительно рабочего каталога Gradle-теста ({@code backend}). */
    public static final Path FRONTEND_DIR = Path.of("..", "frontend").toAbsolutePath().normalize();
    private static final Duration START_TIMEOUT = Duration.ofSeconds(90);

    private final Process process;
    private final int port;
    private final int backendPort;
    private final Path log;

    private FrontendServer(Process process, int port, int backendPort, Path log) {
        this.process = process;
        this.port = port;
        this.backendPort = backendPort;
        this.log = log;
    }

    /** Запускает Vite и ждёт, пока он начнёт отдавать оболочку приложения. */
    public static FrontendServer start(int backendPort, Path logDir) {
        Path vite = FRONTEND_DIR.resolve("node_modules/vite/bin/vite.js");
        if (!Files.isRegularFile(vite)) {
            throw new IllegalStateException("Не найден " + vite + " — выполните `npm ci` в " + FRONTEND_DIR);
        }
        int port = freePort();
        try {
            Files.createDirectories(logDir);
            Path log = logDir.resolve("vite-" + port + ".log");
            ProcessBuilder builder = new ProcessBuilder(System.getProperty("ui.node", "node"), vite.toString(),
                    "--host", "127.0.0.1", "--port", String.valueOf(port), "--strictPort")
                    .directory(FRONTEND_DIR.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(log.toFile());
            builder.environment().put("VITE_API_PROXY", "http://127.0.0.1:" + backendPort);
            builder.environment().put("BROWSER", "none");
            FrontendServer server = new FrontendServer(builder.start(), port, backendPort, log);
            Runtime.getRuntime().addShutdownHook(new Thread(server::close, "frontend-server-stop-" + port));
            server.awaitReady();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException("Не удалось запустить Vite", e);
        }
    }

    /** Адрес оболочки приложения: {@code http://127.0.0.1:<порт>}. */
    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    public int port() {
        return port;
    }

    /** Порт backend, на который проксируется {@code /api}. */
    public int backendPort() {
        return backendPort;
    }

    public boolean alive() {
        return process.isAlive();
    }

    private void awaitReady() {
        // Только HTTP/1.1: заголовок Upgrade: h2c уходит в обработчик WebSocket HMR Vite и запрос повисает.
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2)).build();
        Instant deadline = Instant.now().plus(START_TIMEOUT);
        // Оболочка и точка входа: Vite компилирует модули по запросу, прогрев убирает задержку первого открытия.
        List<String> warmUp = List.of("/", "/src/main.tsx", "/src/App.tsx");
        int warmed = 0;
        while (Instant.now().isBefore(deadline)) {
            if (!process.isAlive()) {
                throw new IllegalStateException("Vite завершился с кодом " + process.exitValue() + ":\n" + logTail());
            }
            try {
                HttpResponse<Void> response = client.send(HttpRequest.newBuilder(URI.create(baseUrl() + warmUp.get(warmed)))
                        .timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.discarding());
                if (response.statusCode() == 200 && ++warmed == warmUp.size()) {
                    return;
                }
            } catch (IOException e) {
                // ещё не слушает порт
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Ожидание Vite прервано", e);
            }
            pause();
        }
        close();
        throw new IllegalStateException("Vite не ответил за " + START_TIMEOUT.toSeconds() + " с:\n" + logTail());
    }

    private static void pause() {
        try {
            TimeUnit.MILLISECONDS.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Последние строки журнала Vite для сообщения об ошибке. */
    public String logTail() {
        try {
            List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 40), lines.size()));
        } catch (IOException e) {
            return "(журнал " + log + " недоступен: " + e.getMessage() + ")";
        }
    }

    /** Гасит Vite вместе с дочерними процессами (esbuild). */
    @Override
    public void close() {
        if (!process.isAlive()) {
            return;
        }
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException("Нет свободного порта для Vite", e);
        }
    }
}

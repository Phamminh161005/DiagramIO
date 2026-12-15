package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.DiagramioApplication;
import com.diagramio.TestDatabase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;

/**
 * Thứ tự sự kiện cộng tác giữa hai instance (B8, phát hiện ở phiên đo {@code b8}).
 *
 * <p>Một instance giao thẳng sự kiện của chính nó, còn sự kiện của instance kia đi vòng qua Redis. Khi hai PATCH nối
 * tiếp nhau rơi vào hai instance, phiên ở instance ghi sau có thể nhận {@code v + 1} trước {@code v}. Phiên đo
 * {@code b8} (3 instance trên 3 CPU) thấy 0,01% lần giao như vậy; trên máy dev đường Redis nhanh hơn một PATCH nên
 * hiện tượng không tự xảy ra. Ở đây instance A nối Redis qua một proxy trễ 20 ms mỗi chiều, nên sự kiện của A luôn tới
 * B muộn hơn PATCH kế tiếp ở B: không có bước sắp thứ tự ({@code EventSequencer}) thì test này hỏng (kiểm bằng
 * {@code ./mvnw test -Dtest=CollaborationOrderingE2eTest -Ddiagramio.test.reorder-wait=0ms}).
 */
class CollaborationOrderingE2eTest {

    private static final String API = "/api/v1";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10)).build();
    /** Đủ dài để test không phụ thuộc tốc độ máy CI; chỉ tốn thời gian khi một version thật sự mất. */
    static final String REORDER_WAIT = System.getProperty("diagramio.test.reorder-wait", "5s");

    static final GenericContainer<?> redis = new GenericContainer<>(TestDatabase.REDIS_IMAGE).withExposedPorts(6379);

    private static DelayingTcpProxy slowRedis;
    private static ConfigurableApplicationContext a;
    private static ConfigurableApplicationContext b;
    private static int portA;
    private static int portB;

    @BeforeAll
    static void startTwoInstances() throws Exception {
        redis.start();
        slowRedis = new DelayingTcpProxy(redis.getHost(), redis.getMappedPort(6379), Duration.ofMillis(20));
        a = instance("127.0.0.1", slowRedis.port());
        b = instance(redis.getHost(), redis.getMappedPort(6379));
        portA = port(a);
        portB = port(b);
    }

    @AfterAll
    static void stopInstances() {
        if (a != null) {
            a.close();
        }
        if (b != null) {
            b.close();
        }
        if (slowRedis != null) {
            slowRedis.close();
        }
        redis.stop();
    }

    private static ConfigurableApplicationContext instance(String redisHost, int redisPort) {
        var postgres = E2eTestBase.postgres;   // container dùng chung của bộ E2E
        return new SpringApplicationBuilder(DiagramioApplication.class).run(
                "--server.port=0",
                "--management.server.port=0",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.data.redis.host=" + redisHost,
                "--spring.data.redis.port=" + redisPort,
                "--diagramio.cache.mode=two-level",
                "--diagramio.collab.reorder-wait=" + REORDER_WAIT,
                // Mọi request đến từ 127.0.0.1, giới hạn trên Redis chung cho hai instance (B5): đặt cao như khi đo
                "--diagramio.rate-limit.credentials-per-ip.capacity=1000000");
    }

    private static int port(ConfigurableApplicationContext context) {
        return ((ServletWebServerApplicationContext) context).getWebServer().getPort();
    }

    @Test
    void concurrentEditsOnBothInstancesReachEverySessionInVersionOrder() throws Exception {
        String token = login();
        String id = createDiagram(token);
        Map<String, String> auth = Map.of("Authorization", "Bearer " + token);
        double heldBefore = held(a) + held(b);
        try (StompTestClient onA = StompTestClient.connected(portA, auth);
             StompTestClient onB = StompTestClient.connected(portB, auth)) {
            onA.follow(id);
            onB.follow(id);
            // Lần sửa đầu: cả hai instance biết version đang giao của sơ đồ trước khi các lần ghi đồng thời bắt đầu
            assertThat(patch(portA, token, id, "start").statusCode()).isEqualTo(200);
            for (StompTestClient session : List.of(onA, onB)) {
                assertThat(session.nextEvent().path("version").asInt()).isEqualTo(2);
            }

            int writers = 4;
            int editsEach = 20;
            ExecutorService pool = Executors.newFixedThreadPool(writers);
            try {
                List<Future<?>> running = new ArrayList<>();
                for (int w = 0; w < writers; w++) {
                    int writer = w;
                    int port = w % 2 == 0 ? portA : portB;
                    running.add(pool.submit(() -> {
                        for (int i = 0; i < editsEach; i++) {
                            HttpResponse<String> response = patch(port, token, id, "w" + writer + "-" + i);
                            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
                        }
                    }));
                }
                for (Future<?> writer : running) {
                    writer.get(60, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            int last = 2 + writers * editsEach;
            List<Integer> expected = new ArrayList<>();
            for (int v = 3; v <= last; v++) {
                expected.add(v);
            }
            for (StompTestClient session : List.of(onA, onB)) {
                List<Integer> versions = new ArrayList<>();
                for (int v = 3; v <= last; v++) {
                    versions.add(session.nextEvent().path("version").asInt());
                }
                assertThat(versions).containsExactlyElementsOf(expected);
            }
        }
        // Hoàn cảnh của phiên b8 đã thật sự xảy ra: có sự kiện tới sớm và phải chờ version trước nó
        assertThat(held(a) + held(b) - heldBefore).isPositive();
        assertThat(count(a, "missed") + count(b, "missed")).isZero();
    }

    private static double held(ConfigurableApplicationContext context) {
        return count(context, "held");
    }

    private static double count(ConfigurableApplicationContext context, String result) {
        Counter counter = context.getBean(MeterRegistry.class).find("diagramio.collab.events")
                .tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    // ------------------------------------------------------------------ HTTP helpers

    /** Thêm một node; {@code baseVersion} 1 (cũ) vẫn được áp, nên mọi lần ghi đều thành công, không 409. */
    private static HttpResponse<String> patch(int port, String token, String id, String nodeId) {
        ObjectNode body = obj("baseVersion", 1);
        body.set("ops", JSON.createArrayNode().add(obj("op", "node.add", "node", obj("id", nodeId))));
        return send(port, "PATCH", "/diagrams/" + id + "/content", token, body);
    }

    private static String login() {
        String user = "u" + UUID.randomUUID().toString().substring(0, 12).replace("-", "");
        String email = user + "@ordering.test";
        HttpResponse<String> registered = send(portA, "POST", "/auth/register", null,
                obj("username", user, "email", email, "password", "Passw0rd!123"));
        assertThat(registered.statusCode()).as(registered.body()).isEqualTo(201);
        HttpResponse<String> login = send(portB, "POST", "/auth/login", null,
                obj("email", email, "password", "Passw0rd!123"));
        assertThat(login.statusCode()).as(login.body()).isEqualTo(200);
        return json(login).path("accessToken").asText();
    }

    private static String createDiagram(String token) {
        HttpResponse<String> created = send(portA, "POST", "/diagrams", token,
                obj("title", "Ordering", "diagramType", "UML"));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return json(created).path("id").asText();
    }

    private static HttpResponse<String> send(int port, String method, String path, String token, JsonNode body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + API + path))
                .timeout(Duration.ofSeconds(30)).header("Accept", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body.toString()));
        try {
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new RuntimeException(method + " " + path + " failed", e);
        }
    }

    private static ObjectNode obj(Object... kv) {
        ObjectNode node = JSON.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            node.set((String) kv[i], JSON.valueToTree(kv[i + 1]));
        }
        return node;
    }

    private static JsonNode json(HttpResponse<String> response) {
        try {
            return JSON.readTree(response.body());
        } catch (Exception e) {
            throw new AssertionError("not JSON (status " + response.statusCode() + "): " + response.body(), e);
        }
    }
}

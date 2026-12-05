package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.DiagramioApplication;
import com.diagramio.infrastructure.export.ExportWorker;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Worker ở tiến trình riêng (B6, ADR-0008): cùng file jar, profile {@code worker}, không có web server. API của test
 * (context E2E dùng chung, không có worker nào) chỉ xếp job vào hàng đợi; worker này lấy việc qua PostgreSQL và vẽ.
 * Kiểm tra cả việc profile {@code worker} khởi động được khi không có môi trường web (bảo mật, filter, OpenAPI chỉ tạo
 * khi có web server).
 */
class ExportWorkerProcessE2eTest extends E2eTestBase {

    private static ConfigurableApplicationContext worker;

    @BeforeAll
    static void startWorker() {
        worker = new SpringApplicationBuilder(DiagramioApplication.class).profiles("worker").run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--diagramio.export.worker.poll-interval=200ms",
                // Cổng quản trị của test chạy song song không đụng nhau
                "--management.server.port=0");
    }

    @AfterAll
    static void stopWorker() {
        if (worker != null) {
            worker.close();
        }
    }

    @Test
    void workerProfileRunsWithoutAWebServer() {
        assertThat(worker).isNotInstanceOf(WebServerApplicationContext.class);
        assertThat(worker.getBean(ExportWorker.class).isRunning()).isTrue();
        assertThat(worker.getBeanNamesForType(org.springframework.security.web.SecurityFilterChain.class)).isEmpty();
    }

    @Test
    void jobQueuedByTheApiIsRenderedByTheWorkerProcess() throws Exception {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, dataWith("warehouse"));

        Res accepted = post(API + "/diagrams/" + id + "/exports").as(owner).json(obj("format", "svg")).send();
        assertStatus(accepted, 202);

        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        JsonNode status;
        do {
            Thread.sleep(100);
            status = get(accepted.header("Location")).as(owner).send().json();
            assertThat(System.nanoTime()).as("worker finished the job in time").isLessThan(deadline);
        } while (!status.path("status").asText().equals("done"));

        String svg = new String(get(status.path("downloadUrl").asText()).as(owner).sendBytes().body(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(svg).contains("warehouse");
    }
}

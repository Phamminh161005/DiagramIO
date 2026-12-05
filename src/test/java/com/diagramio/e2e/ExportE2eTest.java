package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * Xuất sơ đồ bất đồng bộ qua HTTP (B6, ADR-0008): 202 kèm Location, hỏi trạng thái tới khi xong, tải file. Worker chạy
 * ngay trong context của test (cùng hàng đợi trên PostgreSQL thật); {@code ExportWorkerProcessE2eTest} kiểm tra worker
 * chạy ở tiến trình riêng. Context bị đóng sau lớp này để worker của nó không xử lý job của test khác.
 */
@TestPropertySource(properties = {
        "diagramio.export.worker.enabled=true",
        "diagramio.export.worker.poll-interval=200ms"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ExportE2eTest extends E2eTestBase {

    @Test
    void ownerQueuesAPngExportPollsItAndDownloadsTheFile() throws Exception {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, dataWith("cart"));

        Res accepted = post(API + "/diagrams/" + id + "/exports").as(owner).json(obj("format", "png")).send();

        assertStatus(accepted, 202);
        assertThat(accepted.header("Location")).endsWith("/api/v1/exports/" + accepted.json().path("id").asText());
        assertThat(accepted.header("Retry-After")).isEqualTo("1");
        assertThat(accepted.json().path("status").asText()).isEqualTo("queued");
        assertThat(accepted.json().path("format").asText()).isEqualTo("png");
        assertThat(accepted.json().path("renderedVersion").asInt()).isEqualTo(2);
        assertThat(accepted.json().has("downloadUrl")).isFalse();

        JsonNode done = awaitFinished(owner, accepted.header("Location"));
        assertThat(done.path("status").asText()).isEqualTo("done");
        assertThat(done.path("finishedAt").isTextual()).isTrue();

        HttpResponse<byte[]> file = get(done.path("downloadUrl").asText()).as(owner).sendBytes();
        assertThat(file.statusCode()).isEqualTo(200);
        assertThat(file.headers().firstValue("Content-Type")).hasValue("image/png");
        assertThat(file.headers().firstValue("Content-Disposition")).hasValueSatisfying(disposition ->
                assertThat(disposition).startsWith("attachment").contains("-v2.png"));
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(file.body()));
        assertThat(image).isNotNull();
        assertThat(image.getWidth()).isPositive();
    }

    @Test
    void everyFormatComesOutWithItsContentType() throws Exception {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, dataWith("ledger"));

        assertThat(new String(download(owner, id, "svg", "image/svg+xml"), StandardCharsets.UTF_8))
                .startsWith("<?xml").contains("<svg").contains("ledger");
        assertThat(new String(download(owner, id, "pdf", "application/pdf"), 0, 5, StandardCharsets.US_ASCII))
                .isEqualTo("%PDF-");
        JsonNode json = JSON.readTree(download(owner, id, "json", "application/json"));
        assertThat(json.path("version").asInt()).isEqualTo(2);
        assertThat(json.path("data").path("nodes").get(0).path("id").asText()).isEqualTo("ledger");
    }

    @Test
    void theFileShowsTheDiagramAsItWasWhenTheExportWasRequested() throws Exception {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, dataWith("before"));

        Res accepted = post(API + "/diagrams/" + id + "/exports").as(owner).json(obj("format", "json")).send();
        setData(owner, id, dataWith("after"));

        JsonNode done = awaitFinished(owner, accepted.header("Location"));
        assertThat(done.path("renderedVersion").asInt()).isEqualTo(2);
        JsonNode json = JSON.readTree(get(done.path("downloadUrl").asText()).as(owner).sendBytes().body());
        assertThat(json.path("data").path("nodes").get(0).path("id").asText()).isEqualTo("before");
    }

    @Test
    void linkHoldersExportAndOthersAreTurnedAway() throws Exception {
        Actor owner = registerAndLogin();
        Actor stranger = registerAndLogin();
        String id = createDiagramId(owner);
        String viewToken = shareToken(owner, id, "view");

        Res byLink = post(API + "/diagrams/" + id + "/exports").as(Actor.shareOnly(viewToken))
                .json(obj("format", "svg")).send();
        assertStatus(byLink, 202);
        String location = byLink.header("Location");
        assertThat(awaitFinished(Actor.shareOnly(viewToken), location).path("status").asText()).isEqualTo("done");

        assertError(post(API + "/diagrams/" + id + "/exports").as(stranger).json(obj("format", "svg")).send(), 403);
        assertError(post(API + "/diagrams/" + id + "/exports").json(obj("format", "svg")).send(), 401);
        // Job của sơ đồ người khác cũng không xem được
        assertError(get(location).as(stranger).send(), 403);
        assertError(get(location + "/file").as(stranger).send(), 403);
        assertError(get(location).send(), 401);
    }

    @Test
    void publicDiagramsNeedAnAccountToExport() {
        Actor owner = registerAndLogin();
        Actor reader = registerAndLogin();
        String id = createDiagramId(owner);
        setPublic(owner, id, true);

        assertError(post(API + "/diagrams/" + id + "/exports").json(obj("format", "png")).send(), 401);
        assertStatus(post(API + "/diagrams/" + id + "/exports").as(reader).json(obj("format", "png")).send(), 202);
    }

    @Test
    void revokingTheLinkCutsAccessToItsJobs() throws Exception {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode share = createShare(owner, id, "view");
        Actor link = Actor.shareOnly(share.path("shareToken").asText());
        Res accepted = post(API + "/diagrams/" + id + "/exports").as(link).json(obj("format", "svg")).send();
        awaitFinished(link, accepted.header("Location"));

        assertStatus(delete(API + "/diagrams/" + id + "/shares/" + share.path("id").asText()).as(owner).send(), 204);

        assertError(get(accepted.header("Location")).as(link).send(), 401);
        // Chủ sơ đồ vẫn xem được
        assertStatus(get(accepted.header("Location")).as(owner).send(), 200);
    }

    @Test
    void invalidRequestsAre400AndUnknownThings404() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);

        assertError(post(API + "/diagrams/" + id + "/exports").as(owner).json(obj("format", "gif")).send(), 400);
        assertError(post(API + "/diagrams/" + id + "/exports").as(owner).json(obj()).send(), 400);
        assertError(post(API + "/diagrams/" + java.util.UUID.randomUUID() + "/exports").as(owner)
                .json(obj("format", "png")).send(), 404);
        assertError(get(API + "/exports/" + java.util.UUID.randomUUID()).as(owner).send(), 404);
        // Bản đồng bộ tắt ở chế độ mặc định
        Res sync = get(API + "/diagrams/" + id + "/export?format=png").as(owner).send();
        assertError(sync, 404);
        assertThat(sync.json().path("message").asText()).contains("Synchronous export is turned off");
    }

    @Test
    void deletingTheDiagramDeletesItsJobs() throws Exception {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        Res accepted = post(API + "/diagrams/" + id + "/exports").as(owner).json(obj("format", "svg")).send();
        awaitFinished(owner, accepted.header("Location"));

        assertStatus(delete(API + "/diagrams/" + id).as(owner).send(), 204);

        assertError(get(accepted.header("Location")).as(owner).send(), 404);
    }

    private byte[] download(Actor owner, String id, String format, String contentType) throws Exception {
        Res accepted = post(API + "/diagrams/" + id + "/exports").as(owner).json(obj("format", format)).send();
        assertStatus(accepted, 202);
        JsonNode done = awaitFinished(owner, accepted.header("Location"));
        assertThat(done.path("status").asText()).as(done.toString()).isEqualTo("done");
        HttpResponse<byte[]> file = get(done.path("downloadUrl").asText()).as(owner).sendBytes();
        assertThat(file.statusCode()).isEqualTo(200);
        assertThat(file.headers().firstValue("Content-Type")).hasValue(contentType);
        return file.body();
    }

    /** Hỏi trạng thái tới khi job xong hoặc thất bại (tối đa 20 giây). */
    private JsonNode awaitFinished(Actor actor, String location) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (true) {
            Res status = get(location).as(actor).send();
            assertStatus(status, 200);
            String state = status.json().path("status").asText();
            if (state.equals("done") || state.equals("failed")) {
                assertThat(status.header("Retry-After")).isNull();
                return status.json();
            }
            assertThat(status.header("Retry-After")).isEqualTo("1");
            assertThat(System.nanoTime()).as("export finished in time").isLessThan(deadline);
            Thread.sleep(100);
        }
    }
}

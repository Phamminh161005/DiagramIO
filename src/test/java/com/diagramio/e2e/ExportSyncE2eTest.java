package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.http.HttpResponse;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Bản xuất đồng bộ (B6, {@code diagramio.export.mode=sync}): cách làm trước B6, vẽ ngay trong request, giữ lại để đo
 * so sánh. Cùng luật quyền với bản bất đồng bộ; các endpoint của hàng đợi thì tắt.
 */
@TestPropertySource(properties = "diagramio.export.mode=sync")
class ExportSyncE2eTest extends E2eTestBase {

    @Test
    void exportIsRenderedInTheRequest() throws Exception {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, dataWith("invoice"));

        HttpResponse<byte[]> png = get(API + "/diagrams/" + id + "/export?format=png").as(owner).sendBytes();

        assertThat(png.statusCode()).isEqualTo(200);
        assertThat(png.headers().firstValue("Content-Type")).hasValue("image/png");
        assertThat(png.headers().firstValue("Content-Disposition")).hasValueSatisfying(disposition ->
                assertThat(disposition).startsWith("attachment").contains("-v2.png"));
        assertThat(ImageIO.read(new ByteArrayInputStream(png.body()))).isNotNull();
    }

    @Test
    void sameAccessRulesAsTheAsynchronousExport() {
        Actor owner = registerAndLogin();
        Actor stranger = registerAndLogin();
        String id = createDiagramId(owner);

        assertError(get(API + "/diagrams/" + id + "/export?format=svg").as(stranger).send(), 403);
        assertError(get(API + "/diagrams/" + id + "/export?format=svg").send(), 401);
        assertStatus(get(API + "/diagrams/" + id + "/export?format=svg")
                .as(Actor.shareOnly(shareToken(owner, id, "view"))).send(), 200);
        assertError(get(API + "/diagrams/" + id + "/export?format=bmp").as(owner).send(), 400);
    }

    @Test
    void queueEndpointsAreOff() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);

        Res queued = post(API + "/diagrams/" + id + "/exports").as(owner).json(obj("format", "png")).send();

        assertError(queued, 404);
        assertThat(queued.json().path("message").asText()).contains("Asynchronous export is turned off");
    }
}

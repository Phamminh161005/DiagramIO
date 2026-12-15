package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.collab.DiagramEditor;
import com.diagramio.domain.collab.DiagramOperation;
import com.diagramio.domain.diagram.DiagramData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * B8 (ADR-0010) qua HTTP và WebSocket thật: sửa theo thao tác ({@code PATCH /content}), bắt kịp
 * ({@code GET /ops?since=}), sự kiện qua STOMP, quyền lúc CONNECT, SUBSCRIBE và khi quyền đổi trong lúc phiên đang mở,
 * và hội tụ: nhiều người sửa đồng thời, mọi người theo dõi dựng lại đúng nội dung trong CSDL từ các sự kiện.
 */
class CollaborationE2eTest extends E2eTestBase {

    /** Khung ERROR của STOMP xong thì Spring đóng WebSocket với mã này (PROTOCOL_ERROR). */
    private static final int PROTOCOL_ERROR = 1002;

    // ------------------------------------------------------------------ helpers

    private Res patchOps(Actor actor, String id, Object baseVersion, String ops, String clientId) {
        StringBuilder body = new StringBuilder("{\"baseVersion\":").append(baseVersion).append(",\"ops\":")
                .append(ops);
        if (clientId != null) {
            body.append(",\"clientId\":\"").append(clientId).append('"');
        }
        return patch(API + "/diagrams/" + id + "/content").as(actor).rawJson(body.append('}').toString()).send();
    }

    private Res opsSince(Actor actor, String id, Object since) {
        return get(API + "/diagrams/" + id + "/ops?since=" + since).as(actor).send();
    }

    private int version(Actor owner, String id) {
        return getDiagram(owner, id).path("version").asInt();
    }

    private static Map<String, String> credentials(Actor actor) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (actor.accessToken() != null) {
            headers.put("Authorization", "Bearer " + actor.accessToken());
        }
        if (actor.shareToken() != null) {
            headers.put("X-Share-Token", actor.shareToken());
        }
        return headers;
    }

    private StompTestClient ws(Actor actor) {
        return StompTestClient.connected(port, credentials(actor));
    }

    /** Dữ liệu của sơ đồ sau khi áp lần lượt các lô; mỗi lô phải áp trọn (sự kiện chỉ mang thao tác đã áp). */
    private static JsonNode replay(JsonNode data, List<JsonNode> batches) {
        DiagramData current = DiagramData.of(data.toString());
        for (JsonNode ops : batches) {
            List<DiagramOperation> operations = DiagramOperation.parseAll(ops, Integer.MAX_VALUE);
            DiagramEditor.Result result = DiagramEditor.apply(current, operations);
            assertThat(result.rejected()).as("replaying %s", ops).isEmpty();
            current = result.data();
        }
        return parse(current.json());
    }

    private static void assertError(StompTestClient.Frame frame, int status) {
        assertThat(frame.command()).as("frame %s", frame).isEqualTo("ERROR");
        assertThat(frame.header("status")).as("status of %s", frame).isEqualTo(Integer.toString(status));
        assertThat(frame.header("message")).as("message of %s", frame).isNotBlank();
    }

    // ------------------------------------------------------------------ PATCH /content

    @Test
    void patchAppliesOperationsInOrderAndReturnsTheNewVersion() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);

        Res r = patchOps(owner, id, 1, """
                [{"op":"node.add","node":{"id":"n1","label":"Order","x":10}},
                 {"op":"node.add","node":{"id":"n2","label":"Customer"}},
                 {"op":"edge.add","edge":{"id":"e1","source":"n1","target":"n2"}},
                 {"op":"node.update","id":"n1","set":{"x":320,"color":"red"}},
                 {"op":"node.update","id":"n1","unset":["color"]}]""", "tab-1");

        assertStatus(r, 200);
        assertThat(r.json().path("version").asInt()).isEqualTo(2);
        assertThat(r.json().path("applied")).isEqualTo(parse("[0,1,2,3,4]"));
        assertThat(r.json().path("rejected")).isEqualTo(parse("[]"));
        assertThat(r.header("ETag")).isEqualTo("W/\"2\"");
        JsonNode stored = getDiagram(owner, id);
        assertThat(stored.path("version").asInt()).isEqualTo(2);
        assertThat(stored.path("data")).isEqualTo(parse("""
                {"nodes":[{"id":"n1","label":"Order","x":320},{"id":"n2","label":"Customer"}],
                 "edges":[{"id":"e1","source":"n1","target":"n2"}]}"""));
    }

    @Test
    void operationsThatNoLongerApplyAreRejectedOneByOne() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, parse("""
                {"nodes":[{"id":"a"},{"id":"b"},{"id":"c"}],
                 "edges":[{"id":"ab","source":"a","target":"b"},{"id":"bc","source":"b","target":"c"}]}"""));

        Res r = patchOps(owner, id, 2, """
                [{"op":"node.update","id":"gone","set":{"x":1}},
                 {"op":"node.add","node":{"id":"a"}},
                 {"op":"node.remove","id":"b"},
                 {"op":"edge.update","id":"ab","set":{"label":"x"}},
                 {"op":"edge.add","edge":{"id":"ca","source":"c","target":"a"}}]""", null);

        assertStatus(r, 200);
        assertThat(r.json().path("version").asInt()).isEqualTo(3);
        assertThat(r.json().path("applied")).isEqualTo(parse("[2,4]"));
        JsonNode rejected = r.json().path("rejected");
        assertThat(rejected).hasSize(3);
        assertThat(rejected.get(0).path("index").asInt()).isZero();
        assertThat(rejected.get(0).path("reason").asText()).isEqualTo("node gone does not exist");
        assertThat(rejected.get(1).path("reason").asText()).isEqualTo("node a already exists");
        // Xóa b đã xóa luôn hai edge nối vào nó
        assertThat(rejected.get(2).path("reason").asText()).isEqualTo("edge ab does not exist");
        assertThat(getDiagram(owner, id).path("data")).isEqualTo(parse("""
                {"nodes":[{"id":"a"},{"id":"c"}],"edges":[{"id":"ca","source":"c","target":"a"}]}"""));
    }

    @Test
    void batchWithNothingToApplyWritesNothing() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);

        Res r = patchOps(owner, id, 1, "[{\"op\":\"node.remove\",\"id\":\"nope\"}]", null);

        assertStatus(r, 200);
        assertThat(r.json().path("version").asInt()).isEqualTo(1);
        assertThat(r.json().path("applied")).isEmpty();
        assertThat(r.json().path("rejected")).hasSize(1);
        assertThat(version(owner, id)).isEqualTo(1);
        assertThat(opsSince(owner, id, 1).json().path("batches")).isEmpty();
    }

    @Test
    void olderBaseVersionIsStillAppliedButAFutureOneIs409() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        Actor editor = Actor.shareOnly(shareToken(owner, id, "edit"));

        // Hai người cùng thấy version 1, sửa hai phần tử khác nhau: không ai nhận 409
        assertStatus(patchOps(owner, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"mine\"}}]", null), 200);
        Res late = patchOps(editor, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"theirs\"}}]", null);
        assertStatus(late, 200);
        assertThat(late.json().path("version").asInt()).isEqualTo(3);

        assertError(patchOps(owner, id, 4, "[{\"op\":\"node.remove\",\"id\":\"mine\"}]", null), 409);
        JsonNode stored = getDiagram(owner, id);
        assertThat(stored.path("version").asInt()).isEqualTo(3);
        assertThat(stored.path("data").path("nodes")).hasSize(2);
    }

    @Test
    void malformedRequestsAre400AndWriteNothing() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        String add = "[{\"op\":\"node.add\",\"node\":{\"id\":\"n1\"}}]";

        assertError(patchOps(owner, id, 1, "{\"op\":\"node.add\"}", null), 400);
        assertError(patchOps(owner, id, 1, "[]", null), 400);
        assertError(patchOps(owner, id, 1, "[{\"op\":\"node.rename\",\"id\":\"n1\"}]", null), 400);
        assertError(patchOps(owner, id, 1, "[{\"op\":\"edge.update\",\"id\":\"e1\",\"set\":{\"source\":\"n2\"}}]",
                null), 400);
        assertError(patchOps(owner, id, 0, add, null), 400);
        assertError(patchOps(owner, id, 1, add, "c".repeat(65)), 400);
        assertError(patchOps(owner, id, 1, add, " "), 400);
        assertError(patch(API + "/diagrams/" + id + "/content").as(owner).rawJson("{\"ops\":" + add + "}").send(),
                400);
        assertError(patch(API + "/diagrams/" + id + "/content").as(owner).rawJson("{\"baseVersion\":1,").send(),
                400);
        assertThat(version(owner, id)).isEqualTo(1);
        // Đối chứng: cùng thao tác, request đúng thì được áp
        assertStatus(patchOps(owner, id, 1, add, null), 200);

        Res invalid = patchOps(owner, id, 2,
                "[{\"op\":\"node.add\",\"node\":{\"id\":\"n2\"}},{\"op\":\"node.add\",\"node\":{\"id\":5}}]", null);
        assertError(invalid, 400);
        assertThat(invalid.json().path("message").asText()).startsWith("ops[1]: ");
        JsonNode stored = getDiagram(owner, id);
        assertThat(stored.path("version").asInt()).isEqualTo(2);
        assertThat(stored.path("data").path("nodes")).hasSize(1);
    }

    @Test
    void patchThatWouldGrowTheDiagramPast2MbIs400AndWritesNothing() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        String big = "x".repeat(1200 * 1024);
        setData(owner, id, parse("{\"nodes\":[{\"id\":\"big\",\"label\":\"" + big + "\"}],\"edges\":[]}"));

        Res r = patchOps(owner, id, 2, "[{\"op\":\"node.add\",\"node\":{\"id\":\"more\",\"label\":\""
                + "y".repeat(900 * 1024) + "\"}}]", null);

        assertError(r, 400);
        assertThat(version(owner, id)).isEqualTo(2);
        assertThat(opsSince(owner, id, 2).json().path("batches")).isEmpty();
    }

    @Test
    void patchRequiresEditPermission() {
        Actor owner = registerAndLogin();
        Actor stranger = registerAndLogin();
        String id = createDiagramId(owner);
        String editToken = shareToken(owner, id, "edit");
        String viewToken = shareToken(owner, id, "view");
        String op = "[{\"op\":\"node.add\",\"node\":{\"id\":\"" + uniq() + "\"}}]";

        assertStatus(patchOps(owner, id, 1, op, null), 200);
        assertStatus(patchOps(Actor.shareOnly(editToken), id, 2,
                "[{\"op\":\"node.add\",\"node\":{\"id\":\"e\"}}]", null), 200);
        assertStatus(patchOps(stranger.withShare(editToken), id, 3,
                "[{\"op\":\"node.add\",\"node\":{\"id\":\"s\"}}]", null), 200);
        assertError(patchOps(Actor.shareOnly(viewToken), id, 1, op, null), 403);
        assertError(patchOps(stranger, id, 1, op, null), 403);
        assertError(patchOps(Actor.anonymous(), id, 1, op, null), 401);
        assertError(patchOps(owner, UUID.randomUUID().toString(), 1, op, null), 404);

        // Sơ đồ công khai cho xem, không cho sửa
        setPublic(owner, id, true);
        assertError(patchOps(stranger, id, 1, op, null), 403);
        assertError(patchOps(Actor.anonymous(), id, 1, op, null), 401);
        assertThat(getDiagram(owner, id).path("data").path("nodes")).hasSize(3);
    }

    // ------------------------------------------------------------------ GET /ops?since=

    @Test
    void opsSinceReturnsTheAppliedBatchesInOrder() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        Actor editor = Actor.shareOnly(shareToken(owner, id, "edit"));
        assertStatus(patchOps(owner, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"a\"}}]", "tab-a"), 200);
        assertStatus(patchOps(editor, id, 2, "[{\"op\":\"node.remove\",\"id\":\"zzz\"},"
                + "{\"op\":\"node.update\",\"id\":\"a\",\"set\":{\"x\":5}}]", null), 200);
        assertStatus(patchOps(owner, id, 3, "[{\"op\":\"node.add\",\"node\":{\"id\":\"b\"}}]", null), 200);

        Res r = opsSince(owner, id, 1);

        assertStatus(r, 200);
        assertThat(r.json().path("version").asInt()).isEqualTo(4);
        JsonNode batches = r.json().path("batches");
        assertThat(batches).hasSize(3);
        assertThat(batches.get(0).path("version").asInt()).isEqualTo(2);
        assertThat(batches.get(0).path("ops")).isEqualTo(parse("[{\"op\":\"node.add\",\"node\":{\"id\":\"a\"}}]"));
        assertThat(batches.get(0).path("actorId").asText()).isEqualTo(owner.userId());
        assertThat(batches.get(0).path("clientId").asText()).isEqualTo("tab-a");
        assertThat(batches.get(0).path("createdAt").isTextual()).isTrue();
        // Chỉ thao tác đã áp vào nhật ký; người sửa qua link không có tài khoản
        assertThat(batches.get(1).path("ops"))
                .isEqualTo(parse("[{\"op\":\"node.update\",\"id\":\"a\",\"set\":{\"x\":5}}]"));
        assertThat(batches.get(1).path("actorId").isNull()).isTrue();
        assertThat(batches.get(2).path("version").asInt()).isEqualTo(4);

        List<JsonNode> ops = new ArrayList<>();
        batches.forEach(batch -> ops.add(batch.path("ops")));
        assertThat(replay(emptyData(), ops)).isEqualTo(getDiagram(owner, id).path("data"));
        JsonNode upToDate = opsSince(owner, id, 4).json();
        assertThat(upToDate.path("version").asInt()).isEqualTo(4);
        assertThat(upToDate.path("batches")).isEmpty();
        assertThat(opsSince(owner, id, 3).json().path("batches")).hasSize(1);
    }

    @Test
    void opsSinceIs410AcrossAPutOrARestore() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        assertStatus(patchOps(owner, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"a\"}}]", null), 200);
        // Version 1 do POST tạo ra, không có trong nhật ký
        assertError(opsSince(owner, id, 0), 410);

        setData(owner, id, dataWith("replaced"));   // version 3, bằng PUT
        assertError(opsSince(owner, id, 1), 410);
        assertError(opsSince(owner, id, 2), 410);
        assertThat(opsSince(owner, id, 3).json().path("batches")).isEmpty();
        assertStatus(patchOps(owner, id, 3, "[{\"op\":\"node.add\",\"node\":{\"id\":\"b\"}}]", null), 200);
        assertThat(opsSince(owner, id, 3).json().path("batches")).hasSize(1);

        String versionId = createVersion(owner, id, "before restore").path("id").asText();
        int beforeRestore = patchOps(owner, id, version(owner, id),
                "[{\"op\":\"node.add\",\"node\":{\"id\":\"c\"}}]", null).json().path("version").asInt();
        assertStatus(post(API + "/diagrams/" + id + "/versions/" + versionId + "/restore").as(owner).send(), 200);
        int restored = version(owner, id);
        assertThat(restored).isGreaterThan(beforeRestore);
        assertError(opsSince(owner, id, beforeRestore - 1), 410);
        assertError(opsSince(owner, id, beforeRestore), 410);
        assertThat(opsSince(owner, id, restored).json().path("batches")).isEmpty();
    }

    @Test
    void opsSinceValidatesItsInputAndChecksViewPermission() {
        Actor owner = registerAndLogin();
        Actor stranger = registerAndLogin();
        String id = createDiagramId(owner);
        assertStatus(patchOps(owner, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"a\"}}]", null), 200);

        assertError(opsSince(owner, id, 3), 400);
        assertError(opsSince(owner, id, -1), 400);
        assertError(opsSince(owner, id, "abc"), 400);
        assertError(get(API + "/diagrams/" + id + "/ops").as(owner).send(), 400);

        assertStatus(opsSince(Actor.shareOnly(shareToken(owner, id, "view")), id, 1), 200);
        assertError(opsSince(stranger, id, 1), 403);
        assertError(opsSince(Actor.anonymous(), id, 1), 401);
        assertError(opsSince(owner, UUID.randomUUID().toString(), 1), 404);
        setPublic(owner, id, true);   // version 3, bằng PUT
        assertStatus(opsSince(stranger, id, 3), 200);
        // Như lịch sử phiên bản và WebSocket: khách vô danh không dùng được, kể cả với sơ đồ công khai
        assertError(opsSince(Actor.anonymous(), id, 3), 401);
    }

    // ------------------------------------------------------------------ WebSocket: CONNECT, SUBSCRIBE, SEND

    @Test
    void connectWithoutAValidIdentityIsRefusedWith401() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode share = createShare(owner, id, "view");
        assertStatus(delete(API + "/diagrams/" + id + "/shares/" + share.path("id").asText())
                .bearer(owner.accessToken()).send(), 204);

        List<Map<String, String>> refused = List.of(
                Map.of(),
                Map.of("Authorization", "Bearer not-a-jwt"),
                Map.of("Authorization", owner.accessToken()),
                Map.of("X-Share-Token", "not-a-share-token"),
                Map.of("X-Share-Token", share.path("shareToken").asText()));
        for (Map<String, String> headers : refused) {
            try (StompTestClient client = StompTestClient.open(port)) {
                assertError(client.connect(headers), 401);
                assertThat(client.closeCode()).as("close code for %s", headers).isEqualTo(PROTOCOL_ERROR);
            }
        }
        // Đối chứng: header viết thường cũng được nhận
        try (StompTestClient client = StompTestClient.open(port)) {
            assertThat(client.connect(Map.of("authorization", "Bearer " + owner.accessToken())).command())
                    .isEqualTo("CONNECTED");
        }
    }

    @Test
    void subscribeIsCheckedLikeViewingTheDiagram() {
        Actor owner = registerAndLogin();
        Actor stranger = registerAndLogin();
        String id = createDiagramId(owner);
        String other = createDiagramId(owner);
        String viewToken = shareToken(owner, id, "view");

        try (StompTestClient client = ws(owner)) {
            client.follow(id);
        }
        try (StompTestClient client = ws(Actor.shareOnly(viewToken))) {
            client.follow(id);
        }
        try (StompTestClient client = ws(stranger)) {
            assertError(client.subscribe("/topic/diagrams/" + id), 403);
            assertThat(client.closeCode()).isEqualTo(PROTOCOL_ERROR);
        }
        // Link của một sơ đồ, không có tài khoản, theo dõi sơ đồ khác: như HTTP, 401
        try (StompTestClient client = ws(Actor.shareOnly(viewToken))) {
            assertError(client.subscribe("/topic/diagrams/" + other), 401);
            assertThat(client.closeCode()).isEqualTo(PROTOCOL_ERROR);
        }
        try (StompTestClient client = ws(owner)) {
            assertError(client.subscribe("/topic/diagrams/" + UUID.randomUUID()), 404);
        }
        for (String destination : List.of("/topic/diagrams/not-a-uuid", "/topic/other", "/topic/diagrams/" + id
                + "/x", "/queue/diagrams/" + id)) {
            try (StompTestClient client = ws(owner)) {
                assertError(client.subscribe(destination), 400);
            }
        }
        // Sơ đồ công khai: tài khoản bất kỳ theo dõi được
        setPublic(owner, id, true);
        try (StompTestClient client = ws(stranger)) {
            client.follow(id);
        }
    }

    @Test
    void subscriptionsPerConnectionAreLimitedAndIdsMustBeUnique() {
        Actor owner = registerAndLogin();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 17; i++) {
            ids.add(createDiagramId(owner));
        }
        try (StompTestClient client = ws(owner)) {
            for (int i = 0; i < 16; i++) {
                client.follow(ids.get(i));
            }
            assertError(client.subscribe("/topic/diagrams/" + ids.get(16)), 400);
        }
        try (StompTestClient client = ws(owner)) {
            assertThat(client.subscribe("/topic/diagrams/" + ids.get(0), "same").command()).isEqualTo("RECEIPT");
            assertError(client.subscribe("/topic/diagrams/" + ids.get(1), "same"), 400);
        }
    }

    @Test
    void framesThatCannotBeReadAreRefused() {
        try (StompTestClient client = StompTestClient.open(port)) {
            client.send("HELLO", Map.of(), "");
            assertError(client.await(f -> f.is("ERROR")), 400);
            assertThat(client.closeCode()).isEqualTo(PROTOCOL_ERROR);
        }
        // Khung quá lớn: kết nối bị đóng, không bao giờ tới bước xác thực
        try (StompTestClient client = StompTestClient.open(port)) {
            client.send("CONNECT", Map.of("accept-version", "1.2", "padding", "p".repeat(32 * 1024)), "");
            assertThat(client.closeCode()).isNotEqualTo(1000);
            assertThat(client.pending()).noneMatch(f -> f.is("CONNECTED"));
        }
    }

    @Test
    void clientsCannotSendMessages() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        try (StompTestClient client = ws(owner)) {
            client.follow(id);
            client.send("SEND", Map.of("destination", "/topic/diagrams/" + id, "content-type", "application/json"),
                    "{\"type\":\"deleted\"}");
            assertError(client.await(f -> f.is("ERROR")), 400);
            assertThat(client.closeCode()).isEqualTo(PROTOCOL_ERROR);
            assertThat(client.pending()).noneMatch(f -> f.is("MESSAGE"));
        }
    }

    // ------------------------------------------------------------------ WebSocket: sự kiện

    @Test
    void subscribersReceiveEachAppliedBatchInOrder() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        Actor editor = Actor.shareOnly(shareToken(owner, id, "edit"));
        Actor viewer = Actor.shareOnly(shareToken(owner, id, "view"));

        try (StompTestClient ownerSession = ws(owner); StompTestClient viewerSession = ws(viewer)) {
            ownerSession.follow(id);
            viewerSession.follow(id);
            assertStatus(patchOps(owner, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"a\",\"x\":1}}]", "tab-1"),
                    200);
            assertStatus(patchOps(editor, id, 2, "[{\"op\":\"node.add\",\"node\":{\"id\":\"b\"}},"
                    + "{\"op\":\"node.update\",\"id\":\"gone\",\"set\":{\"x\":1}},"
                    + "{\"op\":\"edge.add\",\"edge\":{\"id\":\"ab\",\"source\":\"a\",\"target\":\"b\"}}]", null), 200);
            // Không áp được gì: không có sự kiện
            assertStatus(patchOps(owner, id, 3, "[{\"op\":\"node.remove\",\"id\":\"gone\"}]", null), 200);

            for (StompTestClient session : List.of(ownerSession, viewerSession)) {
                JsonNode first = session.nextEvent();
                assertThat(first.path("type").asText()).isEqualTo("ops");
                assertThat(first.path("diagramId").asText()).isEqualTo(id);
                assertThat(first.path("version").asInt()).isEqualTo(2);
                assertThat(first.path("ops")).isEqualTo(parse("[{\"op\":\"node.add\",\"node\":{\"id\":\"a\",\"x\":1}}]"));
                assertThat(first.path("actorId").asText()).isEqualTo(owner.userId());
                assertThat(first.path("clientId").asText()).isEqualTo("tab-1");
                JsonNode second = session.nextEvent();
                assertThat(second.path("version").asInt()).isEqualTo(3);
                assertThat(second.path("ops")).hasSize(2);
                assertThat(second.has("actorId")).isFalse();
                assertThat(second.has("clientId")).isFalse();
                assertThat(replay(emptyData(), List.of(first.path("ops"), second.path("ops"))))
                        .isEqualTo(getDiagram(owner, id).path("data"));
                assertThat(session.messagesAfter(Duration.ofMillis(300))).isEmpty();
            }
        }
    }

    @Test
    void replacingRestoringAndDeletingAreAnnounced() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        try (StompTestClient session = ws(owner)) {
            session.follow(id);
            String versionId = createVersion(owner, id, "v1").path("id").asText();
            int put = setData(owner, id, dataWith("put")).path("version").asInt();

            JsonNode replaced = session.nextEvent();
            assertThat(replaced.path("type").asText()).isEqualTo("replaced");
            assertThat(replaced.path("version").asInt()).isEqualTo(put);
            assertThat(replaced.has("ops")).isFalse();

            assertStatus(post(API + "/diagrams/" + id + "/versions/" + versionId + "/restore").as(owner).send(), 200);
            JsonNode restored = session.nextEvent();
            assertThat(restored.path("type").asText()).isEqualTo("replaced");
            assertThat(restored.path("version").asInt()).isEqualTo(version(owner, id));

            assertStatus(delete(API + "/diagrams/" + id).bearer(owner.accessToken()).send(), 204);
            JsonNode deleted = session.nextEvent();
            assertThat(deleted.path("type").asText()).isEqualTo("deleted");
            assertThat(deleted.path("diagramId").asText()).isEqualTo(id);
            assertThat(deleted.has("version")).isFalse();
        }
    }

    @Test
    void bigBatchesAreAnnouncedWithoutTheirOperations() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        try (StompTestClient session = ws(owner)) {
            session.follow(id);
            String label = "z".repeat(70 * 1024);
            assertStatus(patchOps(owner, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"big\",\"label\":\"" + label
                    + "\"}}]", null), 200);

            JsonNode event = session.nextEvent();
            assertThat(event.path("type").asText()).isEqualTo("ops");
            assertThat(event.path("version").asInt()).isEqualTo(2);
            assertThat(event.has("ops")).isFalse();
            JsonNode batches = opsSince(owner, id, 1).json().path("batches");
            assertThat(batches.get(0).path("ops").get(0).path("node").path("label").asText()).isEqualTo(label);
        }
    }

    @Test
    void unsubscribedSessionsStopReceivingEvents() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        String other = createDiagramId(owner);
        try (StompTestClient session = ws(owner)) {
            Map<String, String> headers = Map.of("id", "first", "destination", "/topic/diagrams/" + id,
                    "receipt", "r-first");
            session.send("SUBSCRIBE", headers, "");
            session.await(f -> f.is("RECEIPT"));
            session.send("UNSUBSCRIBE", Map.of("id", "first"), "");
            // Khung của một phiên tới broker theo thứ tự: RECEIPT của SUBSCRIBE này nghĩa là UNSUBSCRIBE đã xong
            session.follow(other);

            assertStatus(patchOps(owner, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"a\"}}]", null), 200);
            assertStatus(patchOps(owner, other, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"a\"}}]", null), 200);

            JsonNode event = session.nextEvent();
            assertThat(event.path("diagramId").asText()).isEqualTo(other);
            assertThat(session.messagesAfter(Duration.ofMillis(300))).isEmpty();
        }
    }

    // ------------------------------------------------------------------ WebSocket: quyền đổi khi phiên đang mở

    @Test
    void revokingALinkClosesTheSessionsThatUseIt() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode share = createShare(owner, id, "view");
        Actor viewer = Actor.shareOnly(share.path("shareToken").asText());

        try (StompTestClient ownerSession = ws(owner); StompTestClient viewerSession = ws(viewer)) {
            ownerSession.follow(id);
            viewerSession.follow(id);

            assertStatus(delete(API + "/diagrams/" + id + "/shares/" + share.path("id").asText())
                    .bearer(owner.accessToken()).send(), 204);

            StompTestClient.Frame error = viewerSession.await(f -> f.is("ERROR"));
            assertError(error, 401);
            assertThat(error.header("message")).contains("revoked");
            assertThat(viewerSession.closeCode()).isEqualTo(PROTOCOL_ERROR);

            assertStatus(patchOps(owner, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"a\"}}]", null), 200);
            assertThat(ownerSession.nextEvent().path("version").asInt()).isEqualTo(2);
            assertThat(viewerSession.pending()).noneMatch(f -> f.is("MESSAGE"));
        }
    }

    @Test
    void changingTheRoleOfALinkKeepsItsSessionsOpen() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode share = createShare(owner, id, "view");
        Actor holder = Actor.shareOnly(share.path("shareToken").asText());

        try (StompTestClient session = ws(holder)) {
            session.follow(id);
            assertStatus(patch(API + "/diagrams/" + id + "/shares/" + share.path("id").asText())
                    .bearer(owner.accessToken()).json(obj("role", "edit")).send(), 200);
            assertStatus(patchOps(holder, id, 1, "[{\"op\":\"node.add\",\"node\":{\"id\":\"a\"}}]", null), 200);

            assertThat(session.nextEvent().path("version").asInt()).isEqualTo(2);
            assertThat(session.isClosed()).isFalse();
        }
    }

    @Test
    void makingADiagramPrivateClosesTheSessionsOfOtherAccounts() {
        Actor owner = registerAndLogin();
        Actor reader = registerAndLogin();
        String id = createDiagramId(owner);
        setPublic(owner, id, true);

        try (StompTestClient ownerSession = ws(owner); StompTestClient readerSession = ws(reader)) {
            ownerSession.follow(id);
            readerSession.follow(id);

            setPublic(owner, id, false);   // version 3

            assertError(readerSession.await(f -> f.is("ERROR")), 403);
            assertThat(readerSession.closeCode()).isEqualTo(PROTOCOL_ERROR);
            assertThat(readerSession.pending()).noneMatch(f -> f.is("MESSAGE"));
            JsonNode replaced = ownerSession.nextEvent();
            assertThat(replaced.path("type").asText()).isEqualTo("replaced");
            assertThat(replaced.path("version").asInt()).isEqualTo(3);
            assertThat(ownerSession.isClosed()).isFalse();
        }
    }

    // ------------------------------------------------------------------ hội tụ

    /**
     * Bốn người sửa cùng lúc (chủ sơ đồ ở hai tab, một link edit, một tài khoản dùng link edit), mỗi người 20 lần,
     * mỗi lần 1 tới 4 thao tác ngẫu nhiên, có cả thao tác lên phần tử chung (sửa, xóa node gốc, nối edge vào node gốc).
     * Không ai nhận 409. Hai người theo dõi (chủ sơ đồ, link view) nhận đủ mọi version theo đúng thứ tự, và áp các sự
     * kiện lên trạng thái ban đầu ra đúng nội dung trong CSDL; nhật ký ({@code ops?since=}) cũng vậy.
     */
    @Test
    void concurrentEditorsAndSubscribersConvergeOnTheStoredState() throws Exception {
        Actor owner = registerAndLogin();
        Actor other = registerAndLogin();
        String id = createDiagramId(owner);
        String editToken = shareToken(owner, id, "edit");
        Actor viewer = Actor.shareOnly(shareToken(owner, id, "view"));
        ObjectNode base = (ObjectNode) parse("{\"nodes\":[],\"edges\":[]}");
        for (int i = 1; i <= 6; i++) {
            ((ArrayNode) base.get("nodes")).add(obj("id", "b" + i, "x", i * 10));
        }
        JsonNode start = setData(owner, id, base);
        int startVersion = start.path("version").asInt();

        List<Actor> writers = List.of(owner, owner, Actor.shareOnly(editToken), other.withShare(editToken));
        long seed = System.nanoTime();
        try (StompTestClient ownerSession = ws(owner); StompTestClient viewerSession = ws(viewer)) {
            ownerSession.follow(id);
            viewerSession.follow(id);

            ExecutorService pool = Executors.newFixedThreadPool(writers.size());
            List<Future<Integer>> results = new ArrayList<>();
            try {
                for (int w = 0; w < writers.size(); w++) {
                    int writer = w;
                    results.add(pool.submit(() -> edit(writers.get(writer), id, "w" + writer, startVersion,
                            new Random(seed + writer))));
                }
                int maxSeen = 0;
                for (Future<Integer> result : results) {
                    maxSeen = Math.max(maxSeen, result.get());
                }
                assertThat(maxSeen).isGreaterThan(startVersion);
            } finally {
                pool.shutdownNow();
            }

            JsonNode stored = getDiagram(owner, id);
            int finalVersion = stored.path("version").asInt();
            for (StompTestClient session : List.of(ownerSession, viewerSession)) {
                List<JsonNode> batches = new ArrayList<>();
                for (int v = startVersion + 1; v <= finalVersion; v++) {
                    JsonNode event = session.nextEvent();
                    assertThat(event.path("version").asInt()).as("seed %s", seed).isEqualTo(v);
                    batches.add(event.path("ops"));
                }
                assertThat(replay(start.path("data"), batches)).as("seed %s", seed).isEqualTo(stored.path("data"));
            }
            JsonNode history = opsSince(owner, id, startVersion).json();
            assertThat(history.path("version").asInt()).isEqualTo(finalVersion);
            List<JsonNode> logged = new ArrayList<>();
            history.path("batches").forEach(batch -> logged.add(batch.path("ops")));
            assertThat(logged).hasSize(finalVersion - startVersion);
            assertThat(replay(start.path("data"), logged)).as("seed %s", seed).isEqualTo(stored.path("data"));
        }
    }

    /** 20 lần PATCH ngẫu nhiên của một người; trả version lớn nhất người đó thấy. */
    private int edit(Actor actor, String id, String prefix, int startVersion, Random random) {
        int seen = startVersion;
        List<String> ownNodes = new ArrayList<>();
        List<String> ownEdges = new ArrayList<>();
        int fresh = 0;
        for (int round = 0; round < 20; round++) {
            ArrayNode ops = JSON.createArrayNode();
            int count = 1 + random.nextInt(4);
            for (int i = 0; i < count; i++) {
                String baseNode = "b" + (1 + random.nextInt(6));
                switch (random.nextInt(7)) {
                    case 0 -> {
                        String node = prefix + "n" + fresh++;
                        ownNodes.add(node);
                        ops.add(obj("op", "node.add", "node", obj("id", node, "label", node)));
                    }
                    case 1 -> ops.add(obj("op", "node.update", "id", baseNode, "set",
                            obj("x", random.nextInt(1000), "by", prefix)));
                    case 2 -> {
                        String node = ownNodes.isEmpty() ? baseNode : ownNodes.get(random.nextInt(ownNodes.size()));
                        ops.add(obj("op", "node.update", "id", node, "set", obj("y", random.nextInt(1000)),
                                "unset", List.of("label")));
                    }
                    case 3 -> {
                        String edge = prefix + "e" + fresh++;
                        ownEdges.add(edge);
                        ops.add(obj("op", "edge.add", "edge", obj("id", edge, "source", baseNode, "target",
                                "b" + (1 + random.nextInt(6)))));
                    }
                    case 4 -> {
                        if (!ownEdges.isEmpty()) {
                            ops.add(obj("op", "edge.update", "id", ownEdges.get(random.nextInt(ownEdges.size())),
                                    "set", obj("label", "l" + random.nextInt(100))));
                        }
                    }
                    case 5 -> {
                        if (!ownEdges.isEmpty()) {
                            ops.add(obj("op", "edge.remove", "id", ownEdges.remove(random.nextInt(ownEdges.size()))));
                        }
                    }
                    default -> {
                        if (random.nextInt(4) == 0) {
                            ops.add(obj("op", "node.remove", "id", baseNode));
                        } else if (!ownNodes.isEmpty()) {
                            ops.add(obj("op", "node.remove", "id", ownNodes.remove(random.nextInt(ownNodes.size()))));
                        }
                    }
                }
            }
            if (ops.isEmpty()) {
                ops.add(obj("op", "node.update", "id", "b1", "set", obj("touched", prefix)));
            }
            Res r = patchOps(actor, id, seen, ops.toString(), prefix);
            assertThat(r.status()).as("PATCH by %s: %s", prefix, r.body()).isEqualTo(200);
            seen = Math.max(seen, r.json().path("version").asInt());
        }
        return seen;
    }
}

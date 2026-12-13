package com.diagramio.domain.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.domain.collab.DiagramEditor.Rejection;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.exception.InvalidInputException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class DiagramEditorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** n1 -> n2 (e1), n2 -> n3 (e2), n1 -> n3 (e3). */
    private static final DiagramData BASE = DiagramData.fromStorage("""
            {"title": "kept", "nodes": [{"id": "n1", "label": "A", "x": 0}, {"id": "n2", "label": "B"},
              {"id": "n3", "label": "C"}],
             "edges": [{"id": "e1", "source": "n1", "target": "n2"}, {"id": "e2", "source": "n2", "target": "n3"},
              {"id": "e3", "source": "n1", "target": "n3"}]}""");

    @Test
    void appliesOperationsInOrder() throws Exception {
        DiagramEditor.Result result = DiagramEditor.apply(BASE, ops("""
                [{"op":"node.add","node":{"id":"n4","label":"D"}},
                 {"op":"edge.add","edge":{"id":"e4","source":"n4","target":"n1"}},
                 {"op":"node.update","id":"n1","set":{"x":320,"color":"red"},"unset":["label"]},
                 {"op":"edge.update","id":"e2","set":{"label":"1..*"}}]"""));

        assertThat(result.appliedIndexes()).containsExactly(0, 1, 2, 3);
        assertThat(result.rejected()).isEmpty();
        JsonNode data = json(result.data());
        assertThat(ids(data, "nodes")).containsExactly("n1", "n2", "n3", "n4");
        assertThat(ids(data, "edges")).containsExactly("e1", "e2", "e3", "e4");
        JsonNode n1 = data.get("nodes").get(0);
        assertThat(n1.get("x").intValue()).isEqualTo(320);
        assertThat(n1.get("color").textValue()).isEqualTo("red");
        assertThat(n1.has("label")).isFalse();
        assertThat(data.get("edges").get(1).get("label").textValue()).isEqualTo("1..*");
        // Trường khác ở gốc giữ nguyên
        assertThat(data.get("title").textValue()).isEqualTo("kept");
    }

    @Test
    void removingANodeRemovesTheEdgesConnectedToIt() throws Exception {
        DiagramEditor.Result result = DiagramEditor.apply(BASE, ops("[{\"op\":\"node.remove\",\"id\":\"n1\"}]"));

        JsonNode data = json(result.data());
        assertThat(ids(data, "nodes")).containsExactly("n2", "n3");
        assertThat(ids(data, "edges")).containsExactly("e2");
    }

    @Test
    void anOperationOnAMissingElementIsRejectedAloneAndTheRestOfTheBatchIsApplied() throws Exception {
        DiagramEditor.Result result = DiagramEditor.apply(BASE, ops("""
                [{"op":"node.update","id":"n1","set":{"x":1}},
                 {"op":"node.update","id":"gone","set":{"x":2}},
                 {"op":"node.add","node":{"id":"n2"}},
                 {"op":"edge.add","edge":{"id":"e9","source":"n1","target":"gone"}},
                 {"op":"edge.update","id":"e404","set":{"label":"x"}},
                 {"op":"edge.remove","id":"e404"},
                 {"op":"node.remove","id":"n3"}]"""));

        assertThat(result.appliedIndexes()).containsExactly(0, 6);
        assertThat(result.rejected()).extracting(Rejection::index).containsExactly(1, 2, 3, 4, 5);
        assertThat(result.rejected().get(0).reason()).isEqualTo("node gone does not exist");
        assertThat(result.rejected().get(1).reason()).isEqualTo("node n2 already exists");
        assertThat(result.rejected().get(2).reason()).contains("node gone");
        assertThat(result.applied()).extracting(DiagramOperation::name).containsExactly("node.update", "node.remove");
        JsonNode data = json(result.data());
        assertThat(ids(data, "nodes")).containsExactly("n1", "n2");
        assertThat(ids(data, "edges")).containsExactly("e1");
        // Thao tác bị từ chối không để lại gì
        assertThat(data.get("edges").get(0).has("label")).isFalse();
    }

    @Test
    void anOperationLaterInTheBatchSeesTheEarlierOnes() throws Exception {
        DiagramEditor.Result result = DiagramEditor.apply(BASE, ops("""
                [{"op":"node.remove","id":"n2"},
                 {"op":"node.add","node":{"id":"n2","label":"again"}},
                 {"op":"edge.add","edge":{"id":"e1","source":"n1","target":"n2"}}]"""));

        assertThat(result.rejected()).isEmpty();
        JsonNode data = json(result.data());
        assertThat(ids(data, "edges")).containsExactly("e3", "e1");
        assertThat(data.get("nodes").get(2).get("label").textValue()).isEqualTo("again");
    }

    @Test
    void nothingAppliedReturnsTheSameContent() throws Exception {
        DiagramEditor.Result result = DiagramEditor.apply(BASE, ops("[{\"op\":\"node.remove\",\"id\":\"nope\"}]"));

        assertThat(result.changed()).isFalse();
        assertThat(result.data()).isSameAs(BASE);
    }

    @Test
    void elementsWithoutAStringIdAreKeptInPlaceButCannotBeTargeted() throws Exception {
        DiagramData legacy = DiagramData.fromStorage("""
                {"nodes": [{"label": "no id"}, {"id": 5}, "text", {"id": "n1"}], "edges": []}""");

        DiagramEditor.Result result = DiagramEditor.apply(legacy, ops("""
                [{"op":"node.update","id":"5","set":{"x":1}},
                 {"op":"node.add","node":{"id":"n2"}}]"""));

        assertThat(result.appliedIndexes()).containsExactly(1);
        assertThat(json(result.data()).get("nodes").toString())
                .isEqualTo("[{\"label\":\"no id\"},{\"id\":5},\"text\",{\"id\":\"n1\"},{\"id\":\"n2\"}]");
    }

    @Test
    void duplicateIdsInOldDataAreTreatedAsOneElement() throws Exception {
        DiagramData legacy = DiagramData.fromStorage(
                "{\"nodes\": [{\"id\": \"n1\", \"v\": 1}, {\"id\": \"n1\", \"v\": 2}], \"edges\": []}");

        JsonNode updated = json(DiagramEditor.apply(legacy,
                ops("[{\"op\":\"node.update\",\"id\":\"n1\",\"set\":{\"x\":0}}]")).data());
        JsonNode removed = json(DiagramEditor.apply(legacy,
                ops("[{\"op\":\"node.remove\",\"id\":\"n1\"}]")).data());

        assertThat(updated.get("nodes").findValues("x")).hasSize(2);
        assertThat(removed.get("nodes")).isEmpty();
    }

    @Test
    void numbersOfUntouchedElementsKeepEveryDigit() throws Exception {
        DiagramData precise = DiagramData.fromStorage(
                "{\"nodes\": [{\"id\": \"n1\", \"x\": 0.1000000000000000055511151231257827}], \"edges\": []}");

        DiagramEditor.Result result = DiagramEditor.apply(precise, ops("[{\"op\":\"node.add\",\"node\":{\"id\":\"n2\"}}]"));

        assertThat(result.data().json()).contains("0.1000000000000000055511151231257827");
    }

    @Test
    void contentLargerThanTwoMegabytesAfterApplyingIsRejected() throws Exception {
        String big = "x".repeat(DiagramData.MAX_BYTES);
        List<DiagramOperation> grow = DiagramOperation.parseAll(MAPPER.createArrayNode().add(MAPPER.createObjectNode()
                .put("op", "node.update").put("id", "n1").set("set", MAPPER.createObjectNode().put("note", big))), 1);

        assertThatThrownBy(() -> DiagramEditor.apply(BASE, grow))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("2 MB");
    }

    /**
     * Thao tác đồng thời (mỗi thao tác chỉ thấy trạng thái gốc, như của hai người chưa thấy thay đổi của nhau) trên các
     * phần tử khác nhau giao hoán: mọi thứ tự cho cùng nội dung (thứ tự phần tử trong mảng có thể khác, nên so tập phần
     * tử). Gồm cả node.remove với edge.add nối vào node đó.
     */
    @Test
    void operationsOnDifferentElementsGiveTheSameContentInAnyOrder() throws Exception {
        Random random = new Random(20261212);
        for (int round = 0; round < 300; round++) {
            List<DiagramOperation> batch = randomOperationsOnDistinctElements(random);
            JsonNode expected = canonical(DiagramEditor.apply(BASE, batch).data());
            for (int shuffle = 0; shuffle < 5; shuffle++) {
                List<DiagramOperation> reordered = new ArrayList<>(batch);
                Collections.shuffle(reordered, random);
                assertThat(canonical(DiagramEditor.apply(BASE, reordered).data()))
                        .as("round %d, order %s", round, reordered)
                        .isEqualTo(expected);
            }
        }
    }

    @Test
    void removingANodeAndConnectingAnEdgeToItCommute() throws Exception {
        List<DiagramOperation> both = ops("""
                [{"op":"node.remove","id":"n3"},
                 {"op":"edge.add","edge":{"id":"e9","source":"n1","target":"n3"}}]""");

        JsonNode removeFirst = canonical(DiagramEditor.apply(BASE, both).data());
        JsonNode addFirst = canonical(DiagramEditor.apply(BASE, List.of(both.get(1), both.get(0))).data());

        assertThat(removeFirst).isEqualTo(addFirst);
        assertThat(removeFirst.get("edges").toString()).doesNotContain("e9");
    }

    /**
     * Mỗi phần tử bị tác động bởi nhiều nhất một thao tác; edge chỉ nối các node có trong trạng thái gốc (một người
     * không thể nối edge vào node mà người khác thêm cùng lúc, vì chưa thấy nó); edge mới luôn có id mới.
     */
    private static List<DiagramOperation> randomOperationsOnDistinctElements(Random random) throws Exception {
        List<String> nodes = new ArrayList<>(List.of("n1", "n2", "n3", "n4", "n5"));
        List<String> edges = new ArrayList<>(List.of("e1", "e2", "e3", "e4", "e5", "e6"));
        Collections.shuffle(nodes, random);
        Collections.shuffle(edges, random);
        List<String> json = new ArrayList<>();
        for (String node : nodes.subList(0, 1 + random.nextInt(nodes.size()))) {
            boolean exists = !node.equals("n4") && !node.equals("n5");
            switch (random.nextInt(3)) {
                case 0 -> json.add(exists ? "{\"op\":\"node.remove\",\"id\":\"" + node + "\"}"
                        : "{\"op\":\"node.add\",\"node\":{\"id\":\"" + node + "\"}}");
                case 1 -> json.add("{\"op\":\"node.update\",\"id\":\"" + node + "\",\"set\":{\"x\":"
                        + random.nextInt(100) + "}}");
                // Thêm một node đã có cũng bị từ chối ở mọi thứ tự
                default -> json.add("{\"op\":\"node.add\",\"node\":{\"id\":\"" + node + "\",\"r\":"
                        + random.nextInt(100) + "}}");
            }
        }
        String[] endpoints = {"n1", "n2", "n3"};
        for (String edge : edges.subList(0, random.nextInt(edges.size()))) {
            boolean exists = edge.equals("e1") || edge.equals("e2") || edge.equals("e3");
            String source = endpoints[random.nextInt(endpoints.length)];
            String target = endpoints[random.nextInt(endpoints.length)];
            switch (random.nextInt(3)) {
                case 0 -> json.add(exists ? "{\"op\":\"edge.remove\",\"id\":\"" + edge + "\"}"
                        : "{\"op\":\"edge.add\",\"edge\":{\"id\":\"" + edge + "\",\"source\":\"" + source
                        + "\",\"target\":\"" + target + "\"}}");
                case 1 -> json.add("{\"op\":\"edge.update\",\"id\":\"" + edge + "\",\"set\":{\"label\":\"l"
                        + random.nextInt(100) + "\"}}");
                // Client chỉ thêm id mới: id của edge có sẵn có thể được giải phóng khi xóa node (xóa kèm edge)
                default -> json.add(exists ? "{\"op\":\"edge.remove\",\"id\":\"" + edge + "\"}"
                        : "{\"op\":\"edge.add\",\"edge\":{\"id\":\"" + edge + "\",\"source\":\"" + source
                        + "\",\"target\":\"" + target + "\"}}");
            }
        }
        return ops("[" + String.join(",", json) + "]");
    }

    /** Nội dung với các phần tử sắp theo id, để so mà không phụ thuộc thứ tự thêm vào. */
    private static JsonNode canonical(DiagramData data) throws Exception {
        JsonNode root = json(data);
        for (String collection : List.of("nodes", "edges")) {
            List<JsonNode> elements = new ArrayList<>();
            root.get(collection).forEach(elements::add);
            elements.sort((a, b) -> a.get("id").textValue().compareTo(b.get("id").textValue()));
            ((com.fasterxml.jackson.databind.node.ObjectNode) root).set(collection,
                    MAPPER.createArrayNode().addAll(elements));
        }
        return root;
    }

    private static List<DiagramOperation> ops(String json) throws Exception {
        return DiagramOperation.parseAll(MAPPER.readTree(json), 1000);
    }

    private static JsonNode json(DiagramData data) throws Exception {
        return MAPPER.readTree(data.json());
    }

    private static List<String> ids(JsonNode data, String collection) {
        List<String> ids = new ArrayList<>();
        data.get(collection).forEach(element -> ids.add(element.get("id").textValue()));
        return ids;
    }
}

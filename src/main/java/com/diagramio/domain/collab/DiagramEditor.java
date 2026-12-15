package com.diagramio.domain.collab;

import com.diagramio.domain.collab.DiagramOperation.Add;
import com.diagramio.domain.collab.DiagramOperation.Kind;
import com.diagramio.domain.collab.DiagramOperation.Remove;
import com.diagramio.domain.collab.DiagramOperation.Update;
import com.diagramio.domain.diagram.DiagramData;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Áp một lô thao tác lên nội dung sơ đồ (B8, ADR-0010), lần lượt theo thứ tự gửi. Java thuần, không đọc ghi gì: server
 * dùng nó trong transaction của PATCH, client (và test hội tụ) dùng đúng nó để áp các thao tác nhận qua WebSocket, nên
 * hai bên luôn ra cùng một kết quả.
 *
 * <p>Quy tắc:
 * <ul>
 *   <li>thao tác lên phần tử không còn (đã bị xóa, chưa từng có) thì chỉ thao tác đó bị từ chối, các thao tác khác
 *       của lô vẫn được áp;</li>
 *   <li>{@code add} trùng id đang có thì bị từ chối;</li>
 *   <li>edge phải nối hai node đang có lúc thêm; đầu nối của edge không đổi được (xóa rồi thêm edge mới);</li>
 *   <li>xóa node thì xóa luôn các edge nối vào nó;</li>
 *   <li>hai thao tác cùng sửa một trường của một phần tử: thao tác áp sau thắng (thứ tự do server quyết).</li>
 * </ul>
 * Hai thao tác đồng thời (của hai người chưa thấy thay đổi của nhau) trên hai phần tử khác nhau cho cùng một kết quả
 * theo mọi thứ tự, kể cả {@code node.remove} với {@code edge.add} vào node đó: thứ tự nào thì edge cũng không còn. Vì
 * vậy chỉ cần server sắp thứ tự, không cần OT hay CRDT. Thao tác dựa trên kết quả của thao tác khác (nối edge vào node
 * vừa thêm) đến sau thao tác đó, vì người gửi đã thấy nó.
 *
 * <p>Phần tử không có id dạng chuỗi (dữ liệu ghi bằng PUT) và các trường khác ở gốc được giữ nguyên vị trí.
 */
public final class DiagramEditor {

    /**
     * Số thực đọc thành BigDecimal để giá trị trong nội dung giữ nguyên chữ số (jsonb lưu số chính xác), không bị đổi
     * qua double khi một thao tác chỉ sửa phần tử khác.
     */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));

    private DiagramEditor() {
    }

    /** Kết quả áp một lô: nội dung mới, chỉ số (trong lô) và bản thân các thao tác đã áp, các thao tác bị từ chối. */
    public record Result(DiagramData data, List<Integer> appliedIndexes, List<DiagramOperation> applied,
                         List<Rejection> rejected) {

        public Result {
            appliedIndexes = List.copyOf(appliedIndexes);
            applied = List.copyOf(applied);
            rejected = List.copyOf(rejected);
        }

        public boolean changed() {
            return !applied.isEmpty();
        }
    }

    /** Thao tác thứ {@code index} của lô không áp được, vì {@code reason}. */
    public record Rejection(int index, String reason) {
    }

    /**
     * Áp {@code operations} lên {@code current}. Nội dung mới qua {@link DiagramData#of(JsonNode)}: vượt 2 MB thì
     * {@code InvalidInputException} (400). Không áp được thao tác nào thì {@code data} là chính {@code current}.
     */
    public static Result apply(DiagramData current, List<DiagramOperation> operations) {
        ObjectNode root = read(current);
        Elements nodes = new Elements((ArrayNode) root.get("nodes"));
        Elements edges = new Elements((ArrayNode) root.get("edges"));
        List<Integer> appliedIndexes = new ArrayList<>();
        List<DiagramOperation> applied = new ArrayList<>();
        List<Rejection> rejected = new ArrayList<>();
        for (int i = 0; i < operations.size(); i++) {
            DiagramOperation operation = operations.get(i);
            String problem = applyOne(operation, nodes, edges);
            if (problem == null) {
                appliedIndexes.add(i);
                applied.add(operation);
            } else {
                rejected.add(new Rejection(i, problem));
            }
        }
        if (applied.isEmpty()) {
            return new Result(current, appliedIndexes, applied, rejected);
        }
        root.set("nodes", nodes.toArray());
        root.set("edges", edges.toArray());
        return new Result(DiagramData.of(root), appliedIndexes, applied, rejected);
    }

    /** Áp một thao tác; trả lý do nếu không áp được (khi đó không có gì thay đổi). */
    private static String applyOne(DiagramOperation operation, Elements nodes, Elements edges) {
        Elements target = operation.kind() == Kind.NODE ? nodes : edges;
        String id = operation.id();
        return switch (operation) {
            case Add add -> {
                if (target.contains(id)) {
                    yield add.kind() + " " + id + " already exists";
                }
                ObjectNode element = add.element();
                if (add.kind() == Kind.EDGE) {
                    String missing = missingEndpoint(element, nodes);
                    if (missing != null) {
                        yield missing;
                    }
                }
                target.append(element);
                yield null;
            }
            case Update update -> {
                if (!target.contains(id)) {
                    yield update.kind() + " " + id + " does not exist";
                }
                ObjectNode set = update.set();
                for (ObjectNode element : target.get(id)) {
                    element.setAll(set.deepCopy());
                    element.remove(update.unset());
                }
                yield null;
            }
            case Remove remove -> {
                if (!target.contains(id)) {
                    yield remove.kind() + " " + id + " does not exist";
                }
                target.removeIf(element -> id.equals(idOf(element)));
                if (remove.kind() == Kind.NODE) {
                    edges.removeIf(edge -> id.equals(text(edge.get("source"))) || id.equals(text(edge.get("target"))));
                }
                yield null;
            }
        };
    }

    /** Lý do nếu {@code source}/{@code target} của edge mới trỏ tới node không có. */
    private static String missingEndpoint(ObjectNode fields, Elements nodes) {
        for (String endpoint : List.of("source", "target")) {
            String nodeId = text(fields.get(endpoint));
            if (nodeId != null && !nodes.contains(nodeId)) {
                return "node " + nodeId + " (edge " + endpoint + ") does not exist";
            }
        }
        return null;
    }

    private static ObjectNode read(DiagramData data) {
        try {
            JsonNode root = MAPPER.readTree(data.json());
            // Dữ liệu đã được DiagramData.of kiểm tra lúc ghi; lỗi ở đây là dữ liệu hỏng trong CSDL
            if (root instanceof ObjectNode object && object.get("nodes") instanceof ArrayNode
                    && object.get("edges") instanceof ArrayNode) {
                return object;
            }
            throw new IllegalStateException("stored diagram data has no nodes/edges arrays");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored diagram data is not valid JSON", e);
        }
    }

    private static String idOf(JsonNode element) {
        return element instanceof ObjectNode ? text(element.get("id")) : null;
    }

    private static String text(JsonNode value) {
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    /**
     * Một mảng phần tử (nodes hoặc edges) kèm chỉ mục theo id, giữ thứ tự ban đầu; phần tử bị xóa để trống tới lúc
     * dựng lại mảng. Id trùng trong dữ liệu cũ (PUT không cấm) được coi là một phần tử: sửa, xóa tác động cả hai.
     */
    private static final class Elements {

        private final List<JsonNode> items = new ArrayList<>();
        private final Map<String, List<Integer>> positions = new HashMap<>();

        Elements(ArrayNode array) {
            array.forEach(this::append);
        }

        boolean contains(String id) {
            return positions.containsKey(id);
        }

        List<ObjectNode> get(String id) {
            return positions.getOrDefault(id, List.of()).stream().map(i -> (ObjectNode) items.get(i)).toList();
        }

        void append(JsonNode element) {
            String id = idOf(element);
            if (id != null) {
                positions.computeIfAbsent(id, key -> new ArrayList<>(1)).add(items.size());
            }
            items.add(element);
        }

        void removeIf(Predicate<ObjectNode> matches) {
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i) instanceof ObjectNode element && matches.test(element)) {
                    items.set(i, null);
                    String id = idOf(element);
                    if (id != null) {
                        List<Integer> at = positions.get(id);
                        at.remove(Integer.valueOf(i));
                        if (at.isEmpty()) {
                            positions.remove(id);
                        }
                    }
                }
            }
        }

        ArrayNode toArray() {
            ArrayNode array = JsonNodeFactory.instance.arrayNode(items.size());
            for (Iterator<JsonNode> it = items.iterator(); it.hasNext(); ) {
                JsonNode element = it.next();
                if (element != null) {
                    array.add(element);
                }
            }
            return array;
        }
    }
}

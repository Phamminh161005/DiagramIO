package com.diagramio.domain.collab;

import com.diagramio.domain.exception.InvalidInputException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Một thao tác trên đúng một phần tử (node hoặc edge) của sơ đồ (B8, ADR-0010). Client gửi một lô thao tác thay vì
 * cả nội dung; server áp lần lượt lên bản mới nhất.
 *
 * <pre>
 * { "op": "node.add",    "node": { "id": "n7", "label": "Order", "x": 10, "y": 20 } }
 * { "op": "node.update", "id": "n7", "set": { "x": 320 }, "unset": ["color"] }
 * { "op": "node.remove", "id": "n3" }                      // kéo theo mọi edge nối vào n3
 * { "op": "edge.add",    "edge": { "id": "e9", "source": "n7", "target": "n2" } }
 * { "op": "edge.update", "id": "e9", "set": { "label": "1..*" } }  // không đổi được source, target
 * { "op": "edge.remove", "id": "e9" }
 * </pre>
 *
 * <p>Thao tác sai cấu trúc (thiếu trường, sai kiểu, trường lạ, đổi {@code id}) làm cả lô bị từ chối với 400: đó là lỗi
 * của client, không phải xung đột. Thao tác đúng cấu trúc mà không áp được trên trạng thái hiện tại (phần tử đã bị
 * xóa, id đã có) chỉ bị từ chối riêng nó, khi áp ({@link DiagramEditor}).
 *
 * <p>Id là chuỗi. Phần tử trong dữ liệu cũ không có id dạng chuỗi được giữ nguyên nhưng không thao tác được.
 */
public sealed interface DiagramOperation {

    int MAX_ID_LENGTH = 255;

    /** Loại phần tử và tên mảng chứa nó trong nội dung sơ đồ. */
    enum Kind {
        NODE("node", "nodes"),
        EDGE("edge", "edges");

        private final String name;
        private final String collection;

        Kind(String name, String collection) {
            this.name = name;
            this.collection = collection;
        }

        public String collection() {
            return collection;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    Kind kind();

    /** Id của phần tử bị tác động. */
    String id();

    /** Tên trong JSON, ví dụ {@code node.update}. */
    default String name() {
        return kind() + "." + switch (this) {
            case Add add -> "add";
            case Update update -> "update";
            case Remove remove -> "remove";
        };
    }

    /** Dạng JSON (bản mới, sửa không ảnh hưởng thao tác). */
    ObjectNode toJson();

    /** Thêm phần tử; {@code element} có {@code id} (edge có thêm {@code source}, {@code target}). */
    record Add(Kind kind, ObjectNode element) implements DiagramOperation {

        public Add {
            element = element.deepCopy();
        }

        @Override
        public String id() {
            return element.get("id").textValue();
        }

        /** Bản sao để đưa vào nội dung sơ đồ. */
        @Override
        public ObjectNode element() {
            return element.deepCopy();
        }

        @Override
        public ObjectNode toJson() {
            ObjectNode json = JsonNodeFactory.instance.objectNode().put("op", name());
            json.set(kind.toString(), element.deepCopy());
            return json;
        }
    }

    /** Đặt ({@code set}) và bỏ ({@code unset}) các trường cấp một của phần tử; trường khác giữ nguyên. */
    record Update(Kind kind, String id, ObjectNode set, List<String> unset) implements DiagramOperation {

        public Update {
            set = set.deepCopy();
            unset = List.copyOf(unset);
        }

        @Override
        public ObjectNode set() {
            return set.deepCopy();
        }

        @Override
        public ObjectNode toJson() {
            ObjectNode json = JsonNodeFactory.instance.objectNode().put("op", name()).put("id", id);
            if (!set.isEmpty()) {
                json.set("set", set.deepCopy());
            }
            if (!unset.isEmpty()) {
                ArrayNode fields = json.putArray("unset");
                unset.forEach(fields::add);
            }
            return json;
        }
    }

    /** Xóa phần tử; xóa node thì xóa luôn các edge nối vào nó. */
    record Remove(Kind kind, String id) implements DiagramOperation {

        @Override
        public ObjectNode toJson() {
            return JsonNodeFactory.instance.objectNode().put("op", name()).put("id", id);
        }
    }

    /**
     * Đọc một lô thao tác (mảng JSON, 1 tới {@code maxOperations} phần tử). Sai cấu trúc thì
     * {@link InvalidInputException} chỉ rõ thao tác nào.
     */
    static List<DiagramOperation> parseAll(JsonNode ops, int maxOperations) {
        if (ops == null || !ops.isArray() || ops.isEmpty()) {
            throw new InvalidInputException("ops must be a non-empty array");
        }
        if (ops.size() > maxOperations) {
            throw new InvalidInputException("ops must not contain more than " + maxOperations + " operations");
        }
        List<DiagramOperation> parsed = new ArrayList<>(ops.size());
        for (int i = 0; i < ops.size(); i++) {
            parsed.add(parse(ops.get(i), i));
        }
        return parsed;
    }

    /** Đọc thao tác thứ {@code index} của lô (dùng trong thông báo lỗi). */
    static DiagramOperation parse(JsonNode json, int index) {
        if (json == null || !json.isObject()) {
            throw invalid(index, "must be an object");
        }
        JsonNode name = json.get("op");
        if (name == null || !name.isTextual()) {
            throw invalid(index, "\"op\" is required");
        }
        return switch (name.textValue()) {
            case "node.add" -> add(Kind.NODE, json, index);
            case "edge.add" -> add(Kind.EDGE, json, index);
            case "node.update" -> update(Kind.NODE, json, index);
            case "edge.update" -> update(Kind.EDGE, json, index);
            case "node.remove" -> remove(Kind.NODE, json, index);
            case "edge.remove" -> remove(Kind.EDGE, json, index);
            default -> throw invalid(index, "unknown op \"" + name.textValue() + "\"");
        };
    }

    private static Add add(Kind kind, JsonNode json, int index) {
        onlyFields(json, index, "op", kind.toString());
        JsonNode element = json.get(kind.toString());
        if (element == null || !element.isObject()) {
            throw invalid(index, "\"" + kind + "\" must be an object");
        }
        requireId(element.get("id"), index, kind + ".id");
        if (kind == Kind.EDGE) {
            requireId(element.get("source"), index, "edge.source");
            requireId(element.get("target"), index, "edge.target");
        }
        return new Add(kind, (ObjectNode) element);
    }

    private static Update update(Kind kind, JsonNode json, int index) {
        onlyFields(json, index, "op", "id", "set", "unset");
        String id = requireId(json.get("id"), index, "id");
        JsonNode set = json.get("set");
        if (set != null && !set.isObject()) {
            throw invalid(index, "\"set\" must be an object");
        }
        JsonNode unset = json.get("unset");
        if (unset != null && !unset.isArray()) {
            throw invalid(index, "\"unset\" must be an array of field names");
        }
        ObjectNode fields = set == null ? JsonNodeFactory.instance.objectNode() : (ObjectNode) set;
        Set<String> removed = new LinkedHashSet<>();
        if (unset != null) {
            for (JsonNode field : unset) {
                if (!field.isTextual() || field.textValue().isEmpty()) {
                    throw invalid(index, "\"unset\" must be an array of field names");
                }
                removed.add(field.textValue());
            }
        }
        if (fields.isEmpty() && removed.isEmpty()) {
            throw invalid(index, "\"set\" or \"unset\" must change at least one field");
        }
        if (fields.has("id") || removed.contains("id")) {
            throw invalid(index, "the id of an element cannot change");
        }
        if (kind == Kind.EDGE) {
            // Đầu nối của edge cố định như id: nối lại thì xóa edge rồi thêm edge mới. Nhờ vậy edge.update giao hoán
            // với node.remove (đổi đầu nối sang node đang bị xóa sẽ cho kết quả khác nhau tùy thứ tự)
            for (String endpoint : List.of("source", "target")) {
                if (fields.has(endpoint) || removed.contains(endpoint)) {
                    throw invalid(index, "the " + endpoint + " of an edge cannot change, remove the edge and add a "
                            + "new one");
                }
            }
        }
        for (Iterator<String> names = fields.fieldNames(); names.hasNext(); ) {
            String field = names.next();
            if (removed.contains(field)) {
                throw invalid(index, "field \"" + field + "\" is both set and unset");
            }
        }
        return new Update(kind, id, fields, List.copyOf(removed));
    }

    private static Remove remove(Kind kind, JsonNode json, int index) {
        onlyFields(json, index, "op", "id");
        return new Remove(kind, requireId(json.get("id"), index, "id"));
    }

    private static void onlyFields(JsonNode json, int index, String... allowed) {
        Set<String> names = Set.of(allowed);
        for (Iterator<String> fields = json.fieldNames(); fields.hasNext(); ) {
            String field = fields.next();
            if (!names.contains(field)) {
                throw invalid(index, "unexpected field \"" + field + "\"");
            }
        }
    }

    private static String requireId(JsonNode id, int index, String field) {
        if (id == null || !id.isTextual() || id.textValue().isBlank()) {
            throw invalid(index, "\"" + field + "\" must be a non-empty string");
        }
        if (id.textValue().length() > MAX_ID_LENGTH) {
            throw invalid(index, "\"" + field + "\" must not exceed " + MAX_ID_LENGTH + " characters");
        }
        return id.textValue();
    }

    private static InvalidInputException invalid(int index, String problem) {
        return new InvalidInputException("ops[" + index + "]: " + problem);
    }
}

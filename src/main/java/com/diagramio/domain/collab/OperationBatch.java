package com.diagramio.domain.collab;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/**
 * Các thao tác đã áp của một lần PATCH, dạng mảng JSON (B8). Cùng một chuỗi được ghi vào {@code diagram_ops}, gửi
 * trong sự kiện và trả cho {@code GET ops?since=}, nên client nhận ở đâu cũng áp ra cùng kết quả.
 */
public final class OperationBatch {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String json;

    private OperationBatch(String json) {
        this.json = json;
    }

    public static OperationBatch of(List<DiagramOperation> operations) {
        ArrayNode array = JsonNodeFactory.instance.arrayNode(operations.size());
        operations.forEach(operation -> array.add(operation.toJson()));
        return new OperationBatch(array.toString());
    }

    /** Lô đã ghi trong CSDL (đã được kiểm tra lúc áp). */
    public static OperationBatch fromStorage(String json) {
        return new OperationBatch(Objects.requireNonNull(json, "stored operations must not be null"));
    }

    public String json() {
        return json;
    }

    /** Số byte UTF-8 của chuỗi JSON. */
    public int bytes() {
        return json.getBytes(StandardCharsets.UTF_8).length;
    }

    /** Đọc lại thành thao tác (client, test). */
    public List<DiagramOperation> operations() {
        try {
            return DiagramOperation.parseAll(MAPPER.readTree(json), Integer.MAX_VALUE);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored operations are not valid JSON", e);
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof OperationBatch batch && json.equals(batch.json);
    }

    @Override
    public int hashCode() {
        return json.hashCode();
    }

    @Override
    public String toString() {
        return json;
    }
}

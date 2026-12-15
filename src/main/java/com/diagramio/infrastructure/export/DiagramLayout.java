package com.diagramio.infrastructure.export;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bố cục để vẽ một sơ đồ: hộp của từng node và đường nối giữa chúng, đã dời sao cho góc trên trái là lề. Dùng chung
 * cho SVG, PNG và PDF nên ba định dạng vẽ ra cùng một hình.
 *
 * <p>Node lấy {@code x}, {@code y}, {@code width}, {@code height} nếu có; thiếu tọa độ thì xếp lưới bên dưới các node
 * đã có tọa độ, thiếu kích thước thì tính theo số dòng. Nội dung một node: tên ({@code label}, không có thì
 * {@code name}, rồi {@code id}), loại, các dòng thuộc tính ({@code attributes}) và phương thức ({@code methods}) của
 * ERD và UML. Edge nối {@code source} với {@code target}; edge trỏ tới node không có thì bị bỏ qua.
 */
final class DiagramLayout {

    static final double MARGIN = 24;
    static final double HEADER = 28;
    static final double LINE = 18;
    static final double DEFAULT_WIDTH = 180;
    static final int MAX_LINES = 30;
    private static final double GAP = 40;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    record Box(String id, String title, String type, List<String> lines, double x, double y, double width,
               double height) {

        double centerX() {
            return x + width / 2;
        }

        double centerY() {
            return y + height / 2;
        }
    }

    /** Đường nối từ cạnh hộp này tới cạnh hộp kia (đã cắt ở viền hộp), kèm nhãn nếu có. */
    record Link(double x1, double y1, double x2, double y2, String label) {
    }

    private final List<Box> boxes;
    private final List<Link> links;
    private final double width;
    private final double height;

    private DiagramLayout(List<Box> boxes, List<Link> links, double width, double height) {
        this.boxes = boxes;
        this.links = links;
        this.width = width;
        this.height = height;
    }

    List<Box> boxes() {
        return boxes;
    }

    List<Link> links() {
        return links;
    }

    double width() {
        return width;
    }

    double height() {
        return height;
    }

    static DiagramLayout of(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("diagram data is not valid JSON", e);
        }
        List<Box> raw = new ArrayList<>();
        List<Integer> unplaced = new ArrayList<>();
        int index = 0;
        for (JsonNode node : root.path("nodes")) {
            List<String> lines = lines(node);
            double w = positive(node.path("width"), DEFAULT_WIDTH);
            double h = positive(node.path("height"), HEADER + 8 + LINE * lines.size());
            boolean placed = node.path("x").isNumber() && node.path("y").isNumber();
            raw.add(new Box(text(node.path("id"), "n" + index), title(node, index), text(node.path("type"), ""), lines,
                    placed ? node.path("x").asDouble() : 0, placed ? node.path("y").asDouble() : 0, w, h));
            if (!placed) {
                unplaced.add(index);
            }
            index++;
        }
        placeOnGrid(raw, unplaced);

        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (Box b : raw) {
            minX = Math.min(minX, b.x());
            minY = Math.min(minY, b.y());
            maxX = Math.max(maxX, b.x() + b.width());
            maxY = Math.max(maxY, b.y() + b.height());
        }
        if (raw.isEmpty()) {
            minX = minY = 0;
            maxX = DEFAULT_WIDTH;
            maxY = HEADER;
        }
        // Dời mọi hộp để góc trên trái là lề
        List<Box> boxes = new ArrayList<>(raw.size());
        Map<String, Box> byId = new HashMap<>();
        for (Box b : raw) {
            Box moved = new Box(b.id(), b.title(), b.type(), b.lines(), b.x() - minX + MARGIN, b.y() - minY + MARGIN,
                    b.width(), b.height());
            boxes.add(moved);
            byId.putIfAbsent(moved.id(), moved);
        }
        List<Link> links = new ArrayList<>();
        for (JsonNode edge : root.path("edges")) {
            Box from = byId.get(text(edge.path("source"), null));
            Box to = byId.get(text(edge.path("target"), null));
            if (from == null || to == null || from == to) {
                continue;
            }
            double[] start = border(from, to.centerX(), to.centerY());
            double[] end = border(to, from.centerX(), from.centerY());
            links.add(new Link(start[0], start[1], end[0], end[1], text(edge.path("label"), "")));
        }
        return new DiagramLayout(boxes, links, maxX - minX + 2 * MARGIN, maxY - minY + 2 * MARGIN);
    }

    /** Node thiếu tọa độ: lưới gần vuông, ngay dưới các node đã có tọa độ. */
    private static void placeOnGrid(List<Box> boxes, List<Integer> unplaced) {
        if (unplaced.isEmpty()) {
            return;
        }
        boolean[] missing = new boolean[boxes.size()];
        unplaced.forEach(i -> missing[i] = true);
        double top = 0;
        double left = 0;
        boolean anyPlaced = false;
        for (int i = 0; i < boxes.size(); i++) {
            if (!missing[i]) {
                Box b = boxes.get(i);
                top = anyPlaced ? Math.max(top, b.y() + b.height()) : b.y() + b.height();
                left = anyPlaced ? Math.min(left, b.x()) : b.x();
                anyPlaced = true;
            }
        }
        if (anyPlaced) {
            top += GAP;
        }
        int columns = (int) Math.ceil(Math.sqrt(unplaced.size()));
        double cellWidth = 0;
        double cellHeight = 0;
        for (int i : unplaced) {
            cellWidth = Math.max(cellWidth, boxes.get(i).width());
            cellHeight = Math.max(cellHeight, boxes.get(i).height());
        }
        for (int k = 0; k < unplaced.size(); k++) {
            int i = unplaced.get(k);
            Box b = boxes.get(i);
            boxes.set(i, new Box(b.id(), b.title(), b.type(), b.lines(), left + (k % columns) * (cellWidth + GAP),
                    top + (k / columns) * (cellHeight + GAP), b.width(), b.height()));
        }
    }

    /** Điểm trên viền hộp, trên đường từ tâm hộp tới (towardX, towardY). */
    private static double[] border(Box box, double towardX, double towardY) {
        double cx = box.centerX();
        double cy = box.centerY();
        double dx = towardX - cx;
        double dy = towardY - cy;
        if (dx == 0 && dy == 0) {
            return new double[]{cx, cy};
        }
        double scaleX = dx == 0 ? Double.MAX_VALUE : (box.width() / 2) / Math.abs(dx);
        double scaleY = dy == 0 ? Double.MAX_VALUE : (box.height() / 2) / Math.abs(dy);
        double t = Math.min(1, Math.min(scaleX, scaleY));
        return new double[]{cx + dx * t, cy + dy * t};
    }

    private static List<String> lines(JsonNode node) {
        List<String> lines = new ArrayList<>();
        for (JsonNode attribute : node.path("attributes")) {
            if (attribute.isObject()) {
                StringBuilder line = new StringBuilder(text(attribute.path("visibility"), ""));
                line.append(text(attribute.path("name"), "?"));
                String type = text(attribute.path("type"), "");
                if (!type.isEmpty()) {
                    line.append(": ").append(type);
                }
                if (attribute.path("pk").asBoolean(false)) {
                    line.append("  PK");
                }
                lines.add(line.toString());
            } else {
                lines.add(attribute.asText());
            }
        }
        for (JsonNode method : node.path("methods")) {
            if (method.isObject()) {
                List<String> params = new ArrayList<>();
                method.path("params").forEach(p -> params.add(p.asText()));
                String returns = text(method.path("returns"), "");
                lines.add(text(method.path("visibility"), "") + text(method.path("name"), "?") + "("
                        + String.join(", ", params) + ")" + (returns.isEmpty() ? "" : ": " + returns));
            } else {
                lines.add(method.asText());
            }
        }
        if (lines.size() > MAX_LINES) {
            int hidden = lines.size() - (MAX_LINES - 1);
            lines = new ArrayList<>(lines.subList(0, MAX_LINES - 1));
            lines.add("… " + hidden + " more");
        }
        return lines;
    }

    private static String title(JsonNode node, int index) {
        String label = text(node.path("label"), "");
        if (label.isEmpty()) {
            label = text(node.path("name"), "");
        }
        return label.isEmpty() ? text(node.path("id"), "n" + index) : label;
    }

    private static String text(JsonNode value, String fallback) {
        return value.isValueNode() && !value.isNull() ? value.asText() : fallback;
    }

    private static double positive(JsonNode value, double fallback) {
        return value.isNumber() && value.asDouble() > 0 ? value.asDouble() : fallback;
    }
}

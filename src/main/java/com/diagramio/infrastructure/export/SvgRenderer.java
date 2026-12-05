package com.diagramio.infrastructure.export;

import com.diagramio.domain.export.ExportSource;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Dựng SVG từ bố cục của sơ đồ, không cần thư viện ngoài: mỗi node là một hộp có tên, loại và các dòng thuộc tính,
 * mỗi edge là một đường có mũi tên và nhãn. Chữ dài quá chiều rộng hộp bị cắt bớt; ký tự đặc biệt của XML được thay
 * bằng thực thể, ký tự điều khiển (không hợp lệ trong XML) bị bỏ.
 */
final class SvgRenderer {

    /** Bề rộng trung bình một ký tự ở cỡ chữ 12 (sans-serif), dùng để ước lượng chỗ cắt chữ. */
    private static final double CHAR_WIDTH = 7;

    byte[] render(ExportSource source) {
        DiagramLayout layout = DiagramLayout.of(source.data().json());
        StringBuilder svg = new StringBuilder(64 + layout.boxes().size() * 400);
        svg.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(num(layout.width()))
                .append("\" height=\"").append(num(layout.height())).append("\" viewBox=\"0 0 ")
                .append(num(layout.width())).append(' ').append(num(layout.height()))
                .append("\" font-family=\"sans-serif\" font-size=\"12\">\n")
                .append("<title>").append(escape(source.title())).append(" (v").append(source.version())
                .append(")</title>\n")
                .append("<defs><marker id=\"arrow\" viewBox=\"0 0 10 10\" refX=\"10\" refY=\"5\" markerWidth=\"8\"")
                .append(" markerHeight=\"8\" orient=\"auto-start-reverse\"><path d=\"M0,0 L10,5 L0,10 z\"")
                .append(" fill=\"#555\"/></marker></defs>\n")
                .append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>\n");

        svg.append("<g stroke=\"#555\" stroke-width=\"1.2\">\n");
        for (DiagramLayout.Link link : layout.links()) {
            svg.append("<line x1=\"").append(num(link.x1())).append("\" y1=\"").append(num(link.y1()))
                    .append("\" x2=\"").append(num(link.x2())).append("\" y2=\"").append(num(link.y2()))
                    .append("\" marker-end=\"url(#arrow)\"/>\n");
        }
        svg.append("</g>\n<g fill=\"#333\" font-size=\"11\" text-anchor=\"middle\">\n");
        for (DiagramLayout.Link link : layout.links()) {
            if (!link.label().isEmpty()) {
                svg.append("<text x=\"").append(num((link.x1() + link.x2()) / 2)).append("\" y=\"")
                        .append(num((link.y1() + link.y2()) / 2 - 4)).append("\">")
                        .append(escape(fit(link.label(), 160))).append("</text>\n");
            }
        }
        svg.append("</g>\n");

        for (DiagramLayout.Box box : layout.boxes()) {
            String x = num(box.x());
            svg.append("<g>")
                    .append("<rect x=\"").append(x).append("\" y=\"").append(num(box.y()))
                    .append("\" width=\"").append(num(box.width())).append("\" height=\"").append(num(box.height()))
                    .append("\" rx=\"4\" fill=\"#ffffff\" stroke=\"#2a5d9f\" stroke-width=\"1.5\"/>")
                    .append("<rect x=\"").append(x).append("\" y=\"").append(num(box.y()))
                    .append("\" width=\"").append(num(box.width())).append("\" height=\"")
                    .append(num(DiagramLayout.HEADER)).append("\" rx=\"4\" fill=\"#dce8f7\" stroke=\"#2a5d9f\"")
                    .append(" stroke-width=\"1.5\"/>")
                    .append("<text x=\"").append(num(box.centerX())).append("\" y=\"").append(num(box.y() + 18))
                    .append("\" text-anchor=\"middle\" font-weight=\"bold\">")
                    .append(escape(fit(box.title(), box.width()))).append("</text>");
            double lineY = box.y() + DiagramLayout.HEADER + 15;
            for (String line : box.lines()) {
                if (lineY > box.y() + box.height() - 3) {
                    break;
                }
                svg.append("<text x=\"").append(num(box.x() + 8)).append("\" y=\"").append(num(lineY)).append("\">")
                        .append(escape(fit(line, box.width() - 8))).append("</text>");
                lineY += DiagramLayout.LINE;
            }
            svg.append("</g>\n");
        }
        svg.append("</svg>\n");
        return svg.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Cắt chữ cho vừa bề rộng (ước lượng), thêm dấu "…" khi bị cắt. */
    static String fit(String text, double width) {
        int max = (int) Math.max(1, (width - 12) / CHAR_WIDTH);
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, Math.max(0, max - 1))) + "…";
    }

    static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> {
                    // XML 1.0 chỉ cho phép tab, xuống dòng và ký tự từ 0x20 (trừ 0xFFFE, 0xFFFF và nửa cặp
                    // surrogate đứng lẻ)
                    if (c == '\t' || c == '\n' || c == '\r'
                            || (c >= 0x20 && c != 0xFFFE && c != 0xFFFF && (c < 0xD800 || c > 0xDFFF))) {
                        out.appendCodePoint(c);
                    }
                }
            }
        });
        return out.toString();
    }

    private static String num(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : String.format(Locale.ROOT, "%.1f", value);
    }
}

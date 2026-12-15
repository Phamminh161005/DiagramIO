package com.diagramio.infrastructure.export;

import com.diagramio.domain.export.ExportSource;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

/**
 * Vẽ bố cục của sơ đồ thành ảnh (Java2D), dùng cho PNG và PDF. Ảnh có trần kích thước: sơ đồ lớn (tới 2 MB, vài nghìn
 * node) bị thu nhỏ cho vừa {@code maxSide} điểm ảnh mỗi chiều và {@code maxPixels} điểm ảnh tổng cộng, để một lần vẽ
 * không dùng quá vài chục MB bộ nhớ; sơ đồ nhỏ được phóng 2 lần cho nét. Chữ nhỏ hơn 4 điểm ảnh (sau khi thu nhỏ)
 * không đọc được nên không vẽ, chỉ vẽ hộp và đường nối.
 */
final class RasterRenderer {

    private static final Color BACKGROUND = Color.WHITE;
    private static final Color BORDER = new Color(0x2a5d9f);
    private static final Color HEADER = new Color(0xdce8f7);
    private static final Color EDGE = new Color(0x555555);
    private static final Color TEXT = new Color(0x222222);
    private static final double MAX_SCALE = 2;
    private static final double MIN_TEXT_PX = 4;

    private final int maxSide;
    private final long maxPixels;

    RasterRenderer(int maxSide, long maxPixels) {
        this.maxSide = maxSide;
        this.maxPixels = maxPixels;
    }

    BufferedImage render(ExportSource source) {
        DiagramLayout layout = DiagramLayout.of(source.data().json());
        double scale = scaleFor(layout.width(), layout.height());
        // Làm tròn xuống: không vượt trần, chỉ mất phần lẻ dưới một điểm ảnh của lề
        int width = Math.max(1, (int) Math.floor(layout.width() * scale));
        int height = Math.max(1, (int) Math.floor(layout.height() * scale));
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(BACKGROUND);
            g.fillRect(0, 0, width, height);
            g.scale(scale, scale);
            boolean text = 11 * scale >= MIN_TEXT_PX;
            drawLinks(g, layout, text);
            drawBoxes(g, layout, text);
        } finally {
            g.dispose();
        }
        return image;
    }

    /** Tỉ lệ vẽ: phóng tới 2 lần, nhưng không vượt trần cạnh và trần tổng số điểm ảnh. */
    double scaleFor(double width, double height) {
        double scale = Math.min(MAX_SCALE, maxSide / Math.max(width, height));
        double pixels = width * height * scale * scale;
        if (pixels > maxPixels) {
            scale *= Math.sqrt(maxPixels / pixels);
        }
        return scale;
    }

    private static void drawLinks(Graphics2D g, DiagramLayout layout, boolean text) {
        g.setColor(EDGE);
        g.setStroke(new BasicStroke(1.2f));
        Font labelFont = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
        g.setFont(labelFont);
        FontMetrics metrics = g.getFontMetrics();
        for (DiagramLayout.Link link : layout.links()) {
            g.draw(new Line2D.Double(link.x1(), link.y1(), link.x2(), link.y2()));
            drawArrowHead(g, link);
            if (text && !link.label().isEmpty()) {
                String label = fit(link.label(), 160, metrics);
                g.drawString(label, (float) ((link.x1() + link.x2()) / 2 - metrics.stringWidth(label) / 2.0),
                        (float) ((link.y1() + link.y2()) / 2 - 4));
            }
        }
    }

    private static void drawArrowHead(Graphics2D g, DiagramLayout.Link link) {
        double angle = Math.atan2(link.y2() - link.y1(), link.x2() - link.x1());
        double size = 8;
        Path2D.Double head = new Path2D.Double();
        head.moveTo(link.x2(), link.y2());
        head.lineTo(link.x2() - size * Math.cos(angle - Math.PI / 7), link.y2() - size * Math.sin(angle - Math.PI / 7));
        head.lineTo(link.x2() - size * Math.cos(angle + Math.PI / 7), link.y2() - size * Math.sin(angle + Math.PI / 7));
        head.closePath();
        g.fill(head);
    }

    private static void drawBoxes(Graphics2D g, DiagramLayout layout, boolean text) {
        Font titleFont = new Font(Font.SANS_SERIF, Font.BOLD, 12);
        Font lineFont = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
        FontMetrics titleMetrics = g.getFontMetrics(titleFont);
        FontMetrics lineMetrics = g.getFontMetrics(lineFont);
        g.setStroke(new BasicStroke(1.5f));
        for (DiagramLayout.Box box : layout.boxes()) {
            RoundRectangle2D.Double body = new RoundRectangle2D.Double(box.x(), box.y(), box.width(), box.height(), 8, 8);
            RoundRectangle2D.Double header = new RoundRectangle2D.Double(box.x(), box.y(), box.width(),
                    Math.min(DiagramLayout.HEADER, box.height()), 8, 8);
            g.setColor(BACKGROUND);
            g.fill(body);
            g.setColor(HEADER);
            g.fill(header);
            g.setColor(BORDER);
            g.draw(body);
            g.draw(header);
            if (!text) {
                continue;
            }
            g.setColor(TEXT);
            g.setFont(titleFont);
            String title = fit(box.title(), box.width() - 8, titleMetrics);
            g.drawString(title, (float) (box.centerX() - titleMetrics.stringWidth(title) / 2.0), (float) (box.y() + 18));
            g.setFont(lineFont);
            double lineY = box.y() + DiagramLayout.HEADER + 15;
            for (String line : box.lines()) {
                if (lineY > box.y() + box.height() - 3) {
                    break;
                }
                g.drawString(fit(line, box.width() - 14, lineMetrics), (float) (box.x() + 8), (float) lineY);
                lineY += DiagramLayout.LINE;
            }
        }
    }

    /** Cắt chữ cho vừa bề rộng (đo bằng font thật), thêm dấu "…" khi bị cắt. */
    private static String fit(String text, double width, FontMetrics metrics) {
        // Một nhãn rất dài (dữ liệu tới 2 MB) không được làm vòng cắt dưới đây chạy lâu: hộp rộng nhất cũng không
        // chứa nổi 256 ký tự
        if (text.length() > 256) {
            text = text.substring(0, Character.isHighSurrogate(text.charAt(255)) ? 255 : 256);
        }
        if (metrics.stringWidth(text) <= width) {
            return text;
        }
        int end = text.length();
        while (end > 0 && metrics.stringWidth(text.substring(0, end) + "…") > width) {
            end = text.offsetByCodePoints(end, -1);
        }
        return text.substring(0, end) + "…";
    }
}

package com.diagramio.infrastructure.export;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.export.ExportFormat;
import com.diagramio.domain.export.ExportSource;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

class FormatRendererTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final FormatRenderer renderer = new FormatRenderer(4096, 16_777_216L);

    @Test
    void svgIsWellFormedXmlWithOneBoxPerNodeAndOneLinePerEdge() throws Exception {
        byte[] svg = renderer.render(ExportFormat.SVG, source(erd(12)));

        Document document = parseXml(svg);
        assertThat(document.getDocumentElement().getTagName()).isEqualTo("svg");
        // Mỗi node hai hình chữ nhật (thân, đầu), cộng một hình nền
        assertThat(document.getElementsByTagName("rect").getLength()).isEqualTo(12 * 2 + 1);
        assertThat(document.getElementsByTagName("line").getLength()).isEqualTo(11);
        String text = new String(svg, StandardCharsets.UTF_8);
        assertThat(text).contains("Customer0").contains("id: uuid  PK").contains("owns");
    }

    @Test
    void svgEscapesMarkupAndDropsCharactersXmlCannotHold() throws Exception {
        String data = """
                {"nodes":[{"id":"a","label":"<script>&\\"x\\"'\\u0001","x":0,"y":0,"attributes":["a < b"]}],
                 "edges":[]}""";

        byte[] svg = renderer.render(ExportFormat.SVG, source(data));

        Document document = parseXml(svg);   // ném lỗi nếu XML không hợp lệ
        String text = new String(svg, StandardCharsets.UTF_8);
        assertThat(text).doesNotContain("<script>").contains("&lt;script&gt;&amp;&quot;x&quot;&apos;")
                .contains("a &lt; b").doesNotContain("\u0001");
        assertThat(document.getElementsByTagName("text").getLength()).isEqualTo(2);
    }

    @Test
    void nodesWithoutCoordinatesAreLaidOutOnAGridWithoutOverlap() {
        String data = """
                {"nodes":[{"id":"a","label":"A"},{"id":"b","label":"B"},{"id":"c","label":"C"},{"id":"d","label":"D"}],
                 "edges":[{"source":"a","target":"d"},{"source":"a","target":"missing"}]}""";

        DiagramLayout layout = DiagramLayout.of(data);

        assertThat(layout.boxes()).hasSize(4);
        for (DiagramLayout.Box one : layout.boxes()) {
            for (DiagramLayout.Box other : layout.boxes()) {
                if (one != other) {
                    boolean apart = one.x() + one.width() <= other.x() || other.x() + other.width() <= one.x()
                            || one.y() + one.height() <= other.y() || other.y() + other.height() <= one.y();
                    assertThat(apart).as("%s and %s overlap", one.id(), other.id()).isTrue();
                }
            }
        }
        // Edge tới node không có bị bỏ qua
        assertThat(layout.links()).hasSize(1);
    }

    @Test
    void emptyDiagramStillRenders() throws Exception {
        String empty = DiagramData.EMPTY.json();

        assertThat(parseXml(renderer.render(ExportFormat.SVG, source(empty))).getDocumentElement().getTagName())
                .isEqualTo("svg");
        assertThat(ImageIO.read(new ByteArrayInputStream(renderer.render(ExportFormat.PNG, source(empty)))))
                .isNotNull();
    }

    @Test
    void pngIsAValidImageScaledUpForSmallDiagrams() throws Exception {
        byte[] png = renderer.render(ExportFormat.PNG, source(erd(3)));

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        DiagramLayout layout = DiagramLayout.of(erd(3));
        assertThat(image.getWidth()).isEqualTo((int) Math.floor(layout.width() * 2));
        assertThat(image.getHeight()).isEqualTo((int) Math.floor(layout.height() * 2));
        // Có vẽ gì đó (không phải ảnh trắng)
        assertThat(image.getRGB((int) (layout.boxes().get(0).x() * 2), (int) (layout.boxes().get(0).y() * 2 + 30)))
                .isNotEqualTo(0xFFFFFFFF);
    }

    @Test
    void largeDiagramsAreShrunkToTheImageLimits() throws Exception {
        FormatRenderer small = new FormatRenderer(1000, 300_000L);

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(small.render(ExportFormat.PNG, source(erd(400)))));

        assertThat(Math.max(image.getWidth(), image.getHeight())).isLessThanOrEqualTo(1000);
        assertThat((long) image.getWidth() * image.getHeight()).isLessThanOrEqualTo(300_000L);
    }

    @Test
    void pdfHasOnePageWithTheDiagramImage() throws Exception {
        byte[] pdf = renderer.render(ExportFormat.PDF, source(erd(5)));

        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument document = Loader.loadPDF(pdf)) {
            assertThat(document.getNumberOfPages()).isEqualTo(1);
            assertThat(document.getPage(0).getResources().getXObjectNames()).hasSize(1);
        }
    }

    @Test
    void jsonCarriesTitleTypeVersionAndTheStoredDataUnchanged() throws Exception {
        String data = erd(2);

        JsonNode json = JSON.readTree(renderer.render(ExportFormat.JSON, source(data)));

        assertThat(json.path("title").asText()).isEqualTo("Shop \"ERD\" – bản 1");
        assertThat(json.path("diagramType").asText()).isEqualTo("ERD");
        assertThat(json.path("version").asInt()).isEqualTo(7);
        assertThat(json.path("data")).isEqualTo(JSON.readTree(data));
    }

    private static ExportSource source(String data) {
        return new ExportSource(UUID.randomUUID(), 7, "Shop \"ERD\" – bản 1", DiagramType.ERD,
                DiagramData.fromStorage(data));
    }

    /** Sơ đồ ERD giống dữ liệu đo (bench/seed/gen.py): lưới 20 cột, mỗi node vài thuộc tính, edge nối cây. */
    static String erd(int nodes) {
        StringBuilder json = new StringBuilder("{\"nodes\":[");
        for (int i = 0; i < nodes; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"id\":\"n").append(i).append("\",\"type\":\"entity\",\"label\":\"Customer").append(i)
                    .append("\",\"x\":").append((i % 20) * 240).append(",\"y\":").append((i / 20) * 200)
                    .append(",\"width\":200,\"height\":106,\"attributes\":[{\"name\":\"id\",\"type\":\"uuid\",")
                    .append("\"pk\":true},{\"name\":\"email\",\"type\":\"text\"}]}");
        }
        json.append("],\"edges\":[");
        for (int i = 1; i < nodes; i++) {
            if (i > 1) {
                json.append(',');
            }
            json.append("{\"id\":\"e").append(i).append("\",\"source\":\"n").append(i - 1).append("\",\"target\":\"n")
                    .append(i).append("\",\"label\":\"owns\"}");
        }
        return json.append("]}").toString();
    }

    private static Document parseXml(byte[] xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }
}

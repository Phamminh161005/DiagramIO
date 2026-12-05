package com.diagramio.infrastructure.export;

import com.diagramio.domain.export.DiagramRenderer;
import com.diagramio.domain.export.ExportFormat;
import com.diagramio.domain.export.ExportSource;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/**
 * Vẽ sơ đồ theo định dạng (B6, ADR-0008):
 * <ul>
 *   <li>SVG: dựng thẳng từ bố cục ({@link SvgRenderer}), vector, nhẹ;</li>
 *   <li>PNG: Java2D ({@link RasterRenderer}) rồi nén PNG bằng ImageIO;</li>
 *   <li>PDF: một trang chứa ảnh của PNG (PDFBox, nén không mất dữ liệu). Không vẽ vector để khỏi nhúng font: font
 *       chuẩn của PDF không có chữ tiếng Việt;</li>
 *   <li>JSON: tên, loại, version và nội dung sơ đồ đúng như đã lưu.</li>
 * </ul>
 * PNG và PDF là phần tốn CPU (nén ảnh lớn); vì vậy chúng chạy trong worker ở bản bất đồng bộ.
 */
public final class FormatRenderer implements DiagramRenderer {

    /** 72 điểm (point) của PDF mỗi inch; ảnh coi như 96 điểm ảnh mỗi inch như màn hình. */
    private static final float POINTS_PER_PIXEL = 72f / 96f;

    private final SvgRenderer svg = new SvgRenderer();
    private final RasterRenderer raster;
    private final JsonFactory json = new JsonFactory();

    public FormatRenderer(int maxImageSide, long maxImagePixels) {
        this.raster = new RasterRenderer(maxImageSide, maxImagePixels);
    }

    @Override
    public byte[] render(ExportFormat format, ExportSource source) {
        try {
            return switch (format) {
                case SVG -> svg.render(source);
                case PNG -> png(raster.render(source));
                case PDF -> pdf(raster.render(source));
                case JSON -> json(source);
            };
        } catch (IOException e) {
            throw new UncheckedIOException("could not write " + format.extension(), e);
        }
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(image.getWidth() * image.getHeight() / 8 + 1024);
        if (!ImageIO.write(image, "png", out)) {
            throw new IllegalStateException("no PNG writer available");
        }
        return out.toByteArray();
    }

    private static byte[] pdf(BufferedImage image) throws IOException {
        try (PDDocument document = new PDDocument()) {
            float width = image.getWidth() * POINTS_PER_PIXEL;
            float height = image.getHeight() * POINTS_PER_PIXEL;
            PDPage page = new PDPage(new PDRectangle(width, height));
            document.addPage(page);
            PDImageXObject picture = LosslessFactory.createFromImage(document, image);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(picture, 0, 0, width, height);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private byte[] json(ExportSource source) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(source.data().json().length() + 256);
        try (JsonGenerator generator = json.createGenerator(out)) {
            generator.writeStartObject();
            generator.writeStringField("title", source.title());
            generator.writeStringField("diagramType", source.diagramType().name());
            generator.writeNumberField("version", source.version());
            generator.writeFieldName("data");
            generator.writeRawValue(source.data().json());
            generator.writeEndObject();
        }
        return out.toByteArray();
    }
}

package com.diagramio.domain.export;

import com.diagramio.domain.exception.InvalidInputException;
import java.util.Locale;

/** Định dạng xuất sơ đồ (B6, ADR-0008). Tên trong API là chữ thường: svg, png, pdf, json. */
public enum ExportFormat {
    SVG("image/svg+xml", "svg"),
    PNG("image/png", "png"),
    PDF("application/pdf", "pdf"),
    JSON("application/json", "json");

    private final String contentType;
    private final String extension;

    ExportFormat(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    /** Đọc tên định dạng từ request; tên lạ thì 400. */
    public static ExportFormat parse(String value) {
        if (value != null) {
            for (ExportFormat format : values()) {
                if (format.extension.equals(value.trim().toLowerCase(Locale.ROOT))) {
                    return format;
                }
            }
        }
        throw new InvalidInputException("format must be one of svg, png, pdf, json");
    }

    public String contentType() {
        return contentType;
    }

    /** Phần mở rộng của file, cũng là tên của định dạng trong API và trong CSDL. */
    public String extension() {
        return extension;
    }
}

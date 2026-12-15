package com.diagramio.domain.export;

/**
 * File đã xuất: nội dung và tên gợi ý khi tải về ({@code <tên sơ đồ>-v<version>.<đuôi>}). Tên bỏ các ký tự không hợp
 * lệ trong tên file (đường dẫn, ký tự điều khiển), giữ chữ có dấu.
 */
public record ExportFile(String fileName, ExportFormat format, byte[] content) {

    private static final int MAX_NAME_LENGTH = 80;

    public static ExportFile of(String title, int version, ExportFormat format, byte[] content) {
        return new ExportFile(fileName(title, version, format), format, content);
    }

    static String fileName(String title, int version, ExportFormat format) {
        StringBuilder base = new StringBuilder();
        if (title != null) {
            title.codePoints().forEach(c -> {
                if (Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.') {
                    base.appendCodePoint(c);
                } else if (Character.isWhitespace(c) && base.length() > 0 && base.charAt(base.length() - 1) != '-') {
                    base.append('-');
                }
            });
        }
        String name = base.toString().replaceAll("^[.\\-]+|[.\\-]+$", "");
        if (name.isEmpty()) {
            name = "diagram";
        }
        if (name.codePointCount(0, name.length()) > MAX_NAME_LENGTH) {
            name = name.substring(0, name.offsetByCodePoints(0, MAX_NAME_LENGTH));
        }
        return name + "-v" + version + "." + format.extension();
    }
}

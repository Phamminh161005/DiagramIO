package com.diagramio.domain.export;

import java.util.Locale;

/**
 * Vòng đời một yêu cầu xuất: chờ trong hàng đợi, đang vẽ, xong (có file), hoặc thất bại sau số lần thử tối đa
 * (đóng vai dead-letter). Job đang vẽ mà worker chết thì quá hạn giữ việc ({@code locked_until}) lại được lấy tiếp.
 */
public enum ExportStatus {
    QUEUED, RUNNING, DONE, FAILED;

    /** Tên trong API và trong CSDL (chữ thường). */
    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static ExportStatus fromValue(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }

    public boolean isFinished() {
        return this == DONE || this == FAILED;
    }
}

package com.diagramio.domain.exception;

/**
 * Dữ liệu từng có nhưng không còn giữ, ví dụ thao tác cũ hơn phần nhật ký được giữ lại (HTTP 410): client tải lại
 * toàn bộ thay vì bắt kịp từng phần.
 */
public class GoneException extends DomainException {

    public GoneException(String message) {
        super(message);
    }
}

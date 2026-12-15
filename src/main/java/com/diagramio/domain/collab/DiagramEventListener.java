package com.diagramio.domain.collab;

/** Nhận {@link DiagramEvent} trên instance này (từ chính nó hoặc instance khác), lần lượt theo thứ tự nhận. */
@FunctionalInterface
public interface DiagramEventListener {

    void onEvent(DiagramEvent event);
}

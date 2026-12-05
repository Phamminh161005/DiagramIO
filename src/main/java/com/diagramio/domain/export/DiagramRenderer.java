package com.diagramio.domain.export;

/** Vẽ một sơ đồ ra file theo định dạng (cài đặt ở tầng infrastructure: SVG, PNG, PDF, JSON). */
public interface DiagramRenderer {

    byte[] render(ExportFormat format, ExportSource source);
}

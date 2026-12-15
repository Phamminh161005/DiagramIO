package com.diagramio.domain.export;

import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramType;
import java.util.UUID;

/** Những gì renderer cần để vẽ một sơ đồ: tên, loại, version và nội dung tại một thời điểm. */
public record ExportSource(UUID diagramId, int version, String title, DiagramType diagramType, DiagramData data) {

    public static ExportSource of(Diagram diagram) {
        return new ExportSource(diagram.getId(), diagram.getVersion() == null ? 0 : diagram.getVersion(),
                diagram.getTitle(), diagram.getDiagramType(), diagram.getData());
    }
}

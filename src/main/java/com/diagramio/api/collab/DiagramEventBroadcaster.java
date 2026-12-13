package com.diagramio.api.collab;

import com.diagramio.api.collab.dto.DiagramEventMessage;
import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEvent.AccessChanged;
import com.diagramio.domain.collab.DiagramEvent.ContentReplaced;
import com.diagramio.domain.collab.DiagramEvent.Deleted;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import com.diagramio.domain.collab.DiagramEventListener;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

/**
 * Gửi sự kiện của một sơ đồ tới topic của nó (B8); broker STOMP chuyển tới mọi phiên đã SUBSCRIBE. Quyền của từng phiên
 * đã được kiểm tra trước đó (lúc SUBSCRIBE, và lại trước sự kiện này nếu cần).
 */
public class DiagramEventBroadcaster implements DiagramEventListener {

    private final SimpMessageSendingOperations messaging;
    private final String topicPrefix;

    /** @param topicPrefix tiền tố topic của một sơ đồ, ví dụ {@code /topic/diagrams/} */
    public DiagramEventBroadcaster(SimpMessageSendingOperations messaging, String topicPrefix) {
        this.messaging = messaging;
        this.topicPrefix = topicPrefix;
    }

    @Override
    public void onEvent(DiagramEvent event) {
        DiagramEventMessage message = switch (event) {
            case OperationsApplied applied -> new DiagramEventMessage("ops", applied.diagramId(), applied.version(),
                    applied.ops() == null ? null : applied.ops().json(), applied.actorId(), applied.clientId());
            case ContentReplaced replaced -> new DiagramEventMessage("replaced", replaced.diagramId(),
                    replaced.version(), null, null, null);
            case Deleted deleted -> new DiagramEventMessage("deleted", deleted.diagramId(), null, null, null, null);
            // Chỉ dùng để kiểm tra lại quyền của các phiên, không gửi cho client
            case AccessChanged changed -> null;
        };
        if (message != null) {
            messaging.convertAndSend(topicPrefix + event.diagramId(), message);
        }
    }
}

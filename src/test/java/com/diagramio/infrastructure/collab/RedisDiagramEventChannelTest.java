package com.diagramio.infrastructure.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEvent.AccessChanged;
import com.diagramio.domain.collab.DiagramEvent.ContentReplaced;
import com.diagramio.domain.collab.DiagramEvent.Deleted;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import com.diagramio.domain.collab.OperationBatch;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;

class RedisDiagramEventChannelTest {

    private static final UUID DIAGRAM = UUID.randomUUID();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static RedisDiagramEventChannel channel() {
        return new RedisDiagramEventChannel(mock(RedisConnectionFactory.class), MAPPER, Duration.ofSeconds(1),
                new SimpleMeterRegistry());
    }

    private final RedisDiagramEventChannel a = channel();
    private final RedisDiagramEventChannel b = channel();

    @Test
    void everyEventCrossesToAnotherInstanceUnchanged() {
        OperationBatch ops = OperationBatch.fromStorage(
                "[{\"op\":\"node.update\",\"id\":\"n1\",\"set\":{\"x\":1.50,\"label\":\"Đơn hàng\"}}]");
        List<DiagramEvent> events = List.of(
                new OperationsApplied(DIAGRAM, 7, ops, UUID.randomUUID(), "tab-1"),
                new OperationsApplied(DIAGRAM, 8, null, null, null),
                new ContentReplaced(DIAGRAM, 9),
                new Deleted(DIAGRAM),
                new AccessChanged(DIAGRAM));

        for (DiagramEvent event : events) {
            assertThat(b.decode(a.encode(event))).isEqualTo(event);
        }
        // Lô thao tác đi nguyên văn: mọi instance gửi cho client đúng chuỗi đã ghi
        OperationsApplied crossed = (OperationsApplied) b.decode(a.encode(events.get(0)));
        assertThat(crossed.ops().json()).isEqualTo(ops.json());
    }

    @Test
    void ownMessagesAreIgnored() {
        assertThat(a.decode(a.encode(new AccessChanged(DIAGRAM)))).isNull();
    }

    @Test
    void unreadableOrIncompleteMessagesAreIgnored() {
        for (String body : List.of("not json", "{}", "{\"origin\":\"x\",\"type\":\"ops\",\"diagramId\":\"" + DIAGRAM
                + "\"}", "{\"origin\":\"x\",\"type\":\"replaced\",\"diagramId\":\"" + DIAGRAM + "\"}",
                "{\"origin\":\"x\",\"type\":\"other\",\"diagramId\":\"" + DIAGRAM + "\"}",
                "{\"origin\":\"x\",\"type\":\"deleted\"}")) {
            assertThat(b.decode(body.getBytes(StandardCharsets.UTF_8))).as(body).isNull();
        }
    }
}

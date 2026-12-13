package com.diagramio.infrastructure.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEvent.AccessChanged;
import com.diagramio.domain.collab.DiagramEvent.ContentReplaced;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class DiagramEventBusTest {

    private static final UUID DIAGRAM = UUID.randomUUID();

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private DiagramEventBus bus;

    @AfterEach
    void tearDown() {
        if (bus != null) {
            bus.stop();
        }
    }

    private DiagramEventBus start(RedisDiagramEventChannel remote, int queueSize) {
        bus = new DiagramEventBus(remote, queueSize, registry);
        bus.start();
        return bus;
    }

    private double count(String result) {
        return registry.find("diagramio.collab.events").tag("result", result).counter().count();
    }

    private static ContentReplaced replaced(int version) {
        return new ContentReplaced(DIAGRAM, version);
    }

    @Test
    void everyEventReachesEveryListenerInOrderOnOneThread() throws Exception {
        start(null, 1000);
        List<String> log = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(200);
        bus.addListener(event -> log.add("first " + ((ContentReplaced) event).version() + " "
                + Thread.currentThread().getName()));
        bus.addListener(event -> {
            log.add("second " + ((ContentReplaced) event).version());
            done.countDown();
        });

        for (int v = 1; v <= 200; v++) {
            bus.publish(replaced(v));
        }

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        List<String> expected = new ArrayList<>();
        for (int v = 1; v <= 200; v++) {
            expected.add("first " + v + " diagram-events");
            expected.add("second " + v);
        }
        assertThat(log).containsExactlyElementsOf(expected);
        assertThat(count("published")).isEqualTo(200);
    }

    @Test
    void aFailingListenerDoesNotStopTheOthersOrLaterEvents() throws Exception {
        start(null, 10);
        CountDownLatch done = new CountDownLatch(2);
        bus.addListener(event -> {
            throw new IllegalStateException("boom");
        });
        bus.addListener(event -> done.countDown());

        bus.publish(replaced(1));
        bus.publish(replaced(2));

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void whenTheQueueIsFullEventsAreDroppedAndPublishNeverBlocks() throws Exception {
        start(null, 1);
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<DiagramEvent> delivered = new CopyOnWriteArrayList<>();
        bus.addListener(event -> {
            busy.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            delivered.add(event);
        });

        bus.publish(replaced(1));   // đang giao, luồng giao bận
        assertThat(busy.await(5, TimeUnit.SECONDS)).isTrue();
        bus.publish(replaced(2));   // chờ trong hàng đợi (1 chỗ)
        long start = System.nanoTime();
        bus.publish(replaced(3));
        bus.publish(replaced(4));
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(1000);
        release.countDown();

        bus.stop();
        assertThat(delivered).containsExactly(replaced(1), replaced(2));
        assertThat(count("dropped")).isEqualTo(2);
    }

    @Test
    void ownEventsGoToRedisAndEventsFromRedisDoNotGoBack() throws Exception {
        RedisDiagramEventChannel remote = mock(RedisDiagramEventChannel.class);
        start(remote, 10);
        verify(remote).start(any());
        CountDownLatch done = new CountDownLatch(2);
        bus.addListener(event -> done.countDown());
        AccessChanged mine = new AccessChanged(DIAGRAM);
        AccessChanged theirs = new AccessChanged(UUID.randomUUID());

        bus.publish(mine);
        bus.receive(theirs);

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        verify(remote).publish(mine);
        verify(remote, never()).publish(theirs);
        assertThat(count("published")).isEqualTo(1);
        assertThat(count("received")).isEqualTo(1);

        bus.stop();
        verify(remote).stop();
        assertThat(bus.isRunning()).isFalse();
    }

    @Test
    void publishingAfterStopIsHarmless() {
        start(null, 10);
        bus.addListener(event -> { });
        bus.stop();

        bus.publish(replaced(1));

        assertThat(count("dropped")).isEqualTo(1);
    }
}

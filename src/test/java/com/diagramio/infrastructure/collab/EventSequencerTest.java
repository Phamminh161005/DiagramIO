package com.diagramio.infrastructure.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEvent.AccessChanged;
import com.diagramio.domain.collab.DiagramEvent.ContentReplaced;
import com.diagramio.domain.collab.DiagramEvent.Deleted;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EventSequencerTest {

    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();
    private static final long WAIT = TimeUnit.MILLISECONDS.toNanos(100);
    private static final long IDLE = TimeUnit.SECONDS.toNanos(60);
    /** Đồng hồ đơn điệu có thể âm: mọi phép so sánh phải dùng hiệu, không so trực tiếp. */
    private static final long T0 = -TimeUnit.DAYS.toNanos(1);

    private final List<DiagramEvent> delivered = new ArrayList<>();
    private int held;
    private int late;
    private int missed;

    private EventSequencer sequencer(long wait) {
        return new EventSequencer(wait, IDLE, delivered::add, new EventSequencer.Observer() {
            @Override
            public void held() {
                held++;
            }

            @Override
            public void late() {
                late++;
            }

            @Override
            public void missed(int versions) {
                missed += versions;
            }
        });
    }

    private static OperationsApplied ops(UUID diagram, int version) {
        return new OperationsApplied(diagram, version, null, null, null);
    }

    private static long at(long millis) {
        return T0 + TimeUnit.MILLISECONDS.toNanos(millis);
    }

    @Test
    void eventsInVersionOrderAreDeliveredAtOnce() {
        EventSequencer sequencer = sequencer(WAIT);

        sequencer.accept(ops(A, 5), at(0));
        sequencer.accept(ops(A, 6), at(1));
        sequencer.accept(new ContentReplaced(A, 7), at(2));
        sequencer.accept(ops(A, 8), at(3));

        assertThat(delivered).containsExactly(ops(A, 5), ops(A, 6), new ContentReplaced(A, 7), ops(A, 8));
        assertThat(sequencer.nextDeadline()).isEqualTo(EventSequencer.NO_DEADLINE);
        assertThat(held + late + missed).isZero();
    }

    @Test
    void anEarlyEventWaitsForItsPredecessorAndFollowsIt() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));

        sequencer.accept(ops(A, 3), at(10));   // v2 còn trên đường qua Redis
        assertThat(delivered).containsExactly(ops(A, 1));
        assertThat(sequencer.nextDeadline()).isEqualTo(at(110));

        sequencer.accept(ops(A, 2), at(12));
        assertThat(delivered).containsExactly(ops(A, 1), ops(A, 2), ops(A, 3));
        assertThat(sequencer.nextDeadline()).isEqualTo(EventSequencer.NO_DEADLINE);
        assertThat(held).isEqualTo(1);
        assertThat(late + missed).isZero();
    }

    @Test
    void aVersionThatNeverArrivesIsSkippedAfterTheWaitAndDroppedIfItComesLater() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));
        sequencer.accept(ops(A, 3), at(0));
        sequencer.accept(ops(A, 4), at(5));

        sequencer.expire(at(99));
        assertThat(delivered).containsExactly(ops(A, 1));

        sequencer.expire(at(100));
        assertThat(delivered).containsExactly(ops(A, 1), ops(A, 3), ops(A, 4));
        assertThat(missed).isEqualTo(1);

        sequencer.accept(ops(A, 2), at(150));   // tới quá muộn: client đã thấy hụt và bắt kịp
        assertThat(delivered).hasSize(3);
        assertThat(late).isEqualTo(1);
    }

    @Test
    void everyHeldEventWaitsAtMostTheWaitFromItsOwnArrival() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));
        sequencer.accept(ops(A, 3), at(0));
        sequencer.accept(ops(A, 6), at(80));

        sequencer.accept(ops(A, 2), at(50));
        assertThat(delivered).containsExactly(ops(A, 1), ops(A, 2), ops(A, 3));
        assertThat(sequencer.nextDeadline()).isEqualTo(at(180));   // 6 chờ tính từ lúc nó tới, không từ lúc 3 tới

        sequencer.expire(at(150));
        sequencer.accept(ops(A, 4), at(160));
        assertThat(delivered).containsExactly(ops(A, 1), ops(A, 2), ops(A, 3), ops(A, 4));

        sequencer.expire(at(180));
        assertThat(delivered).containsExactly(ops(A, 1), ops(A, 2), ops(A, 3), ops(A, 4), ops(A, 6));
        assertThat(missed).isEqualTo(1);   // chỉ version 5
    }

    @Test
    void duplicatesAndVersionsAlreadyDeliveredAreDropped() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));
        sequencer.accept(ops(A, 1), at(1));
        sequencer.accept(ops(A, 3), at(2));
        sequencer.accept(ops(A, 3), at(3));

        assertThat(delivered).containsExactly(ops(A, 1));
        assertThat(late).isEqualTo(2);
        assertThat(held).isEqualTo(1);
    }

    @Test
    void diagramsAreSequencedIndependently() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));
        sequencer.accept(ops(A, 3), at(1));

        sequencer.accept(ops(B, 7), at(2));
        sequencer.accept(ops(B, 8), at(3));

        assertThat(delivered).containsExactly(ops(A, 1), ops(B, 7), ops(B, 8));
    }

    @Test
    void accessChangesAreNeverHeld() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));
        sequencer.accept(ops(A, 3), at(1));

        sequencer.accept(new AccessChanged(A), at(2));

        assertThat(delivered).containsExactly(ops(A, 1), new AccessChanged(A));
    }

    @Test
    void afterADeleteHeldAndLaterEventsOfThatDiagramAreDropped() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));
        sequencer.accept(ops(A, 3), at(1));

        sequencer.accept(new Deleted(A), at(2));
        sequencer.accept(ops(A, 2), at(3));
        sequencer.expire(at(500));

        assertThat(delivered).containsExactly(ops(A, 1), new Deleted(A));
        assertThat(sequencer.nextDeadline()).isEqualTo(EventSequencer.NO_DEADLINE);
        assertThat(late).isEqualTo(1);
    }

    @Test
    void aDeleteOfAnUnseenDiagramStillBlocksItsLateEvents() {
        EventSequencer sequencer = sequencer(WAIT);

        sequencer.accept(new Deleted(A), at(0));
        sequencer.accept(ops(A, 9), at(1));   // PATCH ở instance khác, sự kiện tới sau lệnh xóa

        assertThat(delivered).containsExactly(new Deleted(A));
    }

    @Test
    void zeroWaitDeliversInArrivalOrder() {
        EventSequencer sequencer = sequencer(0);

        sequencer.accept(ops(A, 2), at(0));
        sequencer.accept(ops(A, 1), at(1));

        assertThat(delivered).containsExactly(ops(A, 2), ops(A, 1));
        assertThat(sequencer.trackedDiagrams()).isZero();
    }

    @Test
    void idleDiagramsAreForgottenAndTheirNextEventIsDeliveredAtOnce() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));
        sequencer.accept(ops(B, 1), at(1));
        assertThat(sequencer.trackedDiagrams()).isEqualTo(2);

        long later = TimeUnit.NANOSECONDS.toMillis(IDLE) + 5_000;
        sequencer.accept(ops(B, 2), at(later));

        assertThat(sequencer.trackedDiagrams()).isEqualTo(1);
        sequencer.accept(ops(A, 5), at(later + 1));
        assertThat(delivered).endsWith(ops(A, 5));
    }

    @Test
    void aDiagramStillHoldingEventsIsNeverForgotten() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));
        sequencer.accept(ops(A, 3), at(0));

        long later = TimeUnit.NANOSECONDS.toMillis(IDLE) + 5_000;
        sequencer.accept(ops(B, 1), at(1));
        sequencer.accept(ops(B, 2), at(later));

        assertThat(sequencer.trackedDiagrams()).isEqualTo(2);
    }

    @Test
    void tooManyHeldEventsStopTheWaitAtOnce() {
        EventSequencer sequencer = sequencer(WAIT);
        sequencer.accept(ops(A, 1), at(0));

        for (int v = 3; v <= EventSequencer.MAX_HELD + 3; v++) {
            sequencer.accept(ops(A, v), at(1));
        }

        assertThat(delivered).hasSize(EventSequencer.MAX_HELD + 2);
        assertThat(delivered.getLast()).isEqualTo(ops(A, EventSequencer.MAX_HELD + 3));
        assertThat(missed).isEqualTo(1);
        assertThat(sequencer.nextDeadline()).isEqualTo(EventSequencer.NO_DEADLINE);
    }

    @Test
    void waitMustBeShorterThanTheIdleTime() {
        assertThatThrownBy(() -> new EventSequencer(-1, IDLE, delivered::add, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EventSequencer(IDLE, IDLE, delivered::add, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

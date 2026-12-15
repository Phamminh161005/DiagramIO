package com.diagramio.infrastructure.collab;

import com.diagramio.domain.collab.DiagramEvent;
import com.diagramio.domain.collab.DiagramEvent.AccessChanged;
import com.diagramio.domain.collab.DiagramEvent.ContentReplaced;
import com.diagramio.domain.collab.DiagramEvent.Deleted;
import com.diagramio.domain.collab.DiagramEvent.OperationsApplied;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Giao các sự kiện có version của từng sơ đồ theo đúng thứ tự version cho các phiên của instance này (B8, ADR-0010
 * mục 4).
 *
 * <p>Vì sao cần: một instance giao thẳng sự kiện của chính nó, còn sự kiện của instance khác đi vòng qua Redis. Hai lần
 * PATCH nối tiếp trên hai instance (version {@code v} ở A, {@code v + 1} ở B) nên tới phiên nối vào B theo thứ tự
 * {@code v + 1} rồi {@code v}. Phiên {@code b8} đo được 0,01% lần giao như vậy ở 3 instance; client nào cũng phải gọi
 * {@code ops?since=} cho mỗi lần dù không mất gì.
 *
 * <p>Cách làm, cho mỗi sơ đồ:
 * <ul>
 *   <li>Sự kiện {@code version = last + 1} được giao ngay, kéo theo các sự kiện đang chờ nối tiếp nó.</li>
 *   <li>Sự kiện tới sớm (thiếu version trước) được giữ lại, lâu nhất {@code wait} kể từ lúc tới. Hết hạn mà version
 *       trước chưa tới (mất thật: Redis lỗi, hàng đợi đầy) thì giao tiếp, bỏ qua chỗ hụt: client thấy hụt và bắt kịp
 *       như trước.</li>
 *   <li>Sự kiện có version không lớn hơn version đã giao (tới sau khi đã bỏ chờ, hoặc trùng) bị bỏ: client đã bắt
 *       kịp qua {@code ops?since=}.</li>
 *   <li>Sự kiện đầu tiên của một sơ đồ (hoặc sau {@code idle} không có sự kiện) được giao ngay: chưa biết version trước
 *       nó là gì.</li>
 *   <li>{@code Deleted} và {@code AccessChanged} không có version, được giao ngay. Sau {@code Deleted}, mọi sự kiện có
 *       version còn tới của sơ đồ đó bị bỏ.</li>
 * </ul>
 *
 * <p>Sự kiện có version không bao giờ bị giữ lâu hơn {@code wait}; khi không có gì sai thứ tự thì không thêm độ trễ
 * nào. Không an toàn đa luồng: chỉ luồng giao của {@link DiagramEventBus} dùng nó.
 */
final class EventSequencer {

    /** Không có hạn chờ nào. */
    static final long NO_DEADLINE = Long.MAX_VALUE;

    /** Giữ quá chừng này sự kiện cho một sơ đồ thì thôi chờ ngay (bảo vệ bộ nhớ khi một version mất hẳn). */
    static final int MAX_HELD = 1024;

    private static final int DELETED = Integer.MAX_VALUE;
    private static final long SWEEP_INTERVAL_NANOS = 1_000_000_000L;

    /** Các bộ đếm, để {@link DiagramEventBus} đưa ra Micrometer. */
    interface Observer {
        /** Một sự kiện tới sớm và phải chờ version trước nó. */
        void held();

        /** Một sự kiện bị bỏ vì đã giao version mới hơn (tới quá muộn, hoặc trùng). */
        void late();

        /** Hết hạn chờ: {@code versions} version không tới, phiên sẽ thấy hụt và bắt kịp. */
        void missed(int versions);
    }

    private record Pending(DiagramEvent event, long arrivedAt) {
    }

    private static final class Stream {
        int last;
        long touched;
        TreeMap<Integer, Pending> held;
        long deadline = NO_DEADLINE;

        Stream(int last, long touched) {
            this.last = last;
            this.touched = touched;
        }

        boolean holding() {
            return held != null && !held.isEmpty();
        }
    }

    private final long waitNanos;
    private final long idleNanos;
    private final Consumer<DiagramEvent> deliver;
    private final Observer observer;
    private final Map<UUID, Stream> streams = new HashMap<>();
    /** Các sơ đồ đang giữ sự kiện: chỉ duyệt chúng khi tìm hạn chờ. */
    private final Set<UUID> waiting = new LinkedHashSet<>();
    private boolean sweepArmed;
    private long nextSweep;

    /**
     * @param waitNanos thời gian lâu nhất một sự kiện chờ version trước nó; 0 thì giao ngay mọi sự kiện như lúc tới
     * @param idleNanos sơ đồ không có sự kiện quá chừng này thì quên version đã giao (sự kiện kế tiếp là "đầu tiên")
     */
    EventSequencer(long waitNanos, long idleNanos, Consumer<DiagramEvent> deliver, Observer observer) {
        if (waitNanos < 0 || idleNanos <= waitNanos) {
            throw new IllegalArgumentException("need 0 <= wait < idle");
        }
        this.waitNanos = waitNanos;
        this.idleNanos = idleNanos;
        this.deliver = deliver;
        this.observer = observer;
    }

    /** Nhận một sự kiện lúc {@code now} (nano giây, đồng hồ đơn điệu); giao ngay những gì đã đủ thứ tự. */
    void accept(DiagramEvent event, long now) {
        if (waitNanos == 0) {
            deliver.accept(event);
            return;
        }
        switch (event) {
            case OperationsApplied applied -> versioned(applied.diagramId(), applied.version(), event, now);
            case ContentReplaced replaced -> versioned(replaced.diagramId(), replaced.version(), event, now);
            case Deleted deleted -> {
                Stream stream = streams.computeIfAbsent(deleted.diagramId(), id -> new Stream(DELETED, now));
                stream.last = DELETED;
                stream.touched = now;
                stream.held = null;
                stream.deadline = NO_DEADLINE;
                waiting.remove(deleted.diagramId());
                deliver.accept(event);
            }
            case AccessChanged changed -> deliver.accept(changed);
        }
        sweep(now);
    }

    private void versioned(UUID diagramId, int version, DiagramEvent event, long now) {
        Stream stream = streams.get(diagramId);
        if (stream == null) {
            streams.put(diagramId, new Stream(version, now));
            deliver.accept(event);
            return;
        }
        stream.touched = now;
        if (version <= stream.last) {
            observer.late();
            return;
        }
        if (version == stream.last + 1) {
            stream.last = version;
            deliver.accept(event);
            drain(diagramId, stream);
            return;
        }
        if (stream.held == null) {
            stream.held = new TreeMap<>();
        }
        if (stream.held.putIfAbsent(version, new Pending(event, now)) != null) {
            observer.late();
            return;
        }
        observer.held();
        if (stream.deadline == NO_DEADLINE) {
            stream.deadline = now + waitNanos;
            waiting.add(diagramId);
        }
        if (stream.held.size() > MAX_HELD) {
            giveUpFirstGap(diagramId, stream);
        }
    }

    /** Giao các sự kiện đang chờ nối tiếp {@code last}; đặt lại hạn chờ theo sự kiện chờ sớm nhất còn lại. */
    private void drain(UUID diagramId, Stream stream) {
        while (stream.holding() && stream.held.firstKey() == stream.last + 1) {
            Pending next = stream.held.pollFirstEntry().getValue();
            stream.last++;
            deliver.accept(next.event());
        }
        if (stream.holding()) {
            stream.deadline = stream.held.firstEntry().getValue().arrivedAt() + waitNanos;
        } else {
            stream.held = null;
            stream.deadline = NO_DEADLINE;
            waiting.remove(diagramId);
        }
    }

    /** Thôi chờ chỗ hụt đầu tiên: bỏ qua các version thiếu, giao sự kiện chờ sớm nhất và những gì nối tiếp nó. */
    private void giveUpFirstGap(UUID diagramId, Stream stream) {
        int first = stream.held.firstKey();
        observer.missed(first - stream.last - 1);
        stream.last = first - 1;
        drain(diagramId, stream);
    }

    /** Giao các sự kiện đã chờ hết hạn lúc {@code now}. */
    void expire(long now) {
        if (waiting.isEmpty()) {
            return;
        }
        for (UUID diagramId : waiting.toArray(new UUID[0])) {
            Stream stream = streams.get(diagramId);
            while (stream.holding() && now - stream.deadline >= 0) {
                giveUpFirstGap(diagramId, stream);
            }
        }
    }

    /** Hạn chờ sớm nhất (nano giây), {@link #NO_DEADLINE} nếu không giữ sự kiện nào. */
    long nextDeadline() {
        long next = NO_DEADLINE;
        for (UUID diagramId : waiting) {
            next = Math.min(next, streams.get(diagramId).deadline);
        }
        return next;
    }

    /** Quên các sơ đồ lâu không có sự kiện, để bộ nhớ không lớn mãi; chạy nhiều nhất mỗi giây một lần. */
    private void sweep(long now) {
        if (!sweepArmed) {
            sweepArmed = true;
            nextSweep = now + SWEEP_INTERVAL_NANOS;
            return;
        }
        if (now - nextSweep < 0) {
            return;
        }
        nextSweep = now + SWEEP_INTERVAL_NANOS;
        Iterator<Stream> it = streams.values().iterator();
        while (it.hasNext()) {
            Stream stream = it.next();
            if (!stream.holding() && now - stream.touched > idleNanos) {
                it.remove();
            }
        }
    }

    /** Số sơ đồ đang được theo dõi thứ tự (test). */
    int trackedDiagrams() {
        return streams.size();
    }
}

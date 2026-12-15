package com.diagramio.e2e;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * Client STOMP 1.2 tối thiểu trên {@link java.net.http.WebSocket}, cho test cộng tác (B8). Viết tay thay vì dùng
 * client STOMP của Spring để test thấy đúng các khung server gửi (ERROR kèm {@code status}, RECEIPT, mã đóng), như
 * một client bất kỳ (trình duyệt, k6) thấy.
 *
 * <p>Khung nhận được vào hộp thư; {@link #await} lấy ra khung đầu tiên khớp, các khung khác ở lại.
 */
final class StompTestClient implements AutoCloseable {

    static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    /** Một khung STOMP đã nhận. */
    record Frame(String command, Map<String, String> headers, String body) {

        String header(String name) {
            return headers.get(name);
        }

        JsonNode json() {
            try {
                return JSON.readTree(body);
            } catch (Exception e) {
                throw new AssertionError("frame body is not JSON: " + this, e);
            }
        }

        boolean is(String expected) {
            return expected.equals(command);
        }

        @Override
        public String toString() {
            return command + headers + (body.isEmpty() ? "" : " " + body);
        }
    }

    private final List<Frame> inbox = new ArrayList<>();
    private final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private final AtomicInteger counter = new AtomicInteger();
    private final WebSocket socket;

    private StompTestClient(URI uri) {
        this.socket = HTTP.newWebSocketBuilder().connectTimeout(TIMEOUT).buildAsync(uri, new Listener())
                .orTimeout(TIMEOUT.toSeconds(), TimeUnit.SECONDS).join();
    }

    /** Mở WebSocket tới {@code /api/v1/ws} của instance ở {@code port} (chưa gửi CONNECT). */
    static StompTestClient open(int port) {
        return new StompTestClient(URI.create("ws://localhost:" + port + "/api/v1/ws"));
    }

    /** Mở và CONNECT với các header cho trước (Authorization, X-Share-Token); lỗi nếu server không trả CONNECTED. */
    static StompTestClient connected(int port, Map<String, String> headers) {
        return connected(URI.create("ws://localhost:" + port + "/api/v1/ws"), headers);
    }

    /** Như {@link #connected(int, Map)} với địa chỉ đầy đủ (qua Nginx). */
    static StompTestClient connected(URI uri, Map<String, String> headers) {
        StompTestClient client = new StompTestClient(uri);
        Frame reply = client.connect(headers);
        if (!reply.is("CONNECTED")) {
            client.close();
            throw new AssertionError("CONNECT refused: " + reply);
        }
        return client;
    }

    /** CONNECT không heartbeat (test không cần, và khung heartbeat chỉ làm nhiễu). */
    Frame connect(Map<String, String> headers) {
        Map<String, String> all = new LinkedHashMap<>();
        all.put("accept-version", "1.2");
        all.put("host", "localhost");
        all.put("heart-beat", "0,0");
        all.putAll(headers);
        send("CONNECT", all, "");
        return await(f -> f.is("CONNECTED") || f.is("ERROR"));
    }

    /**
     * SUBSCRIBE kèm {@code receipt}; trả RECEIPT (server đã ghi nhận đăng ký, mọi sự kiện sau lúc này đều tới) hoặc
     * ERROR.
     */
    Frame subscribe(String destination) {
        return subscribe(destination, "sub-" + counter.incrementAndGet());
    }

    Frame subscribe(String destination, String subscriptionId) {
        String receipt = "r-" + counter.incrementAndGet();
        send("SUBSCRIBE", Map.of("id", subscriptionId, "destination", destination, "receipt", receipt), "");
        return await(f -> (f.is("RECEIPT") && receipt.equals(f.header("receipt-id"))) || f.is("ERROR"));
    }

    /** Theo dõi sơ đồ; lỗi nếu server từ chối. */
    void follow(String diagramId) {
        Frame reply = subscribe("/topic/diagrams/" + diagramId);
        if (!reply.is("RECEIPT")) {
            throw new AssertionError("SUBSCRIBE refused: " + reply);
        }
    }

    synchronized void send(String command, Map<String, String> headers, String body) {
        StringBuilder frame = new StringBuilder(command).append('\n');
        headers.forEach((name, value) -> frame.append(name).append(':').append(value).append('\n'));
        frame.append('\n').append(body).append('\0');
        socket.sendText(frame, true).orTimeout(TIMEOUT.toSeconds(), TimeUnit.SECONDS).join();
    }

    /** Khung đầu tiên khớp {@code match} (đã có hoặc tới trong {@link #TIMEOUT}), lấy ra khỏi hộp thư. */
    Frame await(Predicate<Frame> match) {
        return await(match, TIMEOUT);
    }

    synchronized Frame await(Predicate<Frame> match, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            for (Iterator<Frame> it = inbox.iterator(); it.hasNext(); ) {
                Frame frame = it.next();
                if (match.test(frame)) {
                    it.remove();
                    return frame;
                }
            }
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                throw new AssertionError("no matching frame within " + timeout + "; inbox=" + inbox + ", closed="
                        + closed.getNow(null));
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    /** Khung MESSAGE kế tiếp (sự kiện của sơ đồ), dạng JSON. */
    JsonNode nextEvent() {
        return await(f -> f.is("MESSAGE")).json();
    }

    /** Sự kiện kế tiếp có {@code type} cho trước; các sự kiện khác ở lại hộp thư. */
    JsonNode nextEvent(String type) {
        return await(f -> f.is("MESSAGE") && type.equals(f.json().path("type").asText())).json();
    }

    /** Các khung đang có trong hộp thư (không lấy ra). */
    synchronized List<Frame> pending() {
        return List.copyOf(inbox);
    }

    /** Chờ {@code quiet}, rồi trả mọi khung MESSAGE đã tới (lấy ra). */
    List<Frame> messagesAfter(Duration quiet) {
        try {
            Thread.sleep(quiet.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            List<Frame> messages = inbox.stream().filter(f -> f.is("MESSAGE")).toList();
            inbox.removeAll(messages);
            return messages;
        }
    }

    /**
     * Mã đóng WebSocket server gửi, chờ tối đa {@link #TIMEOUT}; 1006 (abnormal closure) nếu kết nối bị cắt không có
     * khung đóng (proxy đóng TCP).
     */
    int closeCode() {
        try {
            return closed.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new AssertionError("WebSocket not closed within " + TIMEOUT + "; inbox=" + pending());
        } catch (java.util.concurrent.ExecutionException e) {
            return 1006;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    boolean isClosed() {
        return closed.isDone();
    }

    @Override
    public void close() {
        if (!socket.isOutputClosed()) {
            try {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "").orTimeout(2, TimeUnit.SECONDS).join();
            } catch (RuntimeException e) {
                // phiên đã bị server đóng
            }
        }
        socket.abort();
    }

    private synchronized void deliver(Frame frame) {
        inbox.add(frame);
        notifyAll();
    }

    /** Một khung (không gồm NUL cuối); null nếu chỉ là heartbeat (dòng trống). */
    static Frame parse(String raw) {
        int start = 0;
        while (start < raw.length() && (raw.charAt(start) == '\n' || raw.charAt(start) == '\r')) {
            start++;
        }
        if (start == raw.length()) {
            return null;
        }
        String text = raw.substring(start).replace("\r\n", "\n");
        int headerEnd = text.indexOf("\n\n");
        String head = headerEnd < 0 ? text : text.substring(0, headerEnd);
        String body = headerEnd < 0 ? "" : text.substring(headerEnd + 2);
        String[] lines = head.split("\n");
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                // STOMP 1.2: header lặp lại thì lấy giá trị đầu
                headers.putIfAbsent(unescape(lines[i].substring(0, colon)), unescape(lines[i].substring(colon + 1)));
            }
        }
        return new Frame(lines[0], headers, body);
    }

    private static String unescape(String value) {
        if (value.indexOf('\\') < 0) {
            return value;
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(++i);
                out.append(switch (next) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 'c' -> ':';
                    default -> next;
                });
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private final class Listener implements WebSocket.Listener {

        private final StringBuilder buffer = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            int nul;
            while ((nul = buffer.indexOf("\0")) >= 0) {
                Frame frame = parse(buffer.substring(0, nul));
                buffer.delete(0, nul + 1);
                if (frame != null) {
                    deliver(frame);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            synchronized (StompTestClient.this) {
                StompTestClient.this.notifyAll();
            }
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.completeExceptionally(error);
        }
    }
}

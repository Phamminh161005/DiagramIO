package com.diagramio.e2e;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Proxy TCP cho test: chuyển byte hai chiều giữa client và một máy đích, mỗi đoạn tới chậm đúng {@code delay}. Thứ tự
 * byte mỗi chiều được giữ (một luồng ghi theo lịch cho mỗi chiều, các đoạn cùng độ trễ chạy theo thứ tự nhận). Dùng để
 * làm chậm đường tới Redis của một instance, như một instance bận hay ở xa trong phiên đo nhiều instance.
 */
final class DelayingTcpProxy implements AutoCloseable {

    private static final ThreadFactory DAEMON = runnable -> {
        Thread thread = new Thread(runnable, "delaying-proxy");
        thread.setDaemon(true);
        return thread;
    };

    private final ServerSocket server;
    private final String targetHost;
    private final int targetPort;
    private final long delayNanos;
    private final ExecutorService readers = Executors.newCachedThreadPool(DAEMON);
    private final List<ScheduledExecutorService> writers = new CopyOnWriteArrayList<>();
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    DelayingTcpProxy(String targetHost, int targetPort, Duration delay) throws IOException {
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.delayNanos = delay.toNanos();
        readers.execute(this::acceptLoop);
    }

    int port() {
        return server.getLocalPort();
    }

    private void acceptLoop() {
        while (!closed) {
            Socket client;
            try {
                client = server.accept();
            } catch (IOException e) {
                return;
            }
            try {
                Socket upstream = new Socket(targetHost, targetPort);
                client.setTcpNoDelay(true);
                upstream.setTcpNoDelay(true);
                sockets.add(client);
                sockets.add(upstream);
                pipe(client, upstream);
                pipe(upstream, client);
            } catch (IOException e) {
                closeQuietly(client);
            }
        }
    }

    private void pipe(Socket from, Socket to) {
        ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(DAEMON);
        writers.add(writer);
        readers.execute(() -> {
            byte[] buffer = new byte[16 * 1024];
            try {
                InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream();
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    byte[] chunk = Arrays.copyOf(buffer, read);
                    writer.schedule(() -> {
                        try {
                            out.write(chunk);
                            out.flush();
                        } catch (IOException e) {
                            closeQuietly(from);
                            closeQuietly(to);
                        }
                    }, delayNanos, TimeUnit.NANOSECONDS);
                }
            } catch (IOException e) {
                // Kết nối đóng
            }
            // Hết dữ liệu: đóng chiều kia sau khi các đoạn đã hẹn được ghi xong
            writer.schedule(() -> closeQuietly(to), delayNanos, TimeUnit.NANOSECONDS);
        });
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException e) {
            // bỏ qua
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException e) {
            // bỏ qua
        }
        sockets.forEach(DelayingTcpProxy::closeQuietly);
        writers.forEach(writer -> writer.shutdownNow());
        readers.shutdownNow();
    }
}

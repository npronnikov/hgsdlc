package ru.hgd.sdlc.adapters.internal.worker;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;

/**
 * HttpClient.ofInputStream releases the caller as soon as the headers arrive.
 * Close a stalled body to unblock its reader, including while reading an error response.
 */
final class WorkerLogBody extends FilterInputStream {
    private final long idleNanos;
    private final Thread watchdog;
    private volatile long lastProgress = System.nanoTime();
    private volatile boolean expired;

    WorkerLogBody(InputStream input, Duration idle) {
        super(input);
        idleNanos = idle.toNanos();
        watchdog = Thread.ofVirtual().name("worker-node-log-idle").start(this::watch);
    }

    private void watch() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                long remaining = idleNanos - (System.nanoTime() - lastProgress);
                if (remaining <= 0) {
                    expired = true;
                    in.close();
                    return;
                }
                Thread.sleep(Duration.ofNanos(remaining));
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // The request owner also closes the upstream body on exit.
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int count = super.read(buffer, offset, length);
        if (expired) {
            throw new SocketTimeoutException("Worker log stream idle timeout");
        }
        if (count > 0) {
            lastProgress = System.nanoTime();
        }
        return count;
    }

    void relayTo(OutputStream output) throws IOException {
        byte[] buffer = new byte[16 * 1024];
        int count;
        while ((count = read(buffer)) != -1) {
            output.write(buffer, 0, count);
            output.flush();
        }
    }

    @Override
    public void close() throws IOException {
        watchdog.interrupt();
        super.close();
    }
}

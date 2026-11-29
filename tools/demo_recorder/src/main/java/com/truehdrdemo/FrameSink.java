package com.truehdrdemo;

import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;

/** Background writer for raw rgb48le PQ frames. */
final class FrameSink {
    private static final byte[] END = new byte[0];
    private final ArrayBlockingQueue<byte[]> q = new ArrayBlockingQueue<>(4);
    private final Thread th;

    FrameSink(Path out) throws Exception {
        Files.createDirectories(out.toAbsolutePath().getParent());
        OutputStream os = new BufferedOutputStream(Files.newOutputStream(out), 1 << 20);
        th = new Thread(() -> {
            try (os) {
                for (byte[] b = q.take(); b != END; b = q.take()) os.write(b);
            } catch (Exception e) {
                Director.LOG.error("sink", e);
            }
        }, "demo-sink");
        th.start();
    }

    void submit(byte[] b) {
        try { q.put(b); } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    void close() {
        submit(END);
        try { th.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
    }
}

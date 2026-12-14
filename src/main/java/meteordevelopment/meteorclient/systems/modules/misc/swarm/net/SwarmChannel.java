/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * One full-duplex swarm connection: a reader thread and a writer thread over newline-delimited JSON.
 * Writes are queued (never block the game thread, never lose a frame the way the old single
 * {@code messageToSend} slot did). Frames are delivered to {@code onFrame} on the reader thread;
 * callers hop to the game thread themselves.
 */
public class SwarmChannel {
    private static final String POISON = "\u0000close";

    private final Socket socket;
    private final BlockingQueue<String> outbox = new LinkedBlockingQueue<>(4096);
    private final Thread reader, writer;
    private volatile boolean closed;
    private volatile long lastReceived = System.currentTimeMillis();
    private volatile Consumer<JsonObject> onFrame = f -> {};
    private volatile Consumer<String> onClose = r -> {};

    public SwarmChannel(Socket socket, String name) throws IOException {
        this.socket = socket;
        socket.setTcpNoDelay(true);
        socket.setKeepAlive(true);
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        Writer out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));

        reader = new Thread(() -> readLoop(in), "Swarm-Read-" + name);
        writer = new Thread(() -> writeLoop(out), "Swarm-Write-" + name);
        reader.setDaemon(true);
        writer.setDaemon(true);
    }

    public SwarmChannel onFrame(Consumer<JsonObject> handler) {
        this.onFrame = handler;
        return this;
    }

    public SwarmChannel onClose(Consumer<String> handler) {
        this.onClose = handler;
        return this;
    }

    public void start() {
        reader.start();
        writer.start();
    }

    private void readLoop(BufferedReader in) {
        String reason = "connection closed";
        try {
            StringBuilder line = new StringBuilder();
            int c;
            while (!closed && (c = in.read()) != -1) {
                if (c == '\n') {
                    String text = line.toString().trim();
                    line.setLength(0);
                    lastReceived = System.currentTimeMillis();
                    if (text.isEmpty() || text.charAt(0) != '{') continue;
                    JsonObject frame;
                    try {
                        frame = JsonParser.parseString(text).getAsJsonObject();
                    } catch (Exception e) {
                        continue; // malformed frame: skip, keep the link
                    }
                    try {
                        onFrame.accept(frame);
                    } catch (Exception e) {
                        // handler bugs must not kill the connection
                    }
                } else if (line.length() < SwarmProtocol.MAX_FRAME_CHARS) {
                    line.append((char) c);
                } else {
                    reason = "frame too large";
                    break;
                }
            }
        } catch (IOException e) {
            if (!closed) reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        close(reason);
    }

    private void writeLoop(Writer out) {
        try {
            while (!closed) {
                String msg = outbox.poll(1, TimeUnit.SECONDS);
                if (msg == null) continue;
                if (msg == POISON) break;
                out.write(msg);
                out.write('\n');
                // Batch whatever else is queued before flushing.
                String more;
                while ((more = outbox.poll()) != null && more != POISON) {
                    out.write(more);
                    out.write('\n');
                }
                out.flush();
                if (more == POISON) break;
            }
        } catch (IOException | InterruptedException e) {
            close(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /** Queue a frame. Returns false if the channel is closed or the outbox is full (slow/dead peer). */
    public boolean send(JsonObject frame) {
        if (closed) return false;
        boolean ok = outbox.offer(frame.toString());
        if (!ok) close("send queue overflow");
        return ok;
    }

    public void close(String reason) {
        if (closed) return;
        closed = true;
        outbox.offer(POISON);
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        try {
            onClose.accept(reason);
        } catch (Exception ignored) {
        }
    }

    public boolean isClosed() {
        return closed;
    }

    public long lastReceived() {
        return lastReceived;
    }

    public Socket socket() {
        return socket;
    }

    public String remoteAddress() {
        String ip = socket.getInetAddress().getHostAddress();
        if (ip.equals("127.0.0.1") || ip.equals("0:0:0:0:0:0:0:1")) ip = "localhost";
        return ip + ":" + socket.getPort();
    }
}

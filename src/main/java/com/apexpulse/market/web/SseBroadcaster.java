package com.apexpulse.market.web;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages active Server-Sent Events (SSE) HTTP streams for real-time market ticks and trade notifications.
 */
public class SseBroadcaster implements AutoCloseable {
    private final CopyOnWriteArrayList<SseClient> clients = new CopyOnWriteArrayList<>();

    public void register(HttpExchange exchange, String initialEventName, String initialJson) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache, no-transform");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.sendResponseHeaders(200, 0);

        SseClient client = new SseClient(exchange);
        clients.add(client);
        if (initialEventName != null && initialJson != null) {
            if (!client.send(initialEventName, initialJson)) {
                clients.remove(client);
                client.closeQuietly();
            }
        }
    }

    public void broadcast(String eventName, String jsonPayload) {
        if (clients.isEmpty()) {
            return;
        }
        for (SseClient client : clients) {
            if (!client.send(eventName, jsonPayload)) {
                clients.remove(client);
                client.closeQuietly();
            }
        }
    }

    public void sendKeepalive() {
        for (SseClient client : clients) {
            if (!client.sendComment("keepalive")) {
                clients.remove(client);
                client.closeQuietly();
            }
        }
    }

    public int clientCount() {
        return clients.size();
    }

    @Override
    public void close() {
        for (SseClient client : clients) {
            client.closeQuietly();
        }
        clients.clear();
    }

    private static final class SseClient {
        private final HttpExchange exchange;
        private final OutputStream out;
        private final Object writeLock = new Object();

        private SseClient(HttpExchange exchange) {
            this.exchange = exchange;
            this.out = exchange.getResponseBody();
        }

        private boolean send(String eventName, String jsonData) {
            String frame = "event: " + eventName + "\ndata: " + jsonData + "\n\n";
            return writeBytes(frame.getBytes(StandardCharsets.UTF_8));
        }

        private boolean sendComment(String text) {
            String frame = ": " + text + "\n\n";
            return writeBytes(frame.getBytes(StandardCharsets.UTF_8));
        }

        private boolean writeBytes(byte[] bytes) {
            synchronized (writeLock) {
                try {
                    out.write(bytes);
                    out.flush();
                    return true;
                } catch (IOException ex) {
                    return false;
                }
            }
        }

        private void closeQuietly() {
            try {
                out.close();
            } catch (IOException ignored) {
            }
            exchange.close();
        }
    }
}

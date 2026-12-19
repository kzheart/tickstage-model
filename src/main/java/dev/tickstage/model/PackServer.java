package dev.tickstage.model;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.*;

/** Optional transport. Never resolve a request path against the filesystem. */
final class PackServer implements AutoCloseable {
    private record Published(String path, Path zip) {}
    private volatile Published current;
    private final HttpServer server;
    private final ExecutorService workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.AbortPolicy());

    PackServer(String bind, int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(bind, port), 16);
        server.createContext("/", this::send);
        server.setExecutor(workers);
        server.start();
    }

    void publish(String sha1, Path file) {
        current = new Published("/" + sha1 + ".zip", file);
    }

    int port() { return server.getAddress().getPort(); }

    private void send(HttpExchange request) throws IOException {
        try (request) {
            Published pack = current;
            if (pack == null || !request.getRequestURI().getRawPath().equals(pack.path)) {
                request.sendResponseHeaders(404, -1);
                return;
            }
            boolean head = request.getRequestMethod().equals("HEAD");
            if (!head && !request.getRequestMethod().equals("GET")) {
                request.sendResponseHeaders(405, -1);
                return;
            }
            try (var in = Files.newInputStream(pack.zip)) {
                long length = Files.size(pack.zip);
                request.getResponseHeaders().set("Content-Type", "application/zip");
                request.getResponseHeaders().set("Content-Length", Long.toString(length));
                request.sendResponseHeaders(200, head ? -1 : length);
                if (!head) in.transferTo(request.getResponseBody());
            }
        }
    }

    @Override public void close() {
        server.stop(0);
        workers.shutdownNow();
    }
}

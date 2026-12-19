package dev.tickstage.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PackServerTest {
    @Test void onlyCurrentZip(@TempDir Path dir) throws Exception {
        Path zip = Files.writeString(dir.resolve("pack.zip"),"payload");
        try (var server = new PackServer("127.0.0.1",0); var client = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.port();
            server.publish("first",zip);
            var get = HttpRequest.newBuilder(URI.create(base + "/first.zip")).build();
            assertEquals("payload",client.send(get,HttpResponse.BodyHandlers.ofString()).body());
            server.publish("second",zip);
            assertEquals(404,client.send(get,HttpResponse.BodyHandlers.discarding()).statusCode());
            for (String path : new String[]{"/","/compiler.log","/../pack.zip","/second.zip/extra"}) {
                assertEquals(404,client.send(HttpRequest.newBuilder(URI.create(base+path)).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            }
        }
    }
}

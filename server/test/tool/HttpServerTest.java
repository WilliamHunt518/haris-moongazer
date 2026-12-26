package tool;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** One request gets one answer, on a connection that the client goes on using. */
class HttpServerTest {

    @Test
    void oneAnswerToEachRequest() throws Exception {
        assertEquals("hello|hello|", ask("/answers", 2, "hello"));
    }

    /** A handler that only reports a status still gets the default page. */
    @Test
    void aHandlerThatSentNothingGetsTheDefaultPage() throws Exception {
        assertEquals("200|", ask("/silent", 1, "<title>200 OK"));
    }

    private static String ask(String path, int times, String text) throws Exception {
        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        HttpServer server = new HttpServer(port);
        server.getVirtualHost(null).addContext("/answers", new HttpServer.ContextHandler() {
            @Override
            public int serve(HttpServer.Request req, HttpServer.Response resp) throws IOException {
                resp.send(200, "hello");
                return 200;
            }
        });
        server.getVirtualHost(null).addContext("/silent", new HttpServer.ContextHandler() {
            @Override
            public int serve(HttpServer.Request req, HttpServer.Response resp) {
                return 200;
            }
        });
        server.start();
        try (Socket s = new Socket("localhost", port)) {
            for (int i = 0; i < times; i++) {
                String last = i == times - 1 ? "Connection: close\r\n" : "";
                s.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: x\r\n" + last + "\r\n").getBytes(StandardCharsets.UTF_8));
            }
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            s.setSoTimeout(8000);
            s.getInputStream().transferTo(all);
            String[] answers = all.toString(StandardCharsets.UTF_8).split("HTTP/1.1 200 OK");
            StringBuilder out = new StringBuilder();
            for (int i = 1; i < answers.length; i++) out.append(answers[i].contains(text) ? text.replaceAll("<title>| OK", "") : "another").append('|');
            return out.toString();
        } finally {
            server.stop();
        }
    }
}

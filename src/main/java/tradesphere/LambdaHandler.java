package tradesphere;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class LambdaHandler implements RequestHandler<Map<String, Object>, Map<String, Object>> {
    private static final String LOCAL_API = "http://127.0.0.1:8080";
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private static final Set<String> FORWARDED_HEADERS = Set.of(
            "accept",
            "access-control-request-headers",
            "access-control-request-method",
            "content-type",
            "origin",
            "x-auth-token");

    @Override
    public Map<String, Object> handleRequest(Map<String, Object> event, Context context) {
        if (event == null) return response(400, "application/json", "{\"ok\":false,\"error\":\"Invalid event\"}");
        if (isScheduledEvent(event)) {
            RuntimeState.EXCHANGE.tick();
            return Map.<String, Object>of("ok", true);
        }

        Map<?, ?> requestContext = asMap(event.get("requestContext"));
        Map<?, ?> http = asMap(requestContext.get("http"));
        String method = string(http.get("method"), "");
        if (method.isBlank()) {
            return response(400, "application/json", "{\"ok\":false,\"error\":\"Unsupported event\"}");
        }

        try {
            return proxyRequest(event, method);
        } catch (IOException e) {
            System.err.println("Lambda HTTP adapter I/O failure: " + e.getClass().getSimpleName());
            return response(502, "application/json", "{\"ok\":false,\"error\":\"HTTP adapter failed\"}");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Lambda HTTP adapter interrupted");
            return response(502, "application/json", "{\"ok\":false,\"error\":\"HTTP adapter interrupted\"}");
        } catch (IllegalArgumentException e) {
            return response(400, "application/json", "{\"ok\":false,\"error\":\"Invalid HTTP event\"}");
        }
    }

    static boolean isScheduledEvent(Map<String, Object> event) {
        return "aws.events".equals(event.get("source"))
                || "Scheduled Event".equals(event.get("detail-type"));
    }

    private static Map<String, Object> proxyRequest(Map<String, Object> event, String method)
            throws IOException, InterruptedException {
        String path = string(event.get("rawPath"), "/");
        String query = string(event.get("rawQueryString"), "");
        URI uri = URI.create(LOCAL_API + path + (query.isEmpty() ? "" : "?" + query));
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(25));

        Map<?, ?> headers = asMap(event.get("headers"));
        for (Map.Entry<?, ?> header : headers.entrySet()) {
            String name = string(header.getKey(), "").toLowerCase(Locale.ROOT);
            if (FORWARDED_HEADERS.contains(name)) {
                request.header(name, string(header.getValue(), ""));
            }
        }

        byte[] body = requestBody(event);
        HttpRequest.BodyPublisher publisher = body.length == 0
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body);
        HttpResponse<byte[]> response = HTTP_CLIENT.send(
                request.method(method, publisher).build(),
                HttpResponse.BodyHandlers.ofByteArray());

        Map<String, String> responseHeaders = new LinkedHashMap<>();
        response.headers().map().forEach((name, values) -> {
            String lowerName = name.toLowerCase(Locale.ROOT);
            if (!"connection".equals(lowerName) && !"content-length".equals(lowerName)
                    && !"transfer-encoding".equals(lowerName)) {
                responseHeaders.put(name, String.join(",", values));
            }
        });

        Map<String, Object> result = new HashMap<>();
        result.put("statusCode", response.statusCode());
        result.put("headers", responseHeaders);
        result.put("body", new String(response.body(), StandardCharsets.UTF_8));
        result.put("isBase64Encoded", false);
        return result;
    }

    private static byte[] requestBody(Map<String, Object> event) {
        String body = string(event.get("body"), "");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return Boolean.TRUE.equals(event.get("isBase64Encoded"))
                ? Base64.getDecoder().decode(bytes)
                : bytes;
    }

    private static Map<String, Object> response(int statusCode, String contentType, String body) {
        Map<String, Object> result = new HashMap<>();
        result.put("statusCode", statusCode);
        result.put("headers", Map.of("content-type", contentType));
        result.put("body", body);
        result.put("isBase64Encoded", false);
        return result;
    }

    private static Map<?, ?> asMap(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static String string(Object value, String fallback) {
        return value instanceof String text ? text : fallback;
    }

    private static final class RuntimeState {
        private static final Exchange EXCHANGE = new Exchange();
        private static final HttpServer HTTP_SERVER = startHttpServer();

        private static HttpServer startHttpServer() {
            try {
                return new HttpApiServer(EXCHANGE, 8080).start();
            } catch (IOException e) {
                throw new IllegalStateException("Could not start the Lambda HTTP adapter", e);
            }
        }
    }
}

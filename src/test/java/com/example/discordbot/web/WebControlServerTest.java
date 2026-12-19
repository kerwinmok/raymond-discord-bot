package com.example.discordbot.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.example.discordbot.BotConfig;
import com.example.discordbot.BotRuntimeManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class WebControlServerTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private WebControlServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    private WebControlServer startServer(String panelKey) {
        BotConfig config = new BotConfig("test-token", 0, 123456789012345678L, panelKey, false, null, null, null);
        server = new WebControlServer(new BotRuntimeManager("test-token"), config, 0);
        server.start();
        return server;
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getPort();
    }

    @Test
    void servesStaticAssetsAndNotFoundForUnknownPaths() throws Exception {
        startServer(null);

        HttpResponse<String> index = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, index.statusCode());
        assertTrue(index.headers().firstValue("Content-Type").orElse("").contains("text/html"));
        assertTrue(index.body().contains("Raymond Bot"));
        assertTrue(index.body().contains("audioDeckHeading"));

        HttpResponse<String> css = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/styles.css")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, css.statusCode());
        assertTrue(css.headers().firstValue("Content-Type").orElse("").contains("text/css"));

        HttpResponse<String> js = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/app.js")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, js.statusCode());
        assertTrue(js.headers().firstValue("Content-Type").orElse("").contains("javascript"));

        HttpResponse<String> missing = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/nonexistent")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(404, missing.statusCode());
    }

    @Test
    void statusApiReturnsExpectedSchemaAndSupportsConcurrentPolling() throws Exception {
        startServer("secret-key");

        List<CompletableFuture<HttpResponse<String>>> futures = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl() + "/api/status")).GET().build();
            futures.add(client.sendAsync(req, HttpResponse.BodyHandlers.ofString()));
        }

        for (CompletableFuture<HttpResponse<String>> future : futures) {
            HttpResponse<String> resp = future.join();
            assertEquals(200, resp.statusCode());
            JsonNode json = MAPPER.readTree(resp.body());
            assertFalse(json.get("online").asBoolean());
            assertEquals("OFFLINE", json.get("status").asText());
            assertTrue(json.get("requiresKey").asBoolean());
            assertEquals("123456789012345678", json.get("defaultChannelId").asText());
            assertTrue(json.has("daveEnabled"));
            assertTrue(json.has("nativeUdpQueue"));
            assertTrue(json.get("guilds").isArray());
        }
    }

    @Test
    void enforcesPanelKeyAuthAndReturnsOfflineConflicts() throws Exception {
        startServer("panel-secret");

        HttpResponse<String> unauthorized = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/api/player/skip"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"guildId\":\"123\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, unauthorized.statusCode());

        HttpResponse<String> wrongKey = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/api/send"))
                        .header("Content-Type", "application/json")
                        .header("X-Panel-Key", "wrong")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"channelId\":\"123\",\"message\":\"hi\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, wrongKey.statusCode());

        String[] offlineEndpoints = {
                "/api/send",
                "/api/player/play",
                "/api/player/pause",
                "/api/player/skip",
                "/api/player/stop",
                "/api/player/clear",
                "/api/player/remove",
                "/api/player/volume"
        };
        for (String endpoint : offlineEndpoints) {
            HttpResponse<String> resp = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl() + endpoint))
                            .header("Content-Type", "application/json")
                            .header("X-Panel-Key", "panel-secret")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"guildId\":\"123\",\"query\":\"test\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(409, resp.statusCode(), "Expected 409 offline conflict for " + endpoint);
            JsonNode json = MAPPER.readTree(resp.body());
            assertFalse(json.get("ok").asBoolean());
        }

        HttpResponse<String> stopOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/api/bot/stop"))
                        .header("Content-Type", "application/json")
                        .header("X-Panel-Key", "panel-secret")
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, stopOk.statusCode());
        assertTrue(MAPPER.readTree(stopOk.body()).get("ok").asBoolean());
    }

    @Test
    void preservesLegacyRedirectEndpoints() throws Exception {
        startServer(null);

        HttpResponse<String> legacySend = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/send"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("channelId=123&message=hello"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(303, legacySend.statusCode());
        assertTrue(legacySend.headers().firstValue("Location").orElse("").startsWith("/?status=error"));

        HttpResponse<String> legacyStop = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl() + "/bot/stop"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(""))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(303, legacyStop.statusCode());
        assertTrue(legacyStop.headers().firstValue("Location").orElse("").startsWith("/?status=success"));
    }
}

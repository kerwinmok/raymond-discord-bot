package com.example.discordbot.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.discordbot.BotConfig;
import com.example.discordbot.BotRuntimeManager;
import com.example.discordbot.audio.GuildMusicManager;
import com.example.discordbot.audio.PlayerManager;
import com.example.discordbot.audio.TrackScheduler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.managers.AudioManager;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;

public class WebControlServer {
    private static final Logger log = LoggerFactory.getLogger(WebControlServer.class);
    private static final String HOST = "127.0.0.1";
    private static final int WORKER_THREADS = 4;
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final long SEND_TIMEOUT_SECONDS = 10L;
    private static final long PLAY_TIMEOUT_SECONDS = 12L;

    private final BotRuntimeManager runtimeManager;
    private final HttpServer server;
    private final ExecutorService executor;
    private final ObjectMapper mapper;
    private final Long defaultChannelId;
    private final String panelKey;

    private final byte[] indexHtml;
    private final byte[] stylesCss;
    private final byte[] appJs;

    public WebControlServer(BotRuntimeManager runtimeManager) {
        this(runtimeManager, BotConfig.loadOrEmpty());
    }

    public WebControlServer(BotRuntimeManager runtimeManager, BotConfig config) {
        this(runtimeManager, config, config.getWebPort());
    }

    WebControlServer(BotRuntimeManager runtimeManager, BotConfig config, int port) {
        try {
            this.runtimeManager = runtimeManager;
            this.defaultChannelId = config.getDefaultChannelId();
            this.panelKey = config.getWebKey();
            this.mapper = new ObjectMapper();

            this.indexHtml = loadResource("/web/index.html");
            this.stylesCss = loadResource("/web/styles.css");
            this.appJs = loadResource("/web/app.js");

            AtomicInteger threadCount = new AtomicInteger();
            this.executor = Executors.newFixedThreadPool(WORKER_THREADS, runnable -> {
                Thread thread = new Thread(runnable, "web-panel-" + threadCount.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });

            this.server = HttpServer.create(new InetSocketAddress(HOST, port), 0);
            this.server.setExecutor(this.executor);

            // Static assets
            this.server.createContext("/", new StaticHandler(indexHtml, "text/html; charset=UTF-8", "/"));
            this.server.createContext("/styles.css", new StaticHandler(stylesCss, "text/css; charset=UTF-8", "/styles.css"));
            this.server.createContext("/app.js", new StaticHandler(appJs, "application/javascript; charset=UTF-8", "/app.js"));

            // JSON API
            this.server.createContext("/api/status", new StatusApiHandler());
            this.server.createContext("/api/bot/start", new BotStartApiHandler());
            this.server.createContext("/api/bot/stop", new BotStopApiHandler());
            this.server.createContext("/api/send", new SendApiHandler());
            this.server.createContext("/api/player/play", new PlayerPlayApiHandler());
            this.server.createContext("/api/player/pause", new PlayerPauseApiHandler());
            this.server.createContext("/api/player/skip", new PlayerSkipApiHandler());
            this.server.createContext("/api/player/stop", new PlayerStopApiHandler());
            this.server.createContext("/api/player/clear", new PlayerClearApiHandler());
            this.server.createContext("/api/player/remove", new PlayerRemoveApiHandler());
            this.server.createContext("/api/player/volume", new PlayerVolumeApiHandler());

            // Legacy form endpoints (redirect back to /)
            this.server.createContext("/send", new LegacySendHandler());
            this.server.createContext("/bot/start", new LegacyStartBotHandler());
            this.server.createContext("/bot/stop", new LegacyStopBotHandler());

            log.info("Web panel ready at http://{}:{}", HOST, getPort());
        } catch (IOException e) {
            throw new RuntimeException("Failed to start local web panel.", e);
        }
    }

    public void start() {
        this.server.start();
    }

    public void stop() {
        this.server.stop(0);
        this.executor.shutdownNow();
    }

    public int getPort() {
        return this.server.getAddress().getPort();
    }

    private byte[] loadResource(String path) throws IOException {
        try (InputStream stream = WebControlServer.class.getResourceAsStream(path)) {
            if (stream == null) {
                throw new IOException("Missing web resource: " + path);
            }
            return stream.readAllBytes();
        }
    }

    private class StaticHandler implements HttpHandler {
        private final byte[] bytes;
        private final String contentType;
        private final String exactPath;

        StaticHandler(byte[] bytes, String contentType, String exactPath) {
            this.bytes = bytes;
            this.contentType = contentType;
            this.exactPath = exactPath;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod()) && !"HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendText(exchange, 405, "Method Not Allowed");
                return;
            }
            if (!exactPath.equals(exchange.getRequestURI().getPath())) {
                sendText(exchange, 404, "Not Found");
                return;
            }

            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
    }

    private class StatusApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method Not Allowed");
                return;
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            boolean online = runtimeManager.isOnline();
            payload.put("online", online);
            payload.put("status", runtimeManager.getStatusLabel());
            payload.put("botTag", runtimeManager.getBotTag());
            payload.put("gatewayPing", runtimeManager.getGatewayPing());
            payload.put("daveEnabled", runtimeManager.isDaveEnabled());
            payload.put("nativeUdpQueue", runtimeManager.isNativeUdpQueueActive());
            payload.put("requiresKey", panelKey != null && !panelKey.isBlank());
            payload.put("defaultChannelId", defaultChannelId != null ? String.valueOf(defaultChannelId) : "");

            List<Map<String, Object>> guildList = new ArrayList<>();
            JDA jda = runtimeManager.getJda();
            if (online && jda != null) {
                for (Guild guild : jda.getGuilds()) {
                    guildList.add(buildGuildStatus(guild));
                }
            }
            payload.put("guilds", guildList);

            sendJson(exchange, 200, payload);
        }

        private Map<String, Object> buildGuildStatus(Guild guild) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", guild.getId());
            map.put("name", guild.getName());

            AudioManager audioManager = guild.getAudioManager();
            AudioChannel connected = audioManager.getConnectedChannel();
            map.put("connectedVoiceChannelId", connected != null ? connected.getId() : null);
            map.put("connectedVoiceChannelName", connected != null ? connected.getName() : null);
            GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(guild.getIdLong());
            map.put("voicePing", connected != null && musicManager != null ? musicManager.getVoicePingMs() : -1L);
            if (musicManager != null && musicManager.getVoiceGuard() != null) {
                map.put("voiceStatus", musicManager.getVoiceGuard().getLastStatus().name());
                map.put("voiceReconnectAttempts", musicManager.getVoiceGuard().getConsecutiveFailures());
                map.put("lastVoiceError", musicManager.getVoiceGuard().getLastError());
            } else {
                map.put("voiceStatus", audioManager.getConnectionStatus().name());
                map.put("voiceReconnectAttempts", 0);
                map.put("lastVoiceError", null);
            }
            if (musicManager != null) {
                map.put("volume", musicManager.player.getVolume());
                map.put("paused", musicManager.scheduler.isPaused());
                map.put("nowPlaying", musicManager.scheduler.getCurrentTrackView());
                map.put("queue", musicManager.scheduler.getQueueView());
            } else {
                map.put("volume", PlayerManager.DEFAULT_VOLUME);
                map.put("paused", false);
                map.put("nowPlaying", null);
                map.put("queue", List.of());
            }

            List<Map<String, String>> textChannels = new ArrayList<>();
            for (TextChannel tc : guild.getTextChannels()) {
                textChannels.add(Map.of("id", tc.getId(), "name", "#" + tc.getName()));
            }
            map.put("textChannels", textChannels);

            List<Map<String, String>> voiceChannels = new ArrayList<>();
            for (VoiceChannel vc : guild.getVoiceChannels()) {
                voiceChannels.add(Map.of("id", vc.getId(), "name", vc.getName()));
            }
            map.put("voiceChannels", voiceChannels);

            return map;
        }
    }

    private class BotStartApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }
            String result = runtimeManager.startBot();
            boolean online = runtimeManager.isOnline();
            sendJson(exchange, online ? 200 : 500, Map.of("ok", online, "message", result, "online", online));
        }
    }

    private class BotStopApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }
            String result = runtimeManager.stopBot();
            sendJson(exchange, 200, Map.of("ok", true, "message", result, "online", false));
        }
    }

    private class SendApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }

            JDA jda = requireOnlineJda(exchange);
            if (jda == null) {
                return;
            }

            Long channelId = resolveChannelId(textField(json, "channelId"));
            if (channelId == null) {
                sendJsonError(exchange, 400, "Missing or invalid Channel ID.");
                return;
            }

            TextChannel channel = jda.getTextChannelById(channelId);
            if (channel == null) {
                sendJsonError(exchange, 404, "Channel not found for that ID.");
                return;
            }

            String message = trimOrEmpty(textField(json, "message"));
            String imageUrl = trimOrEmpty(textField(json, "imageUrl"));
            Integer requestedVolume = json.hasNonNull("volume") && json.get("volume").isIntegralNumber()
                    ? json.get("volume").asInt()
                    : null;

            if (message.isBlank() && imageUrl.isBlank() && requestedVolume == null) {
                sendJsonError(exchange, 400, "Message, image URL, or volume is required.");
                return;
            }

            int appliedVolume = requestedVolume != null
                    ? PlayerManager.getInstance().setVolume(channel.getGuild(), requestedVolume)
                    : PlayerManager.getInstance().getVolume(channel.getGuild());

            if (message.isBlank() && imageUrl.isBlank()) {
                sendJson(exchange, 200, Map.of("ok", true, "message", "Volume set to " + appliedVolume + "%", "volume", appliedVolume));
                return;
            }

            MessageCreateBuilder builder = new MessageCreateBuilder();
            if (!message.isBlank()) {
                builder.setContent(message);
            }
            if (!imageUrl.isBlank()) {
                if (!PlayerManager.looksLikeUrl(imageUrl)) {
                    sendJsonError(exchange, 400, "Image URL must start with http:// or https://.");
                    return;
                }
                builder.addEmbeds(new EmbedBuilder().setImage(imageUrl).build());
            }

            try {
                channel.sendMessage(builder.build()).submit().get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                sendJson(exchange, 200, Map.of("ok", true, "message", "Sent message to #" + channel.getName() + ".", "volume", appliedVolume));
            } catch (TimeoutException e) {
                sendJsonError(exchange, 504, "Timed out sending message to Discord.");
            } catch (Exception e) {
                sendJsonError(exchange, 502, "Failed to send: " + e.getMessage());
            }
        }
    }

    private class PlayerPlayApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }

            Guild guild = requireGuild(exchange, json);
            if (guild == null) {
                return;
            }

            String query = PlayerManager.normalizePlayInput(textField(json, "query"));
            if (query.isBlank()) {
                sendJsonError(exchange, 400, "Provide a YouTube/audio URL or search query.");
                return;
            }

            AudioChannel targetChannel = null;
            Long voiceChannelId = parseLongOrNull(textField(json, "voiceChannelId"));
            if (voiceChannelId != null) {
                targetChannel = guild.getVoiceChannelById(voiceChannelId);
                if (targetChannel == null) {
                    sendJsonError(exchange, 404, "Voice channel not found.");
                    return;
                }
            } else {
                targetChannel = guild.getAudioManager().getConnectedChannel();
            }

            if (targetChannel == null) {
                sendJsonError(exchange, 400, "Select a voice channel first.");
                return;
            }

            String connectError = PlayerManager.getInstance().connectToVoiceChannel(guild, targetChannel);
            if (connectError != null) {
                sendJsonError(exchange, 403, connectError);
                return;
            }

            try {
                PlayerManager.LoadOutcome outcome = PlayerManager.getInstance()
                        .loadAndPlay(guild, null, query)
                        .get(PLAY_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                if (!outcome.success()) {
                    sendJsonError(exchange, 400, outcome.message());
                    return;
                }

                Map<String, Object> body = new LinkedHashMap<>();
                body.put("ok", true);
                body.put("message", outcome.message());
                body.put("track", outcome.track());
                body.put("queuedCount", outcome.queuedCount());
                sendJson(exchange, 200, body);
            } catch (TimeoutException e) {
                sendJsonError(exchange, 504, "Timed out loading track.");
            } catch (Exception e) {
                sendJsonError(exchange, 500, "Failed to load track: " + e.getMessage());
            }
        }
    }

    private class PlayerPauseApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }

            Guild guild = requireGuild(exchange, json);
            if (guild == null) {
                return;
            }

            GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(guild.getIdLong());
            if (musicManager == null || musicManager.player.getPlayingTrack() == null) {
                sendJsonError(exchange, 409, "Nothing is playing right now.");
                return;
            }

            boolean paused;
            if (json.has("paused") && json.get("paused").isBoolean()) {
                paused = json.get("paused").asBoolean();
                musicManager.scheduler.setPaused(paused);
            } else {
                paused = musicManager.scheduler.togglePause();
            }
            sendJson(exchange, 200, Map.of("ok", true, "paused", paused, "message", paused ? "Paused." : "Resumed."));
        }
    }

    private class PlayerSkipApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }

            Guild guild = requireGuild(exchange, json);
            if (guild == null) {
                return;
            }

            GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(guild.getIdLong());
            if (musicManager == null || !musicManager.scheduler.skipTrack()) {
                sendJsonError(exchange, 409, "Nothing is playing right now.");
                return;
            }

            sendJson(exchange, 200, Map.of("ok", true, "message", "Skipped track."));
        }
    }

    private class PlayerStopApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }

            Guild guild = requireGuild(exchange, json);
            if (guild == null) {
                return;
            }

            PlayerManager.getInstance().disconnectFromVoice(guild);
            sendJson(exchange, 200, Map.of("ok", true, "message", "Stopped playback and left voice."));
        }
    }

    private class PlayerClearApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }

            Guild guild = requireGuild(exchange, json);
            if (guild == null) {
                return;
            }

            GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(guild.getIdLong());
            if (musicManager != null) {
                musicManager.scheduler.clearQueue();
            }
            sendJson(exchange, 200, Map.of("ok", true, "message", "Cleared queue."));
        }
    }

    private class PlayerRemoveApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }

            Guild guild = requireGuild(exchange, json);
            if (guild == null) {
                return;
            }

            if (!json.has("index") || !json.get("index").isIntegralNumber()) {
                sendJsonError(exchange, 400, "Valid queue index is required.");
                return;
            }

            int index = json.get("index").asInt();
            GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(guild.getIdLong());
            if (musicManager == null || !musicManager.scheduler.removeAt(index)) {
                sendJsonError(exchange, 404, "Queue item not found.");
                return;
            }

            sendJson(exchange, 200, Map.of("ok", true, "message", "Removed track from queue."));
        }
    }

    private class PlayerVolumeApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            JsonNode json = readAuthorizedJsonPost(exchange);
            if (json == null) {
                return;
            }

            Guild guild = requireGuild(exchange, json);
            if (guild == null) {
                return;
            }

            if (!json.has("volume") || !json.get("volume").isNumber()) {
                sendJsonError(exchange, 400, "Volume must be a number between 0 and 150.");
                return;
            }

            int applied = PlayerManager.getInstance().setVolume(guild, json.get("volume").asInt());
            sendJson(exchange, 200, Map.of("ok", true, "volume", applied, "message", "Volume set to " + applied + "%"));
        }
    }

    // Legacy HTML form handlers kept for backward compatibility
    private class LegacySendHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendText(exchange, 405, "Method Not Allowed");
                return;
            }

            Map<String, String> form = parseFormUrlEncoded(readRequestBody(exchange.getRequestBody()));
            if (!isPanelKeyValid(exchange, form.get("key"))) {
                sendRedirect(exchange, buildRedirect("error", "Invalid panel key.", form.get("channelId"), form.get("volume")));
                return;
            }

            Long channelId = resolveChannelId(form.get("channelId"));
            if (channelId == null) {
                sendRedirect(exchange, buildRedirect("error", "Missing or invalid Channel ID.", form.get("channelId"), form.get("volume")));
                return;
            }

            JDA jda = runtimeManager.getJda();
            if (jda == null || !runtimeManager.isOnline()) {
                sendRedirect(exchange, buildRedirect("error", "Bot is offline. Start it from the panel first.", form.get("channelId"), form.get("volume")));
                return;
            }

            TextChannel channel = jda.getTextChannelById(channelId);
            if (channel == null) {
                sendRedirect(exchange, buildRedirect("error", "Channel not found for that ID.", form.get("channelId"), form.get("volume")));
                return;
            }

            String message = trimOrEmpty(form.get("message"));
            String imageUrl = trimOrEmpty(form.get("imageUrl"));
            String rawVolume = form.get("volume");
            Integer requestedVolume = null;
            if (rawVolume != null && !rawVolume.trim().isBlank()) {
                requestedVolume = parseIntegerOrNull(rawVolume);
                if (requestedVolume == null) {
                    sendRedirect(exchange, buildRedirect("error", "Volume must be a whole number.", form.get("channelId"), form.get("volume")));
                    return;
                }
            }

            if (message.isBlank() && imageUrl.isBlank() && requestedVolume == null) {
                sendRedirect(exchange, buildRedirect("error", "Message, image URL, or volume is required.", form.get("channelId"), form.get("volume")));
                return;
            }

            int appliedVolume = requestedVolume != null
                    ? PlayerManager.getInstance().setVolume(channel.getGuild(), requestedVolume)
                    : PlayerManager.getInstance().getVolume(channel.getGuild());

            if (message.isBlank() && imageUrl.isBlank()) {
                sendRedirect(exchange, buildRedirect("success", "Volume set to " + appliedVolume + "%", form.get("channelId"), String.valueOf(appliedVolume)));
                return;
            }

            MessageCreateBuilder builder = new MessageCreateBuilder();
            if (!message.isBlank()) {
                builder.setContent(message);
            }
            if (!imageUrl.isBlank()) {
                builder.addEmbeds(new EmbedBuilder().setImage(imageUrl).build());
            }

            try {
                channel.sendMessage(builder.build()).submit().get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                sendRedirect(exchange, buildRedirect("success", "Sent message. Volume is " + appliedVolume + "%", form.get("channelId"), String.valueOf(appliedVolume)));
            } catch (Exception e) {
                sendRedirect(exchange, buildRedirect("error", "Failed to send: " + e.getMessage(), form.get("channelId"), String.valueOf(appliedVolume)));
            }
        }
    }

    private class LegacyStartBotHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendText(exchange, 405, "Method Not Allowed");
                return;
            }

            Map<String, String> form = parseFormUrlEncoded(readRequestBody(exchange.getRequestBody()));
            if (!isPanelKeyValid(exchange, form.get("key"))) {
                sendRedirect(exchange, buildRedirect("error", "Invalid panel key.", form.get("channelId"), form.get("volume")));
                return;
            }

            String result = runtimeManager.startBot();
            String status = runtimeManager.isOnline() ? "success" : "error";
            sendRedirect(exchange, buildRedirect(status, result, form.get("channelId"), form.get("volume")));
        }
    }

    private class LegacyStopBotHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendText(exchange, 405, "Method Not Allowed");
                return;
            }

            Map<String, String> form = parseFormUrlEncoded(readRequestBody(exchange.getRequestBody()));
            if (!isPanelKeyValid(exchange, form.get("key"))) {
                sendRedirect(exchange, buildRedirect("error", "Invalid panel key.", form.get("channelId"), form.get("volume")));
                return;
            }

            String result = runtimeManager.stopBot();
            sendRedirect(exchange, buildRedirect("success", result, form.get("channelId"), form.get("volume")));
        }
    }

    private JsonNode readAuthorizedJsonPost(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJsonError(exchange, 405, "Method Not Allowed");
            return null;
        }

        String rawBody = readRequestBody(exchange.getRequestBody());
        JsonNode json;
        if (rawBody == null || rawBody.isBlank()) {
            json = mapper.createObjectNode();
        } else {
            try {
                json = mapper.readTree(rawBody);
            } catch (Exception e) {
                sendJsonError(exchange, 400, "Invalid JSON payload.");
                return null;
            }
        }

        String bodyKey = textField(json, "key");
        if (!isPanelKeyValid(exchange, bodyKey)) {
            sendJsonError(exchange, 401, "Invalid panel key.");
            return null;
        }
        return json;
    }

    private JDA requireOnlineJda(HttpExchange exchange) throws IOException {
        JDA jda = runtimeManager.getJda();
        if (jda == null || !runtimeManager.isOnline()) {
            sendJsonError(exchange, 409, "Bot is offline. Start it from the panel first.");
            return null;
        }
        return jda;
    }

    private Guild requireGuild(HttpExchange exchange, JsonNode json) throws IOException {
        JDA jda = requireOnlineJda(exchange);
        if (jda == null) {
            return null;
        }

        Long guildId = parseLongOrNull(textField(json, "guildId"));
        if (guildId == null) {
            sendJsonError(exchange, 400, "Missing or invalid guildId.");
            return null;
        }

        Guild guild = jda.getGuildById(guildId);
        if (guild == null) {
            sendJsonError(exchange, 404, "Server not found.");
            return null;
        }
        return guild;
    }

    private boolean isPanelKeyValid(HttpExchange exchange, String bodyKey) {
        if (panelKey == null || panelKey.isBlank()) {
            return true;
        }

        String headerKey = exchange.getRequestHeaders().getFirst("X-Panel-Key");
        String candidate = headerKey != null && !headerKey.isBlank() ? headerKey : (bodyKey != null ? bodyKey : "");
        return MessageDigest.isEqual(
                panelKey.getBytes(StandardCharsets.UTF_8),
                candidate.getBytes(StandardCharsets.UTF_8)
        );
    }

    private Long resolveChannelId(String fromInput) {
        String trimmed = trimOrEmpty(fromInput);
        if (trimmed.isBlank()) {
            return defaultChannelId;
        }
        return parseLongOrNull(trimmed);
    }

    private Long parseLongOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer parseIntegerOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String textField(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        return node.get(field).asText();
    }

    private String trimOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private String buildRedirect(String status, String message, String channelId, String volume) {
        return "/?status=" + URLEncoder.encode(status, StandardCharsets.UTF_8)
                + "&message=" + URLEncoder.encode(trimOrEmpty(message), StandardCharsets.UTF_8)
                + "&channelId=" + URLEncoder.encode(trimOrEmpty(channelId), StandardCharsets.UTF_8)
                + "&volume=" + URLEncoder.encode(trimOrEmpty(volume), StandardCharsets.UTF_8);
    }

    private String readRequestBody(InputStream requestBody) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int total = 0;
        int read;
        while ((read = requestBody.read(buffer)) != -1) {
            total += read;
            if (total > MAX_BODY_BYTES) {
                throw new IOException("Request body too large.");
            }
            out.write(buffer, 0, read);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private Map<String, String> parseFormUrlEncoded(String body) {
        Map<String, String> values = new HashMap<>();
        if (body == null || body.isBlank()) {
            return values;
        }

        for (String pair : body.split("&")) {
            String[] keyValue = pair.split("=", 2);
            String key = URLDecoder.decode(keyValue[0], StandardCharsets.UTF_8);
            String value = keyValue.length > 1 ? URLDecoder.decode(keyValue[1], StandardCharsets.UTF_8) : "";
            values.put(key, value);
        }
        return values;
    }

    private void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private void sendJsonError(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, Map.of("ok", false, "message", message != null ? message : "Request failed."));
    }

    private void sendText(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private void sendRedirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(303, -1);
        exchange.close();
    }
}

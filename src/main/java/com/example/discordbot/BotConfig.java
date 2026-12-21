package com.example.discordbot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BotConfig {
    public static final int DEFAULT_WEB_PORT = 8080;
    private static final String ENV_FILE_NAME = ".env";

    private final String token;
    private final int webPort;
    private final Long defaultChannelId;
    private final String webKey;
    private final boolean autoStart;
    private final String youtubeRefreshToken;
    private final String youtubePoToken;
    private final String youtubeVisitorData;
    private final boolean disableNativeUdp;

    public BotConfig(
            String token,
            int webPort,
            Long defaultChannelId,
            String webKey,
            boolean autoStart,
            String youtubeRefreshToken,
            String youtubePoToken,
            String youtubeVisitorData
    ) {
        this(token, webPort, defaultChannelId, webKey, autoStart, youtubeRefreshToken, youtubePoToken, youtubeVisitorData, false);
    }

    public BotConfig(
            String token,
            int webPort,
            Long defaultChannelId,
            String webKey,
            boolean autoStart,
            String youtubeRefreshToken,
            String youtubePoToken,
            String youtubeVisitorData,
            boolean disableNativeUdp
    ) {
        this.token = blankToNull(token);
        this.webPort = webPort >= 0 && webPort <= 65535 ? webPort : DEFAULT_WEB_PORT;
        this.defaultChannelId = defaultChannelId;
        this.webKey = blankToNull(webKey);
        this.autoStart = autoStart;
        this.youtubeRefreshToken = blankToNull(youtubeRefreshToken);
        this.youtubePoToken = blankToNull(youtubePoToken);
        this.youtubeVisitorData = blankToNull(youtubeVisitorData);
        this.disableNativeUdp = disableNativeUdp;
    }

    public static BotConfig load() {
        return load(Path.of(ENV_FILE_NAME));
    }

    public static BotConfig load(Path envPath) {
        Map<String, String> dotEnv = readDotEnv(envPath);
        return fromMaps(System.getenv(), dotEnv);
    }

    public static BotConfig loadOrEmpty() {
        return load(Path.of(ENV_FILE_NAME));
    }

    static BotConfig fromMaps(Map<String, String> env, Map<String, String> dotEnv) {
        String token = lookup(env, dotEnv, "DISCORD_TOKEN");
        int webPort = parsePort(lookup(env, dotEnv, "BOT_WEB_PORT"));
        Long defaultChannelId = parseLong(lookup(env, dotEnv, "BOT_DEFAULT_CHANNEL_ID"));
        String webKey = lookup(env, dotEnv, "BOT_WEB_KEY");
        boolean autoStart = parseBoolean(lookup(env, dotEnv, "BOT_AUTO_START"));
        String refreshToken = lookup(env, dotEnv, "YOUTUBE_REFRESH_TOKEN");
        String poToken = lookup(env, dotEnv, "YOUTUBE_PO_TOKEN");
        String visitorData = lookup(env, dotEnv, "YOUTUBE_VISITOR_DATA");
        boolean disableNativeUdp = parseBoolean(lookup(env, dotEnv, "BOT_DISABLE_NATIVE_UDP"));

        return new BotConfig(token, webPort, defaultChannelId, webKey, autoStart, refreshToken, poToken, visitorData, disableNativeUdp);
    }

    static Map<String, String> parseDotEnv(List<String> lines) {
        Map<String, String> values = new LinkedHashMap<>();
        if (lines == null) {
            return values;
        }

        for (String rawLine : lines) {
            if (rawLine == null) {
                continue;
            }
            String line = rawLine.trim();
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }

            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }

            String key = line.substring(0, eq).trim();
            if (key.isEmpty()) {
                continue;
            }

            String value = line.substring(eq + 1).trim();
            value = stripQuotes(value);
            values.put(key, value);
        }

        return values;
    }

    private static Map<String, String> readDotEnv(Path envPath) {
        if (envPath == null || !Files.exists(envPath)) {
            return Collections.emptyMap();
        }
        try {
            return parseDotEnv(Files.readAllLines(envPath));
        } catch (IOException ignored) {
            return Collections.emptyMap();
        }
    }

    private static String lookup(Map<String, String> env, Map<String, String> dotEnv, String key) {
        if (env != null && env.containsKey(key)) {
            String value = blankToNull(env.get(key));
            if (value != null) {
                return value;
            }
        }
        if (dotEnv != null) {
            return blankToNull(dotEnv.get(key));
        }
        return null;
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private static int parsePort(String raw) {
        if (raw == null) {
            return DEFAULT_WEB_PORT;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed > 0 && parsed <= 65535) {
                return parsed;
            }
            return DEFAULT_WEB_PORT;
        } catch (NumberFormatException e) {
            return DEFAULT_WEB_PORT;
        }
    }

    private static Long parseLong(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean parseBoolean(String raw) {
        if (raw == null) {
            return false;
        }
        String normalized = raw.trim().toLowerCase();
        return "true".equals(normalized) || "1".equals(normalized) || "yes".equals(normalized);
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public String getToken() {
        return token;
    }

    public int getWebPort() {
        return webPort;
    }

    public Long getDefaultChannelId() {
        return defaultChannelId;
    }

    public String getWebKey() {
        return webKey;
    }

    public boolean isAutoStart() {
        return autoStart;
    }

    public String getYoutubeRefreshToken() {
        return youtubeRefreshToken;
    }

    public String getYoutubePoToken() {
        return youtubePoToken;
    }

    public String getYoutubeVisitorData() {
        return youtubeVisitorData;
    }

    public boolean isDisableNativeUdp() {
        return disableNativeUdp;
    }
}

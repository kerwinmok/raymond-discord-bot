package com.example.discordbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class BotConfigTest {

    @Test
    void parsesDotEnvWithQuotesCommentsAndBlanks() {
        Map<String, String> parsed = BotConfig.parseDotEnv(List.of(
                "# comment line",
                "",
                "   ",
                "INVALID_LINE_WITHOUT_EQUALS",
                "DISCORD_TOKEN=\"abc123\"",
                "BOT_WEB_KEY='my secret key'",
                "BOT_WEB_PORT = 9090",
                "BOT_AUTO_START=true"
        ));

        assertEquals("abc123", parsed.get("DISCORD_TOKEN"));
        assertEquals("my secret key", parsed.get("BOT_WEB_KEY"));
        assertEquals("9090", parsed.get("BOT_WEB_PORT"));
        assertEquals("true", parsed.get("BOT_AUTO_START"));
        assertFalse(parsed.containsKey("INVALID_LINE_WITHOUT_EQUALS"));
    }

    @Test
    void envVariablesOverrideDotEnvAndInvalidValuesFallBackSafely() {
        Map<String, String> dotEnv = Map.of(
                "DISCORD_TOKEN", "from-file",
                "BOT_WEB_PORT", "9090",
                "BOT_DEFAULT_CHANNEL_ID", "123456789012345678",
                "BOT_WEB_KEY", "file-key",
                "BOT_AUTO_START", "yes",
                "YOUTUBE_REFRESH_TOKEN", "refresh-1"
        );
        Map<String, String> env = Map.of(
                "DISCORD_TOKEN", "from-env",
                "BOT_WEB_PORT", "not-a-number",
                "BOT_DEFAULT_CHANNEL_ID", "bad-id",
                "BOT_AUTO_START", "false",
                "YOUTUBE_PO_TOKEN", "po-abc",
                "YOUTUBE_VISITOR_DATA", "vis-xyz"
        );

        BotConfig config = BotConfig.fromMaps(env, dotEnv);

        assertEquals("from-env", config.getToken());
        assertEquals(BotConfig.DEFAULT_WEB_PORT, config.getWebPort());
        assertNull(config.getDefaultChannelId());
        assertEquals("file-key", config.getWebKey());
        assertFalse(config.isAutoStart());
        assertEquals("refresh-1", config.getYoutubeRefreshToken());
        assertEquals("po-abc", config.getYoutubePoToken());
        assertEquals("vis-xyz", config.getYoutubeVisitorData());
    }

    @Test
    void constructorAllowsEphemeralPortZeroAndClampsOutOfRangePorts() {
        BotConfig zeroPort = new BotConfig("tok", 0, null, "  ", true, null, null, null);
        assertEquals(0, zeroPort.getWebPort());
        assertNull(zeroPort.getWebKey());
        assertTrue(zeroPort.isAutoStart());

        BotConfig badPort = new BotConfig("tok", 99999, null, null, false, null, null, null);
        assertEquals(BotConfig.DEFAULT_WEB_PORT, badPort.getWebPort());
        assertFalse(badPort.isDisableNativeUdp());

        BotConfig nativeDisabled = BotConfig.fromMaps(Map.of("BOT_DISABLE_NATIVE_UDP", "true"), Map.of());
        assertTrue(nativeDisabled.isDisableNativeUdp());
    }
}

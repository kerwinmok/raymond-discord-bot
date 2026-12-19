package com.example.discordbot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

import com.example.discordbot.audio.AudioPlayerSendHandler;
import com.example.discordbot.audio.PlayerManager;
import com.sedmelluq.discord.lavaplayer.jdaudp.NativeAudioSendFactory;
import com.sedmelluq.discord.lavaplayer.player.AudioConfiguration;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame;

import moe.kyokobot.libdave.NativeDaveFactory;
import moe.kyokobot.libdave.jda.LDJDADaveSessionFactory;
import net.dv8tion.jda.api.audio.AudioModuleConfig;

class AudioAndDaveConfigTest {

    @Test
    void audioModuleConfigWiresDaveAndNativeUdpQueue() {
        AudioModuleConfig config = BotRuntimeManager.createAudioModuleConfig();

        assertNotNull(config);
        assertInstanceOf(LDJDADaveSessionFactory.class, config.getDaveSessionFactory());
        assertInstanceOf(NativeAudioSendFactory.class, config.getAudioSendFactory());
        assertTrue(new NativeDaveFactory().maxSupportedProtocolVersion() >= 1);
    }

    @Test
    void playerManagerAppliesLowLatencyConfiguration() {
        PlayerManager manager = PlayerManager.getInstance();
        AudioPlayerManager apm = manager.getAudioPlayerManager();

        assertNotNull(manager);
        assertEquals(PlayerManager.FRAME_BUFFER_DURATION_MS, apm.getFrameBufferDuration());
        assertTrue(apm.getConfiguration().isFilterHotSwapEnabled());
        assertEquals(AudioConfiguration.OPUS_QUALITY_MAX, apm.getConfiguration().getOpusEncodingQuality());
        assertEquals(AudioConfiguration.ResamplingQuality.HIGH, apm.getConfiguration().getResamplingQuality());

        manager.resetAll();
    }

    @Test
    void normalizesUrlsSearchesAndClampsVolume() {
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                PlayerManager.normalizePlayInput("  !play https://www.youtube.com/watch?v=dQw4w9WgXcQ  "));
        assertEquals("https://youtu.be/dQw4w9WgXcQ",
                PlayerManager.normalizePlayInput("play !https://youtu.be/dQw4w9WgXcQ"));
        assertEquals("https://youtu.be/dQw4w9WgXcQ",
                PlayerManager.normalizePlayInput("<https://youtu.be/dQw4w9WgXcQ>"));
        assertEquals("lofi hip hop",
                PlayerManager.normalizePlayInput("!play lofi hip hop"));
        assertEquals("", PlayerManager.normalizePlayInput("!play"));

        assertTrue(PlayerManager.looksLikeUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertTrue(PlayerManager.looksLikeUrl("http://example.com/audio.mp3"));
        assertFalse(PlayerManager.looksLikeUrl("lofi hip hop"));

        assertEquals("https://youtu.be/dQw4w9WgXcQ",
                PlayerManager.toLoadIdentifier("https://youtu.be/dQw4w9WgXcQ"));
        assertEquals("ytsearch:lofi hip hop",
                PlayerManager.toLoadIdentifier("lofi hip hop"));

        assertEquals(PlayerManager.MIN_VOLUME, PlayerManager.clampVolume(-10));
        assertEquals(80, PlayerManager.clampVolume(80));
        assertEquals(PlayerManager.MAX_VOLUME, PlayerManager.clampVolume(250));
    }

    @Test
    void sendHandlerReportsOpusAndIdleWhenNoTrackPlaying() {
        DefaultAudioPlayerManager playerManager = new DefaultAudioPlayerManager();
        AudioPlayer player = playerManager.createPlayer();
        try {
            AudioPlayerSendHandler handler = new AudioPlayerSendHandler(player);
            assertTrue(handler.isOpus());
            assertFalse(handler.canProvide());
        } finally {
            player.destroy();
            playerManager.shutdown();
        }
    }

    @Test
    void sendHandlerUsesDirectBufferAndRoundTripsFrameBytes() {
        byte[] sample = new byte[] { 12, 34, 56, 78, -1, 0, 99 };
        AudioPlayer fakePlayer = (AudioPlayer) Proxy.newProxyInstance(
                AudioPlayer.class.getClassLoader(),
                new Class<?>[] { AudioPlayer.class },
                (proxy, method, args) -> {
                    if ("provide".equals(method.getName()) && args.length == 1 && args[0] instanceof MutableAudioFrame frame) {
                        frame.store(sample, 0, sample.length);
                        return true;
                    }
                    return false;
                }
        );

        AudioPlayerSendHandler handler = new AudioPlayerSendHandler(fakePlayer);
        assertTrue(handler.isOpus());
        assertTrue(handler.canProvide());

        ByteBuffer provided = handler.provide20MsAudio();
        assertNotNull(provided);
        assertTrue(provided.isDirect(), "AudioPlayerSendHandler must expose a direct ByteBuffer for zero-copy sending");
        assertEquals(sample.length, provided.remaining());

        byte[] actual = new byte[provided.remaining()];
        provided.get(actual);
        assertArrayEquals(sample, actual);
    }
}

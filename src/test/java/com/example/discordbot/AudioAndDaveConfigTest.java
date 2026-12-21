package com.example.discordbot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import com.example.discordbot.audio.AudioPlayerSendHandler;
import com.example.discordbot.audio.GuardedAudioSendFactory;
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
import net.dv8tion.jda.api.audio.factory.DefaultSendFactory;
import net.dv8tion.jda.api.audio.factory.IAudioSendSystem;
import net.dv8tion.jda.api.audio.factory.IPacketProvider;
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;

class AudioAndDaveConfigTest {

    @Test
    void audioModuleConfigWiresDaveAndNativeUdpQueue() {
        AudioModuleConfig config = BotRuntimeManager.createAudioModuleConfig();

        assertNotNull(config);
        assertInstanceOf(LDJDADaveSessionFactory.class, config.getDaveSessionFactory());
        GuardedAudioSendFactory guarded = assertInstanceOf(GuardedAudioSendFactory.class, config.getAudioSendFactory());
        assertInstanceOf(NativeAudioSendFactory.class, guarded.getDelegate());
        assertTrue(new NativeDaveFactory().maxSupportedProtocolVersion() >= 1);

        AudioModuleConfig fallbackConfig = BotRuntimeManager.createAudioModuleConfig(true);
        GuardedAudioSendFactory fallbackGuarded = assertInstanceOf(GuardedAudioSendFactory.class, fallbackConfig.getAudioSendFactory());
        assertInstanceOf(DefaultSendFactory.class, fallbackGuarded.getDelegate());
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
            assertEquals(0L, handler.getProvidedFrameSeq());
        } finally {
            player.destroy();
            playerManager.shutdown();
        }
    }

    @Test
    void sendHandlerUsesDirectBufferAndEmitsOpusSilenceTailAfterPlayback() {
        byte[] sample = new byte[] { 12, 34, 56, 78, -1, 0, 99 };
        byte[] expectedSilence = new byte[] { (byte) 0xF8, (byte) 0xFF, (byte) 0xFE };
        AtomicBoolean hasAudio = new AtomicBoolean(true);
        AudioPlayer fakePlayer = (AudioPlayer) Proxy.newProxyInstance(
                AudioPlayer.class.getClassLoader(),
                new Class<?>[] { AudioPlayer.class },
                (proxy, method, args) -> {
                    if ("provide".equals(method.getName()) && args.length == 1 && args[0] instanceof MutableAudioFrame frame) {
                        if (!hasAudio.get()) {
                            return false;
                        }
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
        assertEquals(1L, handler.getProvidedFrameSeq());

        byte[] actual = new byte[provided.remaining()];
        provided.get(actual);
        assertArrayEquals(sample, actual);

        // Once audio stops, exactly 5 Opus silence tail frames should be emitted, then false.
        hasAudio.set(false);
        for (int i = 0; i < AudioPlayerSendHandler.SILENCE_TAIL_FRAMES; i++) {
            assertTrue(handler.canProvide(), "Expected silence tail frame " + (i + 1));
            ByteBuffer silence = handler.provide20MsAudio();
            byte[] silenceBytes = new byte[silence.remaining()];
            silence.get(silenceBytes);
            assertArrayEquals(expectedSilence, silenceBytes);
        }
        assertFalse(handler.canProvide());
    }

    @Test
    void guardedSendFactorySuppressesIdleAndStalePacketsFromJdaPacketProvider() {
        byte[] realFrame = new byte[] { 1, 2, 3, 4 };
        ByteBuffer staleBuffer = ByteBuffer.allocateDirect(2048);
        AtomicBoolean shouldProvide = new AtomicBoolean(false);
        AudioPlayer fakePlayer = (AudioPlayer) Proxy.newProxyInstance(
                AudioPlayer.class.getClassLoader(),
                new Class<?>[] { AudioPlayer.class },
                (proxy, method, args) -> {
                    if ("provide".equals(method.getName()) && args.length == 1 && args[0] instanceof MutableAudioFrame frame) {
                        if (!shouldProvide.get()) {
                            return false;
                        }
                        frame.store(realFrame, 0, realFrame.length);
                        return true;
                    }
                    return false;
                }
        );
        AudioPlayerSendHandler handler = new AudioPlayerSendHandler(fakePlayer);
        Guild fakeGuild = (Guild) Proxy.newProxyInstance(
                Guild.class.getClassLoader(),
                new Class<?>[] { Guild.class },
                (proxy, method, args) -> "getIdLong".equals(method.getName()) ? 42L : null
        );
        AudioChannel fakeChannel = (AudioChannel) Proxy.newProxyInstance(
                AudioChannel.class.getClassLoader(),
                new Class<?>[] { AudioChannel.class },
                (proxy, method, args) -> "getGuild".equals(method.getName()) ? fakeGuild : null
        );

        // Mimic JDA 6.8.0 PacketProvider: always returns staleBuffer even when handler.canProvide() is false.
        IPacketProvider jdaLikeProvider = new IPacketProvider() {
            @Override
            public String getIdentifier() {
                return "test-guild";
            }

            @Override
            public AudioChannel getConnectedChannel() {
                return fakeChannel;
            }

            @Override
            public DatagramSocket getUdpSocket() {
                return null;
            }

            @Override
            public InetSocketAddress getSocketAddress() {
                return null;
            }

            @Override
            public DatagramPacket getNextPacket(boolean changeTalking) {
                if (handler.canProvide()) {
                    ByteBuffer buf = handler.provide20MsAudio();
                    byte[] bytes = new byte[buf.remaining()];
                    buf.get(bytes);
                    return new DatagramPacket(bytes, bytes.length);
                }
                return new DatagramPacket(new byte[2048], 2048);
            }

            @Override
            public ByteBuffer getNextPacketRaw(boolean changeTalking) {
                if (handler.canProvide()) {
                    ByteBuffer buf = handler.provide20MsAudio();
                    staleBuffer.clear();
                    staleBuffer.put(buf).flip();
                } else {
                    staleBuffer.position(0);
                    staleBuffer.limit(staleBuffer.capacity());
                }
                return staleBuffer;
            }

            @Override
            public void onConnectionError(ConnectionStatus status) {
            }

            @Override
            public void onConnectionLost() {
            }
        };

        final IPacketProvider[] captured = new IPacketProvider[1];
        GuardedAudioSendFactory factory = new GuardedAudioSendFactory(
                provider -> {
                    captured[0] = provider;
                    return new IAudioSendSystem() {
                        @Override
                        public void start() {
                        }

                        @Override
                        public void shutdown() {
                        }
                    };
                },
                guildId -> guildId == 42L ? handler : null
        );
        factory.createSendSystem(jdaLikeProvider);

        assertNotNull(captured[0]);
        // Idle: both raw and datagram paths must drop the bogus buffer.
        assertNull(captured[0].getNextPacketRaw(false));
        assertNull(captured[0].getNextPacket(false));

        // Active frame: both paths forward the newly provided frame.
        shouldProvide.set(true);
        ByteBuffer raw = captured[0].getNextPacketRaw(false);
        assertNotNull(raw);
        assertEquals(realFrame.length, raw.remaining());

        DatagramPacket datagram = captured[0].getNextPacket(false);
        assertNotNull(datagram);
        assertEquals(realFrame.length, datagram.getLength());

        // Drain 5 silence tail frames, then stale replay must be suppressed again.
        shouldProvide.set(false);
        for (int i = 0; i < AudioPlayerSendHandler.SILENCE_TAIL_FRAMES; i++) {
            assertNotNull(captured[0].getNextPacketRaw(false));
        }
        assertNull(captured[0].getNextPacketRaw(false));
        assertNull(captured[0].getNextPacket(false));
    }
}

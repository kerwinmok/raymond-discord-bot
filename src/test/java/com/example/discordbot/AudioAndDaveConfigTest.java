package com.example.discordbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.discordbot.audio.AudioPlayerSendHandler;
import com.example.discordbot.audio.PlayerManager;
import com.example.discordbot.audio.TrackScheduler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;

import moe.kyokobot.libdave.NativeDaveFactory;
import moe.kyokobot.libdave.jda.LDJDADaveSessionFactory;
import net.dv8tion.jda.api.audio.AudioModuleConfig;
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.managers.AudioManager;

class AudioAndDaveConfigTest {

    @Test
    void daveAudioModuleConfigLoadsNativeLibrary() {
        AudioModuleConfig config = BotRuntimeManager.createAudioModuleConfig();

        assertNotNull(config);
        assertNotNull(config.getDaveSessionFactory());
        assertInstanceOf(LDJDADaveSessionFactory.class, config.getDaveSessionFactory());
        assertTrue(new NativeDaveFactory().maxSupportedProtocolVersion() >= 1);
    }

    @Test
    void playerManagerInitializesWithoutErrors() {
        PlayerManager manager = PlayerManager.getInstance();
        assertNotNull(manager);
    }

    @Test
    void botListenerNormalizesAndValidatesUrls() {
        BotListener listener = new BotListener();

        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                listener.normalizePlayUrl("  !play https://www.youtube.com/watch?v=dQw4w9WgXcQ  "));
        assertEquals("https://youtu.be/dQw4w9WgXcQ",
                listener.normalizePlayUrl("play !https://youtu.be/dQw4w9WgXcQ"));
        assertEquals("", listener.normalizePlayUrl("!play"));

        assertTrue(listener.looksLikeUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertTrue(listener.looksLikeUrl("http://example.com/audio.mp3"));
        assertFalse(listener.looksLikeUrl("not-a-url"));
    }

    @Test
    void botListenerSkipsReopenWhenAlreadyConnectedOrConnecting() {
        BotListener listener = new BotListener();
        AudioChannelUnion channel = proxyChannel("12345");
        AudioChannelUnion otherChannel = proxyChannel("99999");

        AudioManager connectedSame = proxyAudioManager(channel, ConnectionStatus.CONNECTED);
        assertFalse(listener.shouldOpenAudioConnection(connectedSame, channel));
        assertTrue(listener.shouldOpenAudioConnection(connectedSame, otherChannel));

        AudioManager connecting = proxyAudioManager(null, ConnectionStatus.CONNECTING_AWAITING_READY);
        assertFalse(listener.shouldOpenAudioConnection(connecting, channel));

        AudioManager idle = proxyAudioManager(null, ConnectionStatus.NOT_CONNECTED);
        assertTrue(listener.shouldOpenAudioConnection(idle, channel));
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
    void trackSchedulerQueuesAndClearsTracks() {
        List<AudioTrack> started = new ArrayList<>();
        AudioPlayer busyPlayer = (AudioPlayer) Proxy.newProxyInstance(
                AudioPlayer.class.getClassLoader(),
                new Class<?>[] { AudioPlayer.class },
                (proxy, method, args) -> {
                    if ("startTrack".equals(method.getName())) {
                        AudioTrack track = (AudioTrack) args[0];
                        boolean noInterrupt = (boolean) args[1];
                        if (noInterrupt) {
                            return false;
                        }
                        started.add(track);
                        return true;
                    }
                    return null;
                }
        );

        AudioTrack track = (AudioTrack) Proxy.newProxyInstance(
                AudioTrack.class.getClassLoader(),
                new Class<?>[] { AudioTrack.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "MockAudioTrack";
                    default -> null;
                }
        );

        TrackScheduler scheduler = new TrackScheduler(busyPlayer);
        scheduler.queue(track);
        scheduler.nextTrack();
        assertEquals(1, started.size());
        assertSame(track, started.get(0));

        scheduler.queue(track);
        scheduler.clearQueue();
        scheduler.nextTrack();
        assertEquals(2, started.size());
        assertNull(started.get(1));
    }

    private AudioChannelUnion proxyChannel(String id) {
        return (AudioChannelUnion) Proxy.newProxyInstance(
                AudioChannelUnion.class.getClassLoader(),
                new Class<?>[] { AudioChannelUnion.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> id;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    case "toString" -> "MockAudioChannel(" + id + ")";
                    default -> null;
                }
        );
    }

    private AudioManager proxyAudioManager(AudioChannel connected, ConnectionStatus status) {
        return (AudioManager) Proxy.newProxyInstance(
                AudioManager.class.getClassLoader(),
                new Class<?>[] { AudioManager.class },
                (proxy, method, args) -> {
                    if ("getConnectedChannel".equals(method.getName())) {
                        return connected;
                    }
                    if ("getConnectionStatus".equals(method.getName())) {
                        return status;
                    }
                    return null;
                }
        );
    }
}

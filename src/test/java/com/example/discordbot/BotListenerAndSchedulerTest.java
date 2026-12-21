package com.example.discordbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.example.discordbot.audio.PlayerManager;
import com.example.discordbot.audio.TrackScheduler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;

import net.dv8tion.jda.api.audio.hooks.ConnectionStatus;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.managers.AudioManager;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;

class BotListenerAndSchedulerTest {

    @Test
    void shouldOpenAudioConnectionHandlesConnectedConnectingAndErrorRecovery() {
        AudioChannelUnion channelA = proxyChannel("111");
        AudioChannelUnion channelB = proxyChannel("222");

        assertFalse(PlayerManager.shouldOpenAudioConnection(proxyAudioManager(channelA, ConnectionStatus.CONNECTED), channelA));
        assertTrue(PlayerManager.shouldOpenAudioConnection(proxyAudioManager(channelA, ConnectionStatus.CONNECTED), channelB));
        assertTrue(PlayerManager.shouldOpenAudioConnection(proxyAudioManager(null, ConnectionStatus.NOT_CONNECTED), channelA));

        ConnectionStatus[] connectingStates = {
                ConnectionStatus.CONNECTING_AWAITING_ENDPOINT,
                ConnectionStatus.CONNECTING_AWAITING_WEBSOCKET_CONNECT,
                ConnectionStatus.CONNECTING_AWAITING_AUTHENTICATION,
                ConnectionStatus.CONNECTING_ATTEMPTING_UDP_DISCOVERY,
                ConnectionStatus.CONNECTING_AWAITING_READY
        };
        for (ConnectionStatus status : connectingStates) {
            assertFalse(PlayerManager.shouldOpenAudioConnection(proxyAudioManager(null, status), channelA),
                    "Should not re-open while " + status);
        }

        // Recovering from error states on the same channel must re-open the connection.
        assertTrue(PlayerManager.shouldOpenAudioConnection(
                proxyAudioManager(channelA, ConnectionStatus.ERROR_LOST_CONNECTION), channelA));
        assertTrue(PlayerManager.shouldOpenAudioConnection(
                proxyAudioManager(channelA, ConnectionStatus.ERROR_WEBSOCKET_UNABLE_TO_CONNECT), channelA));
    }

    @Test
    void schedulerQueuesUnpausesRemovesSkipsAndNotifiesIdle() {
        AtomicBoolean paused = new AtomicBoolean(true);
        AtomicReference<AudioTrack> current = new AtomicReference<>();
        List<AudioTrack> started = new ArrayList<>();
        AtomicInteger idleCalls = new AtomicInteger();

        AudioPlayer player = proxyPlayer(paused, current, started);
        TrackScheduler scheduler = new TrackScheduler(player);
        scheduler.setOnIdleCallback(idleCalls::incrementAndGet);

        AudioTrack track1 = proxyTrack("Track One");
        AudioTrack track2 = proxyTrack("Track Two");
        AudioTrack track3 = proxyTrack("Track Three");

        // Starting on an idle paused player must unpause automatically.
        scheduler.queue(track1);
        assertSame(track1, current.get());
        assertFalse(paused.get());

        // Subsequent tracks wait FIFO in queue.
        scheduler.queue(track2);
        scheduler.queue(track3);
        assertEquals(2, scheduler.getQueueSnapshot().size());

        // Remove invalid and valid queue items.
        assertFalse(scheduler.removeAt(-1));
        assertFalse(scheduler.removeAt(5));
        assertTrue(scheduler.removeAt(0));
        assertEquals(1, scheduler.getQueueSnapshot().size());
        assertSame(track3, scheduler.getQueueSnapshot().get(0));

        // Toggle pause.
        assertTrue(scheduler.togglePause());
        assertTrue(scheduler.isPaused());
        assertFalse(scheduler.togglePause());
        assertFalse(scheduler.isPaused());

        // Skip moves to track3, then STOPPED does not advance, then FINISHED triggers idle callback.
        assertTrue(scheduler.skipTrack());
        assertSame(track3, current.get());
        assertEquals(0, idleCalls.get());

        scheduler.onTrackEnd(player, track3, AudioTrackEndReason.STOPPED);
        assertSame(track3, current.get());
        assertEquals(0, idleCalls.get());

        scheduler.onTrackEnd(player, track3, AudioTrackEndReason.FINISHED);
        assertNull(current.get());
        assertEquals(1, idleCalls.get());

        // Skipping when idle returns false.
        assertFalse(scheduler.skipTrack());
    }

    @Test
    void schedulerReportsTrackExceptionWithoutDoubleAdvancingAndSkipsStuckTracks() {
        AtomicBoolean paused = new AtomicBoolean(false);
        AtomicReference<AudioTrack> current = new AtomicReference<>();
        List<AudioTrack> started = new ArrayList<>();
        List<String> sentMessages = new ArrayList<>();

        AudioPlayer player = proxyPlayer(paused, current, started);
        TrackScheduler scheduler = new TrackScheduler(player);
        scheduler.setNotificationChannel(proxyMessageChannel(sentMessages));

        AudioTrack t1 = proxyTrack("Broken Song");
        AudioTrack t2 = proxyTrack("Next Song");
        scheduler.queue(t1);
        scheduler.queue(t2);

        // onTrackException notifies chat but waits for onTrackEnd(LOAD_FAILED) to advance.
        scheduler.onTrackException(player, t1, new FriendlyException("403 Forbidden", FriendlyException.Severity.SUSPICIOUS, null));
        assertSame(t1, current.get());
        assertEquals(1, sentMessages.size());
        assertTrue(sentMessages.get(0).contains("Broken Song"));

        scheduler.onTrackEnd(player, t1, AudioTrackEndReason.LOAD_FAILED);
        assertSame(t2, current.get());

        // onTrackStuck notifies chat and skips immediately.
        scheduler.onTrackStuck(player, t2, 5000L);
        assertNull(current.get());
        assertEquals(2, sentMessages.size());
        assertTrue(sentMessages.get(1).contains("stuck"));
    }

    @Test
    void formatsDurationsCleanly() {
        assertEquals("LIVE", TrackScheduler.formatDuration(0, true));
        assertEquals("0:00", TrackScheduler.formatDuration(-5, false));
        assertEquals("0:42", TrackScheduler.formatDuration(42_000, false));
        assertEquals("3:05", TrackScheduler.formatDuration(185_000, false));
        assertEquals("1:02:03", TrackScheduler.formatDuration(3_723_000, false));
    }

    @Test
    void schedulerStopsAfterConsecutiveLoadFailuresAndResetsOnFinished() {
        AtomicBoolean paused = new AtomicBoolean(false);
        AtomicReference<AudioTrack> current = new AtomicReference<>();
        List<AudioTrack> started = new ArrayList<>();
        List<String> sentMessages = new ArrayList<>();
        AtomicInteger idleCalls = new AtomicInteger();

        AudioPlayer player = proxyPlayer(paused, current, started);
        TrackScheduler scheduler = new TrackScheduler(player);
        scheduler.setNotificationChannel(proxyMessageChannel(sentMessages));
        scheduler.setOnIdleCallback(idleCalls::incrementAndGet);

        AudioTrack t1 = proxyTrack("Bad 1");
        AudioTrack t2 = proxyTrack("Bad 2");
        AudioTrack t3 = proxyTrack("Bad 3");
        AudioTrack t4 = proxyTrack("Queued After");

        scheduler.queue(t1);
        scheduler.queue(t2);
        scheduler.queue(t3);
        scheduler.queue(t4);

        scheduler.onTrackEnd(player, t1, AudioTrackEndReason.LOAD_FAILED);
        assertEquals(1, scheduler.getConsecutiveFailures());
        assertSame(t2, current.get());

        // A finished track resets the failure streak.
        scheduler.onTrackEnd(player, t2, AudioTrackEndReason.FINISHED);
        assertEquals(0, scheduler.getConsecutiveFailures());
        assertSame(t3, current.get());

        // Now queue two more so 3 consecutive LOAD_FAILED events trip the breaker.
        AudioTrack t5 = proxyTrack("Bad 4");
        AudioTrack t6 = proxyTrack("Should Stay Unplayed");
        scheduler.queue(t5);
        scheduler.queue(t6);

        scheduler.onTrackEnd(player, t3, AudioTrackEndReason.LOAD_FAILED);
        assertEquals(1, scheduler.getConsecutiveFailures());
        scheduler.onTrackEnd(player, t4, AudioTrackEndReason.LOAD_FAILED);
        assertEquals(2, scheduler.getConsecutiveFailures());
        scheduler.onTrackEnd(player, t5, AudioTrackEndReason.LOAD_FAILED);

        assertEquals(0, scheduler.getConsecutiveFailures(), "clearQueue resets failure counter");
        assertTrue(scheduler.getQueueSnapshot().isEmpty(), "Queue must be cleared when breaker trips");
        assertEquals(1, idleCalls.get());
        assertTrue(sentMessages.stream().anyMatch(m -> m.contains("consecutive track failures")));
    }

    private AudioPlayer proxyPlayer(AtomicBoolean paused, AtomicReference<AudioTrack> current, List<AudioTrack> started) {
        return (AudioPlayer) Proxy.newProxyInstance(
                AudioPlayer.class.getClassLoader(),
                new Class<?>[] { AudioPlayer.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "startTrack" -> {
                        AudioTrack track = (AudioTrack) args[0];
                        boolean noInterrupt = (boolean) args[1];
                        if (noInterrupt && current.get() != null) {
                            yield false;
                        }
                        current.set(track);
                        started.add(track);
                        yield true;
                    }
                    case "getPlayingTrack" -> current.get();
                    case "setPaused" -> {
                        paused.set((boolean) args[0]);
                        yield null;
                    }
                    case "isPaused" -> paused.get();
                    default -> null;
                }
        );
    }

    private AudioTrack proxyTrack(String title) {
        AudioTrackInfo info = new AudioTrackInfo(title, "Tester", 180_000L, title, false, "https://example.com/" + title.replace(" ", "_"));
        return (AudioTrack) Proxy.newProxyInstance(
                AudioTrack.class.getClassLoader(),
                new Class<?>[] { AudioTrack.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getInfo" -> info;
                    case "getPosition" -> 12_000L;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "MockTrack(" + title + ")";
                    default -> null;
                }
        );
    }

    private MessageChannel proxyMessageChannel(List<String> sentMessages) {
        MessageCreateAction action = (MessageCreateAction) Proxy.newProxyInstance(
                MessageCreateAction.class.getClassLoader(),
                new Class<?>[] { MessageCreateAction.class },
                (proxy, method, args) -> null
        );
        return (MessageChannel) Proxy.newProxyInstance(
                MessageChannel.class.getClassLoader(),
                new Class<?>[] { MessageChannel.class },
                (proxy, method, args) -> {
                    if ("sendMessage".equals(method.getName()) && args.length == 1 && args[0] instanceof CharSequence seq) {
                        sentMessages.add(seq.toString());
                        return action;
                    }
                    return null;
                }
        );
    }

    private AudioChannelUnion proxyChannel(String id) {
        return (AudioChannelUnion) Proxy.newProxyInstance(
                AudioChannelUnion.class.getClassLoader(),
                new Class<?>[] { AudioChannelUnion.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> id;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                }
        );
    }

    private AudioManager proxyAudioManager(AudioChannel connected, ConnectionStatus status) {
        return (AudioManager) Proxy.newProxyInstance(
                AudioManager.class.getClassLoader(),
                new Class<?>[] { AudioManager.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getConnectedChannel" -> connected;
                    case "getConnectionStatus" -> status;
                    default -> null;
                }
        );
    }
}

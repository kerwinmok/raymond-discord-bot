package com.example.discordbot.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.dv8tion.jda.api.audio.hooks.ConnectionStatus;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;

class VoiceConnectionGuardTest {
    private ScheduledExecutorService scheduler;

    @BeforeEach
    void setUp() {
        scheduler = Executors.newSingleThreadScheduledExecutor();
    }

    @AfterEach
    void tearDown() {
        scheduler.shutdownNow();
    }

    @Test
    void retriesWithBackoffUpToLimitThenStopsAndClears() throws Exception {
        RecordingActions actions = new RecordingActions(3);
        VoiceConnectionGuard guard = new VoiceConnectionGuard(
                "TestGuild", scheduler, actions, new long[] { 20L, 40L, 60L }, 200L);
        AudioChannel channel = proxyChannel("123", "General");

        guard.beginUserConnect(channel);

        guard.onStatusChange(ConnectionStatus.ERROR_LOST_CONNECTION);
        assertEquals(1, guard.getConsecutiveFailures());
        assertTrue(guard.isReconnectPending());
        assertEquals(1, actions.pauseCount.get());
        assertEquals(1, actions.closeCount.get());
        assertEquals(0, actions.stopCount.get());

        // Duplicate error during the same teardown must not double-count or schedule a second retry.
        guard.onStatusChange(ConnectionStatus.ERROR_CANNOT_RESUME);
        assertEquals(1, guard.getConsecutiveFailures());

        assertTrue(actions.waitForOpens(1, 2));
        guard.onStatusChange(ConnectionStatus.ERROR_WEBSOCKET_UNABLE_TO_CONNECT);
        assertEquals(2, guard.getConsecutiveFailures());

        assertTrue(actions.waitForOpens(2, 2));
        guard.onStatusChange(ConnectionStatus.ERROR_CONNECTION_TIMEOUT);
        assertEquals(3, guard.getConsecutiveFailures());

        assertTrue(actions.waitForOpens(3, 2));
        guard.onStatusChange(ConnectionStatus.ERROR_LOST_CONNECTION);
        assertEquals(4, guard.getConsecutiveFailures());
        assertFalse(guard.isReconnectPending());
        assertEquals(1, actions.stopCount.get());
        assertEquals(1, actions.messages.size());
        assertTrue(actions.messages.get(0).contains("Stopped trying to stay in voice"));
        assertNotNull(guard.getLastError());

        // Ensure no extra reconnect attempt fires after aborting.
        Thread.sleep(150L);
        assertEquals(3, actions.openCount.get());
    }

    @Test
    void rapidConnectDropFlappingDoesNotResetRetryCounter() throws Exception {
        RecordingActions actions = new RecordingActions(3);
        VoiceConnectionGuard guard = new VoiceConnectionGuard(
                "FlapGuild", scheduler, actions, new long[] { 15L, 15L, 15L }, 250L);
        AudioChannel channel = proxyChannel("456", "Music");

        guard.beginUserConnect(channel);

        for (int i = 1; i <= 3; i++) {
            guard.onStatusChange(ConnectionStatus.ERROR_LOST_CONNECTION);
            assertEquals(i, guard.getConsecutiveFailures());
            assertTrue(actions.waitForOpens(i, 2));
            // Briefly reaches CONNECTED, then immediately drops before the 250ms stability window.
            guard.onStatusChange(ConnectionStatus.CONNECTED);
            Thread.sleep(20L);
        }
        assertEquals(3, actions.resumeCount.get());

        guard.onStatusChange(ConnectionStatus.ERROR_LOST_CONNECTION);
        assertEquals(4, guard.getConsecutiveFailures());
        assertFalse(guard.isReconnectPending());
        assertEquals(1, actions.stopCount.get());
    }

    @Test
    void sustainedConnectionResetsRetryCounter() throws Exception {
        RecordingActions actions = new RecordingActions(1);
        VoiceConnectionGuard guard = new VoiceConnectionGuard(
                "StableGuild", scheduler, actions, new long[] { 15L, 15L, 15L }, 80L);
        AudioChannel channel = proxyChannel("789", "Lounge");

        guard.beginUserConnect(channel);
        guard.onStatusChange(ConnectionStatus.ERROR_LOST_CONNECTION);
        assertEquals(1, guard.getConsecutiveFailures());
        assertTrue(actions.waitForOpens(1, 2));

        guard.onStatusChange(ConnectionStatus.CONNECTED);
        assertNull(guard.getLastError());
        Thread.sleep(160L);
        assertEquals(0, guard.getConsecutiveFailures());
    }

    @Test
    void fatalStatusesAbortImmediatelyWithoutRetrying() throws Exception {
        ConnectionStatus[] fatalStatuses = {
                ConnectionStatus.ERROR_UNSUPPORTED_ENCRYPTION_MODES,
                ConnectionStatus.DISCONNECTED_LOST_PERMISSION,
                ConnectionStatus.DISCONNECTED_KICKED_FROM_CHANNEL,
                ConnectionStatus.DISCONNECTED_CHANNEL_DELETED
        };

        for (ConnectionStatus status : fatalStatuses) {
            RecordingActions actions = new RecordingActions(1);
            VoiceConnectionGuard guard = new VoiceConnectionGuard(
                    "FatalGuild", scheduler, actions, new long[] { 15L }, 100L);
            guard.beginUserConnect(proxyChannel("111", "VC"));

            guard.onStatusChange(status);
            assertFalse(guard.isReconnectPending(), "Must not retry on " + status);
            assertEquals(1, actions.closeCount.get());
            assertEquals(1, actions.stopCount.get());
            assertEquals(1, actions.messages.size());
            Thread.sleep(40L);
            assertEquals(0, actions.openCount.get());
        }
    }

    @Test
    void intentionalDisconnectCancelsPendingRetryAndUpdatesLeaveHandling() throws Exception {
        RecordingActions actions = new RecordingActions(1);
        VoiceConnectionGuard guard = new VoiceConnectionGuard(
                "LeaveGuild", scheduler, actions, new long[] { 80L }, 150L);
        guard.beginUserConnect(proxyChannel("222", "Chill"));

        guard.onStatusChange(ConnectionStatus.ERROR_LOST_CONNECTION);
        assertTrue(guard.isReconnectPending());
        // Transient leave during pending retry keeps the queue.
        assertFalse(guard.onSelfVoiceChannelLeft());

        guard.onIntentionalDisconnect();
        assertFalse(guard.isReconnectPending());
        assertEquals(0, guard.getConsecutiveFailures());
        assertEquals(-1L, actions.lastPing.get());

        Thread.sleep(140L);
        assertEquals(0, actions.openCount.get());

        // Outside a pending reconnect, leaving clears the queue.
        assertTrue(guard.onSelfVoiceChannelLeft());
    }

    private static AudioChannel proxyChannel(String id, String name) {
        return (AudioChannel) Proxy.newProxyInstance(
                AudioChannel.class.getClassLoader(),
                new Class<?>[] { AudioChannel.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> id;
                    case "getName" -> name;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    case "toString" -> name;
                    default -> null;
                }
        );
    }

    private static final class RecordingActions implements VoiceConnectionGuard.Actions {
        final AtomicInteger openCount = new AtomicInteger();
        final AtomicInteger closeCount = new AtomicInteger();
        final AtomicInteger pauseCount = new AtomicInteger();
        final AtomicInteger resumeCount = new AtomicInteger();
        final AtomicInteger stopCount = new AtomicInteger();
        final AtomicLong lastPing = new AtomicLong(0L);
        final List<String> messages = Collections.synchronizedList(new ArrayList<>());
        private final CountDownLatch[] openLatches;

        RecordingActions(int maxExpectedOpens) {
            this.openLatches = new CountDownLatch[maxExpectedOpens];
            for (int i = 0; i < maxExpectedOpens; i++) {
                openLatches[i] = new CountDownLatch(i + 1);
            }
        }

        boolean waitForOpens(int count, long timeoutSeconds) throws InterruptedException {
            return openLatches[count - 1].await(timeoutSeconds, TimeUnit.SECONDS);
        }

        @Override
        public void openConnection(AudioChannel channel) {
            openCount.incrementAndGet();
            for (CountDownLatch latch : openLatches) {
                latch.countDown();
            }
        }

        @Override
        public void closeConnection() {
            closeCount.incrementAndGet();
        }

        @Override
        public void pausePlaybackForReconnect() {
            pauseCount.incrementAndGet();
        }

        @Override
        public void resumePlaybackAfterReconnect() {
            resumeCount.incrementAndGet();
        }

        @Override
        public void stopAndClearPlayback() {
            stopCount.incrementAndGet();
        }

        @Override
        public void notifyTextChannel(String message) {
            messages.add(message);
        }

        @Override
        public void updateVoicePing(long pingMs) {
            lastPing.set(pingMs);
        }
    }
}

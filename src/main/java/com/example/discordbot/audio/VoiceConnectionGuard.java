package com.example.discordbot.audio;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.dv8tion.jda.api.audio.hooks.ConnectionStatus;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;

public class VoiceConnectionGuard {
    private static final Logger log = LoggerFactory.getLogger(VoiceConnectionGuard.class);

    public static final int MAX_RECONNECT_ATTEMPTS = 3;
    public static final long[] RETRY_BACKOFF_MS = { 1000L, 2500L, 5000L };
    public static final long STABLE_CONNECTION_WINDOW_MS = 10_000L;
    public static final long CONNECT_TIMEOUT_MS = 15_000L;

    public interface Actions {
        void openConnection(AudioChannel channel);

        void closeConnection();

        void pausePlaybackForReconnect();

        void resumePlaybackAfterReconnect();

        void stopAndClearPlayback();

        void notifyTextChannel(String message);

        void updateVoicePing(long pingMs);
    }

    private final String guildName;
    private final ScheduledExecutorService scheduler;
    private final Actions actions;
    private final long[] retryBackoffMs;
    private final long stableWindowMs;
    private final Object lock = new Object();

    private ConnectionStatus lastStatus = ConnectionStatus.NOT_CONNECTED;
    private int consecutiveFailures = 0;
    private String lastError = null;
    private AudioChannel targetChannel = null;
    private boolean intentionalDisconnect = false;
    private boolean reconnectPending = false;
    private boolean pausedForReconnect = false;
    private ScheduledFuture<?> retryTask = null;
    private ScheduledFuture<?> stabilityResetTask = null;

    public VoiceConnectionGuard(String guildName, ScheduledExecutorService scheduler, Actions actions) {
        this(guildName, scheduler, actions, RETRY_BACKOFF_MS, STABLE_CONNECTION_WINDOW_MS);
    }

    VoiceConnectionGuard(
            String guildName,
            ScheduledExecutorService scheduler,
            Actions actions,
            long[] retryBackoffMs,
            long stableWindowMs
    ) {
        this.guildName = guildName;
        this.scheduler = scheduler;
        this.actions = actions;
        this.retryBackoffMs = retryBackoffMs.clone();
        this.stableWindowMs = stableWindowMs;
    }

    public void beginUserConnect(AudioChannel channel) {
        synchronized (lock) {
            cancelFuture(retryTask);
            retryTask = null;
            cancelFuture(stabilityResetTask);
            stabilityResetTask = null;
            targetChannel = channel;
            consecutiveFailures = 0;
            lastError = null;
            intentionalDisconnect = false;
            reconnectPending = false;
            pausedForReconnect = false;
        }
    }

    public void onIntentionalDisconnect() {
        synchronized (lock) {
            intentionalDisconnect = true;
            reconnectPending = false;
            pausedForReconnect = false;
            consecutiveFailures = 0;
            targetChannel = null;
            cancelFuture(retryTask);
            retryTask = null;
            cancelFuture(stabilityResetTask);
            stabilityResetTask = null;
        }
        actions.updateVoicePing(-1L);
    }

    public void onStatusChange(ConnectionStatus status) {
        if (status == null) {
            return;
        }

        boolean shouldUpdatePing = false;
        boolean shouldResume = false;
        boolean shouldPause = false;
        boolean shouldClose = false;
        boolean shouldStopAndClear = false;
        String notifyMessage = null;

        synchronized (lock) {
            lastStatus = status;

            if (status == ConnectionStatus.CONNECTED) {
                cancelFuture(retryTask);
                retryTask = null;
                reconnectPending = false;
                lastError = null;
                if (pausedForReconnect) {
                    pausedForReconnect = false;
                    shouldResume = true;
                }
                scheduleStabilityResetLocked();
                log.info("Voice connected in guild '{}' (channel='{}').",
                        guildName, targetChannel != null ? targetChannel.getName() : "unknown");
            } else if (status == ConnectionStatus.AUDIO_REGION_CHANGE
                    || status == ConnectionStatus.CONNECTING_AWAITING_ENDPOINT) {
                log.info("Voice connection status in guild '{}': {}", guildName, status);
            } else if (status.name().startsWith("CONNECTING_")) {
                log.debug("Voice connection status in guild '{}': {}", guildName, status);
            } else if (status == ConnectionStatus.NOT_CONNECTED || status == ConnectionStatus.SHUTTING_DOWN) {
                cancelFuture(stabilityResetTask);
                stabilityResetTask = null;
                shouldUpdatePing = true;
                if (intentionalDisconnect) {
                    intentionalDisconnect = false;
                }
                log.info("Voice connection status in guild '{}': {}", guildName, status);
            } else if (isFatalStatus(status)) {
                String description = describeStatus(status);
                cancelFuture(retryTask);
                retryTask = null;
                cancelFuture(stabilityResetTask);
                stabilityResetTask = null;
                boolean wasIntentional = intentionalDisconnect;
                intentionalDisconnect = false;
                reconnectPending = false;
                pausedForReconnect = false;
                lastError = status.name() + ": " + description;
                shouldUpdatePing = true;
                shouldClose = true;
                shouldStopAndClear = true;
                log.error("Fatal voice disconnect in guild '{}' (status={}: {}). Clearing queue without retrying.",
                        guildName, status, description);
                if (!wasIntentional) {
                    notifyMessage = "Disconnected from voice (`" + status.name() + "`): " + description;
                }
            } else {
                String description = describeStatus(status);
                cancelFuture(stabilityResetTask);
                stabilityResetTask = null;
                shouldUpdatePing = true;

                if (intentionalDisconnect) {
                    log.debug("Ignoring voice status '{}' during intentional disconnect in guild '{}'.",
                            status, guildName);
                } else if (reconnectPending) {
                    log.debug("Ignoring duplicate voice error '{}' while reconnect is already pending in guild '{}'.",
                            status, guildName);
                } else {
                    int attempt = ++consecutiveFailures;
                    lastError = status.name() + ": " + description;

                    if (attempt > MAX_RECONNECT_ATTEMPTS || targetChannel == null) {
                        reconnectPending = false;
                        pausedForReconnect = false;
                        shouldClose = true;
                        shouldStopAndClear = true;
                        log.error("Voice connection in guild '{}' failed after {} reconnect retries (last status={}: {}). Aborting reconnects to prevent a loop.",
                                guildName, MAX_RECONNECT_ATTEMPTS, status, description);
                        notifyMessage = "Stopped trying to stay in voice (`" + status.name() + "`) after "
                                + MAX_RECONNECT_ATTEMPTS + " retries. " + description;
                    } else {
                        reconnectPending = true;
                        pausedForReconnect = true;
                        shouldPause = true;
                        shouldClose = true;
                        long delayMs = retryBackoffMs[Math.min(attempt - 1, retryBackoffMs.length - 1)];
                        AudioChannel channelToJoin = targetChannel;
                        log.warn("Voice error in guild '{}' (status={}: {}, retry {}/{}). Closing broken session and retrying in {} ms.",
                                guildName, status, description, attempt, MAX_RECONNECT_ATTEMPTS, delayMs);
                        scheduleRetryLocked(channelToJoin, attempt, delayMs);
                    }
                }
            }
        }

        if (shouldUpdatePing) {
            actions.updateVoicePing(-1L);
        }
        if (shouldResume) {
            actions.resumePlaybackAfterReconnect();
        }
        if (shouldPause) {
            actions.pausePlaybackForReconnect();
        }
        if (shouldClose) {
            actions.closeConnection();
        }
        if (shouldStopAndClear) {
            actions.stopAndClearPlayback();
        }
        if (notifyMessage != null) {
            actions.notifyTextChannel(notifyMessage);
        }
    }

    public boolean onSelfVoiceChannelLeft() {
        synchronized (lock) {
            if (reconnectPending) {
                log.debug("Ignoring self voice leave in guild '{}' while reconnect is pending; keeping queue.", guildName);
                return false;
            }
            cancelFuture(retryTask);
            retryTask = null;
            cancelFuture(stabilityResetTask);
            stabilityResetTask = null;
            pausedForReconnect = false;
            targetChannel = null;
            return true;
        }
    }

    public static boolean isFatalStatus(ConnectionStatus status) {
        if (status == null) {
            return true;
        }
        return switch (status) {
            case DISCONNECTED_LOST_PERMISSION,
                    DISCONNECTED_CHANNEL_DELETED,
                    DISCONNECTED_REMOVED_FROM_GUILD,
                    DISCONNECTED_KICKED_FROM_CHANNEL,
                    DISCONNECTED_REMOVED_DURING_RECONNECT,
                    ERROR_UNSUPPORTED_ENCRYPTION_MODES -> true;
            default -> false;
        };
    }

    public static String describeStatus(ConnectionStatus status) {
        if (status == null) {
            return "Unknown voice connection error.";
        }
        return switch (status) {
            case DISCONNECTED_LOST_PERMISSION -> "Missing Connect or Speak permission in the voice channel.";
            case DISCONNECTED_CHANNEL_DELETED -> "The voice channel was deleted.";
            case DISCONNECTED_REMOVED_FROM_GUILD -> "The bot was removed from the server.";
            case DISCONNECTED_KICKED_FROM_CHANNEL -> "Disconnected from voice by Discord or a moderator.";
            case DISCONNECTED_REMOVED_DURING_RECONNECT -> "Removed from voice while reconnecting.";
            case DISCONNECTED_AUTHENTICATION_FAILURE -> "Voice authentication failed (check bot token or Discord voice server).";
            case ERROR_UNSUPPORTED_ENCRYPTION_MODES -> "No supported voice encryption mode (verify JDA 6 and libdave-jvm natives).";
            case ERROR_LOST_CONNECTION -> "Lost the voice websocket/UDP connection (Discord close code 4017 may mean a DAVE mismatch).";
            case ERROR_CANNOT_RESUME -> "Could not resume the voice session.";
            case ERROR_WEBSOCKET_UNABLE_TO_CONNECT -> "Could not connect to Discord's voice websocket.";
            case ERROR_UDP_UNABLE_TO_CONNECT -> "UDP discovery failed (check firewall/VPN/router UDP traffic).";
            case ERROR_CONNECTION_TIMEOUT -> "Timed out waiting for Discord voice handshake to finish.";
            default -> status.name();
        };
    }

    public ConnectionStatus getLastStatus() {
        synchronized (lock) {
            return lastStatus;
        }
    }

    public int getConsecutiveFailures() {
        synchronized (lock) {
            return consecutiveFailures;
        }
    }

    public String getLastError() {
        synchronized (lock) {
            return lastError;
        }
    }

    public boolean isReconnectPending() {
        synchronized (lock) {
            return reconnectPending;
        }
    }

    private void scheduleStabilityResetLocked() {
        cancelFuture(stabilityResetTask);
        if (scheduler.isShutdown()) {
            return;
        }
        stabilityResetTask = scheduler.schedule(() -> {
            synchronized (lock) {
                stabilityResetTask = null;
                if (lastStatus == ConnectionStatus.CONNECTED && !intentionalDisconnect && !reconnectPending && consecutiveFailures > 0) {
                    log.debug("Voice connection in guild '{}' stayed stable for {} ms; resetting failure count.",
                            guildName, stableWindowMs);
                    consecutiveFailures = 0;
                }
            }
        }, stableWindowMs, TimeUnit.MILLISECONDS);
    }

    private void scheduleRetryLocked(AudioChannel channelToJoin, int attempt, long delayMs) {
        cancelFuture(retryTask);
        if (scheduler.isShutdown()) {
            reconnectPending = false;
            return;
        }
        retryTask = scheduler.schedule(() -> {
            synchronized (lock) {
                retryTask = null;
                if (!reconnectPending || intentionalDisconnect || channelToJoin == null) {
                    return;
                }
                reconnectPending = false;
            }
            log.info("Reconnecting to voice channel '{}' in guild '{}' (attempt {}/{}).",
                    channelToJoin.getName(), guildName, attempt, MAX_RECONNECT_ATTEMPTS);
            try {
                actions.openConnection(channelToJoin);
            } catch (Exception e) {
                String errorMessage = "Failed to reopen voice connection: " + e.getMessage();
                log.error("Reconnect attempt {}/{} failed synchronously in guild '{}': {}",
                        attempt, MAX_RECONNECT_ATTEMPTS, guildName, e.getMessage(), e);
                synchronized (lock) {
                    reconnectPending = false;
                    pausedForReconnect = false;
                    lastError = errorMessage;
                }
                actions.stopAndClearPlayback();
                actions.notifyTextChannel("Could not reconnect to voice: " + e.getMessage());
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private static void cancelFuture(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }
}

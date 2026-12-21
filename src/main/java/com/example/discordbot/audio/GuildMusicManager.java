package com.example.discordbot.audio;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;

public class GuildMusicManager {
    // One player + scheduler pair per guild.
    public final AudioPlayer player;
    public final TrackScheduler scheduler;
    private final AudioPlayerSendHandler sendHandler;
    private final AtomicReference<ScheduledFuture<?>> disconnectTask;
    private final AtomicLong voicePingMs;
    private volatile VoiceConnectionGuard voiceGuard;

    public GuildMusicManager(AudioPlayerManager manager) {
        this.player = manager.createPlayer();
        this.scheduler = new TrackScheduler(player);
        this.player.addListener(scheduler);
        this.sendHandler = new AudioPlayerSendHandler(player);
        this.disconnectTask = new AtomicReference<>();
        this.voicePingMs = new AtomicLong(-1L);
    }

    public AudioPlayerSendHandler getSendHandler() {
        return sendHandler;
    }

    public VoiceConnectionGuard getVoiceGuard() {
        return voiceGuard;
    }

    public void setVoiceGuard(VoiceConnectionGuard voiceGuard) {
        this.voiceGuard = voiceGuard;
    }

    public long getVoicePingMs() {
        return voicePingMs.get();
    }

    public void setVoicePingMs(long pingMs) {
        voicePingMs.set(pingMs);
    }

    public void scheduleDisconnect(ScheduledExecutorService executor, long delaySeconds, Runnable action) {
        ScheduledFuture<?> next = executor.schedule(() -> {
            disconnectTask.set(null);
            action.run();
        }, delaySeconds, TimeUnit.SECONDS);

        ScheduledFuture<?> previous = disconnectTask.getAndSet(next);
        if (previous != null) {
            previous.cancel(false);
        }
    }

    public void cancelScheduledDisconnect() {
        ScheduledFuture<?> previous = disconnectTask.getAndSet(null);
        if (previous != null) {
            previous.cancel(false);
        }
    }

    public void stopAndClear() {
        cancelScheduledDisconnect();
        voicePingMs.set(-1L);
        sendHandler.resetSilenceState();
        scheduler.clearQueue();
        player.stopTrack();
        player.setPaused(false);
    }

    public void destroy() {
        VoiceConnectionGuard guard = this.voiceGuard;
        if (guard != null) {
            guard.onIntentionalDisconnect();
        }
        stopAndClear();
        player.destroy();
    }
}

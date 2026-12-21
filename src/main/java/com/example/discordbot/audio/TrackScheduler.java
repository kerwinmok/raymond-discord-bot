package com.example.discordbot.audio;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;

import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;

public class TrackScheduler extends AudioEventAdapter {
    private static final Logger log = LoggerFactory.getLogger(TrackScheduler.class);
    public static final int MAX_CONSECUTIVE_TRACK_FAILURES = 3;

    public record TrackInfoView(
            String title,
            String author,
            String uri,
            String artworkUrl,
            long positionMs,
            long durationMs,
            boolean stream
    ) {
    }

    private final AudioPlayer player;
    private final BlockingQueue<AudioTrack> queue;
    private final AtomicInteger consecutiveFailures;
    private volatile MessageChannel lastChannel;
    private volatile Runnable onIdleCallback;
    private volatile Runnable onTrackActiveCallback;

    public TrackScheduler(AudioPlayer player) {
        this.player = player;
        this.queue = new LinkedBlockingQueue<>();
        this.consecutiveFailures = new AtomicInteger(0);
    }

    public void setNotificationChannel(MessageChannel channel) {
        this.lastChannel = channel;
    }

    public void setOnIdleCallback(Runnable callback) {
        this.onIdleCallback = callback;
    }

    public void setOnTrackActiveCallback(Runnable callback) {
        this.onTrackActiveCallback = callback;
    }

    public void queue(AudioTrack track) {
        consecutiveFailures.set(0);
        // Start immediately if idle (and clear any stale pause), otherwise preserve FIFO order.
        if (player.startTrack(track, true)) {
            player.setPaused(false);
            notifyTrackActive();
        } else {
            synchronized (queue) {
                queue.offer(track);
            }
            notifyTrackActive();
        }
    }

    public boolean skipTrack() {
        AudioTrack next;
        synchronized (queue) {
            next = queue.poll();
        }

        if (next != null) {
            player.startTrack(next, false);
            player.setPaused(false);
            notifyTrackActive();
            return true;
        }

        boolean hadTrack = player.getPlayingTrack() != null;
        player.startTrack(null, false);
        player.setPaused(false);
        notifyIdle();
        return hadTrack;
    }

    public void nextTrack() {
        skipTrack();
    }

    public boolean togglePause() {
        boolean paused = !player.isPaused();
        player.setPaused(paused);
        return paused;
    }

    public void setPaused(boolean paused) {
        player.setPaused(paused);
    }

    public boolean isPaused() {
        return player.isPaused();
    }

    public void clearQueue() {
        consecutiveFailures.set(0);
        synchronized (queue) {
            queue.clear();
        }
    }

    public boolean removeAt(int index) {
        if (index < 0) {
            return false;
        }

        synchronized (queue) {
            int i = 0;
            Iterator<AudioTrack> it = queue.iterator();
            while (it.hasNext()) {
                it.next();
                if (i == index) {
                    it.remove();
                    return true;
                }
                i++;
            }
        }
        return false;
    }

    public List<AudioTrack> getQueueSnapshot() {
        synchronized (queue) {
            return new ArrayList<>(queue);
        }
    }

    public List<TrackInfoView> getQueueView() {
        List<AudioTrack> snapshot = getQueueSnapshot();
        List<TrackInfoView> views = new ArrayList<>(snapshot.size());
        for (AudioTrack track : snapshot) {
            views.add(toView(track, 0L));
        }
        return views;
    }

    public TrackInfoView getCurrentTrackView() {
        AudioTrack current = player.getPlayingTrack();
        if (current == null) {
            return null;
        }
        return toView(current, current.getPosition());
    }

    public static TrackInfoView toView(AudioTrack track, long positionMs) {
        AudioTrackInfo info = track.getInfo();
        if (info == null) {
            return new TrackInfoView("Unknown track", "Unknown", null, null, Math.max(0L, positionMs), 0L, false);
        }
        return new TrackInfoView(
                info.title != null ? info.title : "Unknown track",
                info.author != null ? info.author : "Unknown",
                info.uri,
                info.artworkUrl,
                Math.max(0L, positionMs),
                Math.max(0L, info.length),
                info.isStream
        );
    }

    public static String formatDuration(long durationMs, boolean isStream) {
        if (isStream) {
            return "LIVE";
        }
        if (durationMs <= 0L) {
            return "0:00";
        }
        long totalSeconds = durationMs / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format("%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format("%d:%02d", minutes, seconds);
    }

    @Override
    public void onTrackStart(AudioPlayer player, AudioTrack track) {
        AudioTrackInfo info = track != null ? track.getInfo() : null;
        log.info("Started track '{}' (uri={})",
                info != null ? info.title : "unknown track",
                info != null ? info.uri : "n/a");
        notifyTrackActive();
    }

    @Override
    public void onTrackEnd(AudioPlayer player, AudioTrack track, AudioTrackEndReason endReason) {
        AudioTrackInfo info = track != null ? track.getInfo() : null;
        log.debug("Ended track '{}' (reason={})",
                info != null ? info.title : "unknown track", endReason);

        if (endReason == AudioTrackEndReason.FINISHED) {
            consecutiveFailures.set(0);
            skipTrack();
            return;
        }

        if (endReason == AudioTrackEndReason.LOAD_FAILED) {
            int failures = consecutiveFailures.incrementAndGet();
            if (failures >= MAX_CONSECUTIVE_TRACK_FAILURES) {
                log.error("Stopping playback after {} consecutive track load failures.", failures);
                clearQueue();
                notifyChannel("Stopped playback after " + MAX_CONSECUTIVE_TRACK_FAILURES
                        + " consecutive track failures. Check the link/source or bot logs.");
                notifyIdle();
                return;
            }
            skipTrack();
            return;
        }

        if (endReason.mayStartNext) {
            skipTrack();
        }
    }

    @Override
    public void onTrackException(AudioPlayer player, AudioTrack track, FriendlyException exception) {
        AudioTrackInfo info = track != null ? track.getInfo() : null;
        String title = info != null && info.title != null ? info.title : "unknown track";
        String uri = info != null && info.uri != null ? info.uri : "n/a";
        log.error("Playback error for '{}' (uri={}, severity={}): {}",
                title, uri, exception.severity, exception.getMessage(), exception);
        notifyChannel("Playback error for **" + title + "**: " + exception.getMessage());
    }

    @Override
    public void onTrackStuck(AudioPlayer player, AudioTrack track, long thresholdMs) {
        AudioTrackInfo info = track != null ? track.getInfo() : null;
        String title = info != null && info.title != null ? info.title : "unknown track";
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= MAX_CONSECUTIVE_TRACK_FAILURES) {
            log.error("Track '{}' got stuck for {} ms ({} consecutive failures); stopping queue.",
                    title, thresholdMs, failures);
            clearQueue();
            player.startTrack(null, false);
            notifyChannel("Stopped playback after " + MAX_CONSECUTIVE_TRACK_FAILURES
                    + " consecutive stuck/failed tracks. Check the link/source or bot logs.");
            notifyIdle();
            return;
        }

        log.warn("Track '{}' got stuck for {} ms (failure {}/{}); skipping.",
                title, thresholdMs, failures, MAX_CONSECUTIVE_TRACK_FAILURES);
        notifyChannel("Track **" + title + "** got stuck; skipping to the next track.");
        skipTrack();
    }

    public int getConsecutiveFailures() {
        return consecutiveFailures.get();
    }

    public void notifyChannel(String message) {
        MessageChannel channel = this.lastChannel;
        if (channel != null) {
            channel.sendMessage(message).queue(
                    ignored -> { },
                    error -> log.debug("Could not send playback notification: {}", error.getMessage())
            );
        }
    }

    private void notifyIdle() {
        Runnable callback = this.onIdleCallback;
        if (callback != null) {
            callback.run();
        }
    }

    private void notifyTrackActive() {
        Runnable callback = this.onTrackActiveCallback;
        if (callback != null) {
            callback.run();
        }
    }
}

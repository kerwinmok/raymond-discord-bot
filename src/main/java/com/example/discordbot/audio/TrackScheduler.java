package com.example.discordbot.audio;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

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
    private volatile MessageChannel lastChannel;
    private volatile Runnable onIdleCallback;
    private volatile Runnable onTrackActiveCallback;

    public TrackScheduler(AudioPlayer player) {
        this.player = player;
        this.queue = new LinkedBlockingQueue<>();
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
        notifyTrackActive();
    }

    @Override
    public void onTrackEnd(AudioPlayer player, AudioTrack track, AudioTrackEndReason endReason) {
        if (endReason.mayStartNext) {
            skipTrack();
        }
    }

    @Override
    public void onTrackException(AudioPlayer player, AudioTrack track, FriendlyException exception) {
        String title = track != null && track.getInfo() != null ? track.getInfo().title : "unknown track";
        log.error("Playback error for '{}' (severity={}): {}", title, exception.severity, exception.getMessage(), exception);
        notifyChannel("Playback error for **" + title + "**: " + exception.getMessage());
    }

    @Override
    public void onTrackStuck(AudioPlayer player, AudioTrack track, long thresholdMs) {
        String title = track != null && track.getInfo() != null ? track.getInfo().title : "unknown track";
        log.warn("Track '{}' got stuck for {} ms; skipping.", title, thresholdMs);
        notifyChannel("Track **" + title + "** got stuck; skipping to the next track.");
        skipTrack();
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

    private void notifyChannel(String message) {
        MessageChannel channel = this.lastChannel;
        if (channel != null) {
            channel.sendMessage(message).queue(
                    ignored -> { },
                    error -> log.debug("Could not send playback notification: {}", error.getMessage())
            );
        }
    }
}

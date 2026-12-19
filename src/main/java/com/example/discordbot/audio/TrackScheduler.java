package com.example.discordbot.audio;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;

import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;

public class TrackScheduler extends AudioEventAdapter {
    private static final Logger log = LoggerFactory.getLogger(TrackScheduler.class);

    private final AudioPlayer player;
    private final BlockingQueue<AudioTrack> queue;
    private volatile MessageChannel lastChannel;

    public TrackScheduler(AudioPlayer player) {
        this.player = player;
        this.queue = new LinkedBlockingQueue<>();
    }

    public void setNotificationChannel(MessageChannel channel) {
        this.lastChannel = channel;
    }

    public void queue(AudioTrack track) {
        // Start immediately if idle, otherwise keep order in the queue.
        if (!player.startTrack(track, true)) {
            queue.offer(track);
        }
    }

    public void nextTrack() {
        player.startTrack(queue.poll(), false);
    }

    public void clearQueue() {
        queue.clear();
    }

    @Override
    public void onTrackEnd(AudioPlayer player, AudioTrack track, AudioTrackEndReason endReason) {
        // Auto-advance when the previous track ended naturally or failed to load.
        if (endReason.mayStartNext) {
            nextTrack();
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
        nextTrack();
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

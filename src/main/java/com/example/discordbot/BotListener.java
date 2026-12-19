package com.example.discordbot;

import java.util.List;

import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.discordbot.audio.GuildMusicManager;
import com.example.discordbot.audio.PlayerManager;
import com.example.discordbot.audio.TrackScheduler;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.events.guild.voice.GuildVoiceUpdateEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

public class BotListener extends ListenerAdapter {
    private static final Logger log = LoggerFactory.getLogger(BotListener.class);
    private static final String PREFIX = "!";
    private static final int MAX_QUEUE_DISPLAY = 10;

    @Override
    public void onGuildVoiceUpdate(@NotNull GuildVoiceUpdateEvent event) {
        Guild guild = event.getGuild();
        long selfId = event.getJDA().getSelfUser().getIdLong();

        if (event.getMember().getIdLong() == selfId) {
            if (event.getChannelLeft() != null && event.getChannelJoined() == null) {
                log.info("Disconnected from voice channel '{}' in guild '{}'; clearing queue.",
                        event.getChannelLeft().getName(), guild.getName());
                GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(guild.getIdLong());
                if (musicManager != null) {
                    musicManager.stopAndClear();
                }
            } else if (event.getChannelJoined() != null) {
                checkAloneState(guild, event.getChannelJoined());
            }
            return;
        }

        AudioChannel botChannel = guild.getAudioManager().getConnectedChannel();
        if (botChannel == null) {
            return;
        }

        if (botChannel.equals(event.getChannelLeft()) || botChannel.equals(event.getChannelJoined())) {
            checkAloneState(guild, botChannel);
        }
    }

    @Override
    public void onMessageReceived(@NotNull MessageReceivedEvent event) {
        if (event.getAuthor().isBot() || !event.isFromGuild()) {
            return;
        }

        String raw = event.getMessage().getContentRaw().trim();
        if (!raw.startsWith(PREFIX)) {
            return;
        }

        if (raw.startsWith("!http://") || raw.startsWith("!https://")) {
            event.getChannel().sendMessage("Use: !play <url or search query>").queue();
            return;
        }

        if (matchesCommand(raw, "!play") || matchesCommand(raw, "!p")) {
            String cmd = matchesCommand(raw, "!play") ? "!play" : "!p";
            handlePlay(event, getCommandArgument(raw, cmd));
            return;
        }

        if (matchesCommand(raw, "!pause")) {
            handlePause(event, true);
            return;
        }

        if (matchesCommand(raw, "!resume")) {
            handlePause(event, false);
            return;
        }

        if (matchesCommand(raw, "!skip") || matchesCommand(raw, "!s")) {
            handleSkip(event);
            return;
        }

        if (matchesCommand(raw, "!stop") || matchesCommand(raw, "!leave") || matchesCommand(raw, "!dc")) {
            handleStop(event);
            return;
        }

        if (matchesCommand(raw, "!queue") || matchesCommand(raw, "!q")) {
            handleQueue(event);
            return;
        }

        if (matchesCommand(raw, "!np") || matchesCommand(raw, "!nowplaying")) {
            handleNowPlaying(event);
            return;
        }

        if (matchesCommand(raw, "!clear")) {
            GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManager(event.getGuild());
            musicManager.scheduler.clearQueue();
            event.getChannel().sendMessage("Cleared the upcoming queue.").queue();
            return;
        }

        if (matchesCommand(raw, "!volume") || matchesCommand(raw, "!vol")) {
            String cmd = matchesCommand(raw, "!volume") ? "!volume" : "!vol";
            handleVolume(event, getCommandArgument(raw, cmd));
            return;
        }

        if (matchesCommand(raw, "!say")) {
            handleSay(event, getCommandArgument(raw, "!say"));
            return;
        }

        if (matchesCommand(raw, "!help")) {
            handleHelp(event);
        }
    }

    private boolean matchesCommand(String raw, String command) {
        return raw.equalsIgnoreCase(command) || raw.toLowerCase().startsWith(command.toLowerCase() + " ");
    }

    private String getCommandArgument(String rawCommand, String commandName) {
        if (rawCommand.length() <= commandName.length()) {
            return "";
        }
        return rawCommand.substring(commandName.length()).trim();
    }

    private void handlePlay(MessageReceivedEvent event, String rawQuery) {
        String query = PlayerManager.normalizePlayInput(rawQuery);
        if (query.isBlank()) {
            event.getChannel().sendMessage("Usage: !play <url or search query>").queue();
            return;
        }

        Member member = event.getMember();
        if (member == null) {
            event.getChannel().sendMessage("Join a voice channel first.").queue();
            return;
        }

        GuildVoiceState voiceState = member.getVoiceState();
        if (voiceState == null || !voiceState.inAudioChannel()) {
            event.getChannel().sendMessage("Join a voice channel first.").queue();
            return;
        }

        AudioChannel voiceChannel = voiceState.getChannel();
        if (voiceChannel == null) {
            event.getChannel().sendMessage("Join a voice channel first.").queue();
            return;
        }

        Guild guild = event.getGuild();
        String connectError = PlayerManager.getInstance().connectToVoiceChannel(guild, voiceChannel);
        if (connectError != null) {
            event.getChannel().sendMessage(connectError).queue();
            return;
        }

        PlayerManager.getInstance().loadAndPlay(guild, event.getChannel(), query);
    }

    private void handlePause(MessageReceivedEvent event, boolean pause) {
        GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(event.getGuild().getIdLong());
        if (musicManager == null || musicManager.player.getPlayingTrack() == null) {
            event.getChannel().sendMessage("Nothing is playing right now.").queue();
            return;
        }

        musicManager.scheduler.setPaused(pause);
        event.getChannel().sendMessage(pause ? "Paused playback." : "Resumed playback.").queue();
    }

    private void handleSkip(MessageReceivedEvent event) {
        GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(event.getGuild().getIdLong());
        if (musicManager == null || !musicManager.scheduler.skipTrack()) {
            event.getChannel().sendMessage("Nothing is playing right now.").queue();
            return;
        }

        event.getChannel().sendMessage("Skipped the current track.").queue();
    }

    private void handleStop(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(guild.getIdLong());
        if (musicManager != null) {
            musicManager.stopAndClear();
        }
        guild.getAudioManager().closeAudioConnection();
        event.getChannel().sendMessage("Stopped playback and cleared the queue.").queue();
    }

    private void handleNowPlaying(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(guild.getIdLong());
        TrackScheduler.TrackInfoView current = musicManager != null ? musicManager.scheduler.getCurrentTrackView() : null;
        if (current == null) {
            event.getChannel().sendMessage("Nothing is playing right now.").queue();
            return;
        }

        String pos = TrackScheduler.formatDuration(current.positionMs(), false);
        String total = TrackScheduler.formatDuration(current.durationMs(), current.stream());
        String status = musicManager.scheduler.isPaused() ? "Paused" : "Playing";
        int volume = musicManager.player.getVolume();
        event.getChannel().sendMessage(status + ": **" + current.title() + "** (`" + pos + " / " + total + "`, vol `" + volume + "%`)").queue();
    }

    private void handleQueue(MessageReceivedEvent event) {
        GuildMusicManager musicManager = PlayerManager.getInstance().getGuildMusicManagerIfPresent(event.getGuild().getIdLong());
        if (musicManager == null) {
            event.getChannel().sendMessage("The queue is empty.").queue();
            return;
        }

        TrackScheduler.TrackInfoView current = musicManager.scheduler.getCurrentTrackView();
        List<AudioTrack> upcoming = musicManager.scheduler.getQueueSnapshot();
        if (current == null && upcoming.isEmpty()) {
            event.getChannel().sendMessage("The queue is empty.").queue();
            return;
        }

        StringBuilder sb = new StringBuilder();
        if (current != null) {
            sb.append("Now playing: **").append(current.title()).append("** (")
                    .append(TrackScheduler.formatDuration(current.durationMs(), current.stream())).append(")\n");
        }
        if (!upcoming.isEmpty()) {
            sb.append("Up next:\n");
            int limit = Math.min(upcoming.size(), MAX_QUEUE_DISPLAY);
            for (int i = 0; i < limit; i++) {
                TrackScheduler.TrackInfoView item = TrackScheduler.toView(upcoming.get(i), 0L);
                sb.append(i + 1).append(". ").append(item.title()).append(" (")
                        .append(TrackScheduler.formatDuration(item.durationMs(), item.stream())).append(")\n");
            }
            if (upcoming.size() > limit) {
                sb.append("...and ").append(upcoming.size() - limit).append(" more.");
            }
        }
        event.getChannel().sendMessage(sb.toString().trim()).queue();
    }

    private void handleSay(MessageReceivedEvent event, String content) {
        Member member = event.getMember();
        if (member == null || !member.hasPermission(Permission.MANAGE_SERVER)) {
            event.getChannel().sendMessage("You need the Manage Server permission to use !say.").queue();
            return;
        }

        if (content.isBlank()) {
            event.getChannel().sendMessage("Usage: !say <message>").queue();
            return;
        }

        event.getChannel().sendMessage(content).queue();
    }

    private void handleVolume(MessageReceivedEvent event, String rawVolume) {
        Guild guild = event.getGuild();

        if (rawVolume.isBlank()) {
            int current = PlayerManager.getInstance().getVolume(guild);
            event.getChannel().sendMessage("Current volume: " + current + "%").queue();
            return;
        }

        Integer parsed = parseInteger(rawVolume);
        if (parsed == null) {
            event.getChannel().sendMessage("Usage: !volume <0-150>").queue();
            return;
        }

        int applied = PlayerManager.getInstance().setVolume(guild, parsed);
        event.getChannel().sendMessage("Volume set to " + applied + "%").queue();
    }

    private void handleHelp(MessageReceivedEvent event) {
        String help = """
                Commands:
                `!play <url or search>` (`!p`) - Play or queue a track / playlist
                `!pause` / `!resume` - Pause or resume playback
                `!skip` (`!s`) - Skip the current track
                `!stop` (`!leave`, `!dc`) - Stop playback, clear queue, and leave voice
                `!queue` (`!q`) - Show now playing and upcoming tracks
                `!np` - Show the current track progress and volume
                `!clear` - Clear upcoming tracks
                `!volume [0-150]` (`!vol`) - View or set guild volume
                `!say <message>` - Send a message as the bot (Manage Server)""";
        event.getChannel().sendMessage(help).queue();
    }

    private void checkAloneState(Guild guild, AudioChannel botChannel) {
        long listeners = botChannel.getMembers().stream()
                .filter(member -> !member.getUser().isBot())
                .count();
        if (listeners == 0) {
            PlayerManager.getInstance().scheduleAloneDisconnect(guild, PlayerManager.ALONE_DISCONNECT_SECONDS);
        } else {
            PlayerManager.getInstance().cancelScheduledDisconnect(guild);
        }
    }

    private Integer parseInteger(String rawValue) {
        try {
            return Integer.parseInt(rawValue.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

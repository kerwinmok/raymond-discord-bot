package com.example.discordbot.audio;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.http.client.config.RequestConfig;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.discordbot.BotConfig;
import com.sedmelluq.discord.lavaplayer.player.AudioConfiguration;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;

import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.clients.AndroidVrWithThumbnail;
import dev.lavalink.youtube.clients.IosWithThumbnail;
import dev.lavalink.youtube.clients.MusicWithThumbnail;
import dev.lavalink.youtube.clients.TvHtml5SimplyWithThumbnail;
import dev.lavalink.youtube.clients.Web;
import dev.lavalink.youtube.clients.WebEmbeddedWithThumbnail;
import dev.lavalink.youtube.clients.WebWithThumbnail;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.audio.hooks.ConnectionListener;
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.managers.AudioManager;

public class PlayerManager {
    private static final Logger log = LoggerFactory.getLogger(PlayerManager.class);

    public static final int MIN_VOLUME = 0;
    public static final int MAX_VOLUME = 150;
    public static final int DEFAULT_VOLUME = 100;

    public static final int FRAME_BUFFER_DURATION_MS = 1000;
    public static final long TRACK_STUCK_THRESHOLD_MS = 10_000L;
    public static final int ITEM_LOADER_THREADS = 4;
    public static final int HTTP_CONNECT_TIMEOUT_MS = 5000;
    public static final int HTTP_SOCKET_TIMEOUT_MS = 10000;
    public static final int MAX_PLAYLIST_ENQUEUE = 50;
    public static final long IDLE_DISCONNECT_SECONDS = 300L;
    public static final long ALONE_DISCONNECT_SECONDS = 30L;

    private static final String QUEUED_MESSAGE_PREFIX = "Queued: **";

    private static PlayerManager instance;

    private final AudioPlayerManager audioPlayerManager;
    private final YoutubeAudioSourceManager youtubeSourceManager;
    private final Map<Long, GuildMusicManager> musicManagers;
    private final ScheduledExecutorService idleScheduler;

    public record LoadOutcome(
            boolean success,
            String message,
            TrackScheduler.TrackInfoView track,
            int queuedCount
    ) {
    }

    @SuppressWarnings("deprecation")
    private PlayerManager() {
        this.audioPlayerManager = new DefaultAudioPlayerManager();
        this.audioPlayerManager.setFrameBufferDuration(FRAME_BUFFER_DURATION_MS);
        this.audioPlayerManager.setTrackStuckThreshold(TRACK_STUCK_THRESHOLD_MS);
        this.audioPlayerManager.setItemLoaderThreadPoolSize(ITEM_LOADER_THREADS);

        AudioConfiguration config = this.audioPlayerManager.getConfiguration();
        config.setFilterHotSwapEnabled(true);
        config.setOpusEncodingQuality(AudioConfiguration.OPUS_QUALITY_MAX);
        config.setResamplingQuality(AudioConfiguration.ResamplingQuality.HIGH);

        this.audioPlayerManager.setHttpRequestConfigurator(requestConfig ->
                RequestConfig.copy(requestConfig)
                        .setConnectTimeout(HTTP_CONNECT_TIMEOUT_MS)
                        .setSocketTimeout(HTTP_SOCKET_TIMEOUT_MS)
                        .build()
        );

        // Keep WebWithThumbnail before IosWithThumbnail so ytsearch: works reliably.
        this.youtubeSourceManager = new YoutubeAudioSourceManager(
                true,
                new MusicWithThumbnail(),
                new AndroidVrWithThumbnail(),
                new TvHtml5SimplyWithThumbnail(),
                new WebWithThumbnail(),
                new WebEmbeddedWithThumbnail(),
                new IosWithThumbnail()
        );
        this.audioPlayerManager.registerSourceManager(this.youtubeSourceManager);
        AudioSourceManagers.registerRemoteSources(
                this.audioPlayerManager,
                com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager.class
        );

        this.musicManagers = new ConcurrentHashMap<>();
        AtomicInteger threadCount = new AtomicInteger();
        this.idleScheduler = Executors.newScheduledThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "voice-lifecycle-" + threadCount.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    public static synchronized PlayerManager getInstance() {
        if (instance == null) {
            instance = new PlayerManager();
        }
        return instance;
    }

    public static synchronized void configure(BotConfig config) {
        if (config == null) {
            return;
        }

        PlayerManager manager = getInstance();
        String refreshToken = config.getYoutubeRefreshToken();
        if (refreshToken != null) {
            try {
                manager.youtubeSourceManager.useOauth2(refreshToken, true);
                log.info("Configured YouTube OAuth2 refresh token.");
            } catch (Exception e) {
                log.warn("Failed to configure YouTube OAuth2 token: {}", e.getMessage());
            }
        }

        String poToken = config.getYoutubePoToken();
        String visitorData = config.getYoutubeVisitorData();
        if (poToken != null && visitorData != null) {
            try {
                Web.setPoTokenAndVisitorData(poToken, visitorData);
                log.info("Configured YouTube Web poToken and visitorData.");
            } catch (Exception e) {
                log.warn("Failed to configure YouTube poToken/visitorData: {}", e.getMessage());
            }
        }
    }

    public AudioPlayerManager getAudioPlayerManager() {
        return audioPlayerManager;
    }

    public GuildMusicManager getGuildMusicManagerIfPresent(long guildId) {
        return musicManagers.get(guildId);
    }

    public AudioPlayerSendHandler getSendHandlerIfPresent(long guildId) {
        GuildMusicManager manager = musicManagers.get(guildId);
        return manager != null ? manager.getSendHandler() : null;
    }

    public GuildMusicManager getGuildMusicManager(Guild guild) {
        GuildMusicManager guildMusicManager = musicManagers.computeIfAbsent(guild.getIdLong(), id -> {
            GuildMusicManager created = new GuildMusicManager(audioPlayerManager);
            created.player.setVolume(DEFAULT_VOLUME);
            created.scheduler.setOnIdleCallback(() -> scheduleIdleDisconnect(guild, created, IDLE_DISCONNECT_SECONDS));
            created.scheduler.setOnTrackActiveCallback(created::cancelScheduledDisconnect);
            VoiceConnectionGuard guard = new VoiceConnectionGuard(guild.getName(), idleScheduler, new VoiceConnectionGuard.Actions() {
                @Override
                public void openConnection(AudioChannel channel) {
                    AudioManager am = guild.getAudioManager();
                    am.setAutoReconnect(false);
                    am.setConnectTimeout(VoiceConnectionGuard.CONNECT_TIMEOUT_MS);
                    am.setSendingHandler(created.getSendHandler());
                    if (!am.isSelfDeafened()) {
                        am.setSelfDeafened(true);
                    }
                    am.openAudioConnection(channel);
                }

                @Override
                public void closeConnection() {
                    guild.getAudioManager().closeAudioConnection();
                }

                @Override
                public void pausePlaybackForReconnect() {
                    if (created.player.getPlayingTrack() != null && !created.player.isPaused()) {
                        created.player.setPaused(true);
                    }
                }

                @Override
                public void resumePlaybackAfterReconnect() {
                    if (created.player.getPlayingTrack() != null && created.player.isPaused()) {
                        created.player.setPaused(false);
                    }
                }

                @Override
                public void stopAndClearPlayback() {
                    created.stopAndClear();
                }

                @Override
                public void notifyTextChannel(String message) {
                    created.scheduler.notifyChannel(message);
                }

                @Override
                public void updateVoicePing(long pingMs) {
                    created.setVoicePingMs(pingMs);
                }
            });
            created.setVoiceGuard(guard);
            return created;
        });

        AudioManager audioManager = guild.getAudioManager();
        if (audioManager.getSendingHandler() != guildMusicManager.getSendHandler()) {
            audioManager.setSendingHandler(guildMusicManager.getSendHandler());
        }
        return guildMusicManager;
    }

    public int getVolume(Guild guild) {
        return getGuildMusicManager(guild).player.getVolume();
    }

    public int setVolume(Guild guild, int requestedVolume) {
        GuildMusicManager musicManager = getGuildMusicManager(guild);
        int clampedVolume = clampVolume(requestedVolume);
        musicManager.player.setVolume(clampedVolume);
        return clampedVolume;
    }

    public String connectToVoiceChannel(Guild guild, AudioChannel voiceChannel) {
        return connectToVoiceChannel(guild, voiceChannel, null);
    }

    public String connectToVoiceChannel(Guild guild, AudioChannel voiceChannel, @Nullable MessageChannel notificationChannel) {
        if (!guild.getSelfMember().hasPermission(voiceChannel, Permission.VOICE_CONNECT, Permission.VOICE_SPEAK)) {
            return "I need Connect and Speak permissions in that voice channel.";
        }

        AudioManager audioManager = guild.getAudioManager();
        GuildMusicManager musicManager = getGuildMusicManager(guild);
        if (notificationChannel != null) {
            musicManager.scheduler.setNotificationChannel(notificationChannel);
        }
        audioManager.setSendingHandler(musicManager.getSendHandler());
        // Disable JDA's unbounded auto-reconnect so VoiceConnectionGuard enforces retry limits and backoff.
        audioManager.setAutoReconnect(false);
        audioManager.setConnectTimeout(VoiceConnectionGuard.CONNECT_TIMEOUT_MS);
        if (!audioManager.isSelfDeafened()) {
            audioManager.setSelfDeafened(true);
        }
        ensureConnectionListener(audioManager, guild, musicManager);

        if (shouldOpenAudioConnection(audioManager, voiceChannel)) {
            VoiceConnectionGuard guard = musicManager.getVoiceGuard();
            if (guard != null) {
                guard.beginUserConnect(voiceChannel);
            }
            log.info("Opening voice connection in guild '{}' to channel '{}'.", guild.getName(), voiceChannel.getName());
            audioManager.openAudioConnection(voiceChannel);
        }
        return null;
    }

    public void disconnectFromVoice(Guild guild) {
        GuildMusicManager musicManager = musicManagers.get(guild.getIdLong());
        if (musicManager != null) {
            VoiceConnectionGuard guard = musicManager.getVoiceGuard();
            if (guard != null) {
                guard.onIntentionalDisconnect();
            }
            musicManager.stopAndClear();
        }
        guild.getAudioManager().closeAudioConnection();
    }

    public void handleSelfVoiceChannelLeft(Guild guild, AudioChannel leftChannel) {
        GuildMusicManager musicManager = musicManagers.get(guild.getIdLong());
        if (musicManager == null) {
            return;
        }
        VoiceConnectionGuard guard = musicManager.getVoiceGuard();
        if (guard != null && !guard.onSelfVoiceChannelLeft()) {
            log.info("Transient voice leave from '{}' in guild '{}' while reconnect is pending; keeping queue.",
                    leftChannel.getName(), guild.getName());
            return;
        }
        log.info("Disconnected from voice channel '{}' in guild '{}'; clearing queue.",
                leftChannel.getName(), guild.getName());
        musicManager.stopAndClear();
    }

    public CompletableFuture<LoadOutcome> loadAndPlay(Guild guild, @Nullable MessageChannel channel, String rawInput) {
        String normalized = normalizePlayInput(rawInput);
        if (normalized.isBlank()) {
            if (channel != null) {
                channel.sendMessage("Usage: !play <url or search query>").queue();
            }
            return CompletableFuture.completedFuture(
                    new LoadOutcome(false, "Provide a YouTube/audio URL or search query.", null, 0)
            );
        }

        String identifier = toLoadIdentifier(normalized);
        GuildMusicManager musicManager = getGuildMusicManager(guild);
        musicManager.cancelScheduledDisconnect();
        if (channel != null) {
            musicManager.scheduler.setNotificationChannel(channel);
        }

        CompletableFuture<LoadOutcome> result = new CompletableFuture<>();
        audioPlayerManager.loadItemOrdered(musicManager, identifier, new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                musicManager.scheduler.queue(track);
                TrackScheduler.TrackInfoView view = TrackScheduler.toView(track, 0L);
                log.info("Queued track '{}' in guild '{}' (source={}).", view.title(), guild.getName(), identifier);
                String message = QUEUED_MESSAGE_PREFIX + view.title() + "**";
                sendIfPresent(channel, message);
                result.complete(new LoadOutcome(true, "Queued: " + view.title(), view, 1));
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                List<AudioTrack> tracks = playlist.getTracks();
                if (tracks == null || tracks.isEmpty()) {
                    log.warn("No tracks found for '{}' in guild '{}'.", identifier, guild.getName());
                    String message = "Nothing found for that query.";
                    sendIfPresent(channel, message);
                    result.complete(new LoadOutcome(false, message, null, 0));
                    return;
                }

                if (playlist.isSearchResult()) {
                    AudioTrack track = tracks.get(0);
                    musicManager.scheduler.queue(track);
                    TrackScheduler.TrackInfoView view = TrackScheduler.toView(track, 0L);
                    log.info("Queued search result '{}' in guild '{}' (query={}).", view.title(), guild.getName(), identifier);
                    sendIfPresent(channel, QUEUED_MESSAGE_PREFIX + view.title() + "**");
                    result.complete(new LoadOutcome(true, "Queued: " + view.title(), view, 1));
                    return;
                }

                AudioTrack selected = playlist.getSelectedTrack();
                if (selected != null) {
                    musicManager.scheduler.queue(selected);
                    TrackScheduler.TrackInfoView view = TrackScheduler.toView(selected, 0L);
                    log.info("Queued selected playlist track '{}' in guild '{}' (source={}).", view.title(), guild.getName(), identifier);
                    sendIfPresent(channel, QUEUED_MESSAGE_PREFIX + view.title() + "**");
                    result.complete(new LoadOutcome(true, "Queued: " + view.title(), view, 1));
                    return;
                }

                int count = Math.min(tracks.size(), MAX_PLAYLIST_ENQUEUE);
                for (int i = 0; i < count; i++) {
                    musicManager.scheduler.queue(tracks.get(i));
                }
                String playlistName = playlist.getName() != null ? playlist.getName() : "playlist";
                TrackScheduler.TrackInfoView firstView = TrackScheduler.toView(tracks.get(0), 0L);
                log.info("Queued {} tracks from playlist '{}' in guild '{}'.", count, playlistName, guild.getName());
                sendIfPresent(channel, "Queued **" + count + "** tracks from **" + playlistName + "**.");
                result.complete(new LoadOutcome(true, "Queued " + count + " tracks from " + playlistName, firstView, count));
            }

            @Override
            public void noMatches() {
                log.warn("No matches for '{}' in guild '{}'.", identifier, guild.getName());
                String message = "Nothing found for that query.";
                sendIfPresent(channel, message);
                result.complete(new LoadOutcome(false, message, null, 0));
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                String rootCause = exception.getCause() != null ? exception.getCause().getMessage() : "none";
                log.error("Failed to load '{}' in guild '{}' (severity={}, cause={}): {}",
                        identifier, guild.getName(), exception.severity, rootCause, exception.getMessage(), exception);
                String message = "Could not load track: " + exception.getMessage();
                sendIfPresent(channel, message);
                result.complete(new LoadOutcome(false, message, null, 0));
            }
        });
        return result;
    }

    public void scheduleAloneDisconnect(Guild guild, long delaySeconds) {
        GuildMusicManager musicManager = musicManagers.get(guild.getIdLong());
        if (musicManager == null) {
            return;
        }
        musicManager.scheduleDisconnect(idleScheduler, delaySeconds, () -> {
            AudioManager audioManager = guild.getAudioManager();
            if (audioManager.isConnected()) {
                log.info("No listeners left in voice channel for guild '{}'; disconnecting.", guild.getName());
                disconnectFromVoice(guild);
            }
        });
    }

    public void cancelScheduledDisconnect(Guild guild) {
        GuildMusicManager musicManager = musicManagers.get(guild.getIdLong());
        if (musicManager != null) {
            musicManager.cancelScheduledDisconnect();
        }
    }

    private void scheduleIdleDisconnect(Guild guild, GuildMusicManager musicManager, long delaySeconds) {
        if (idleScheduler.isShutdown()) {
            return;
        }
        musicManager.scheduleDisconnect(idleScheduler, delaySeconds, () -> {
            AudioManager audioManager = guild.getAudioManager();
            if (audioManager.isConnected() && musicManager.player.getPlayingTrack() == null) {
                log.info("Idle timeout reached in guild '{}'; disconnecting from voice.", guild.getName());
                disconnectFromVoice(guild);
            }
        });
    }

    private void ensureConnectionListener(AudioManager audioManager, Guild guild, GuildMusicManager musicManager) {
        if (audioManager.getConnectionListener() != null) {
            return;
        }

        audioManager.setConnectionListener(new ConnectionListener() {
            @Override
            public void onPing(long ping) {
                musicManager.setVoicePingMs(ping);
            }

            @Override
            public void onStatusChange(ConnectionStatus status) {
                VoiceConnectionGuard guard = musicManager.getVoiceGuard();
                if (guard != null) {
                    guard.onStatusChange(status);
                } else {
                    log.info("Voice connection status in guild '{}': {}", guild.getName(), status);
                }
                if (status == ConnectionStatus.CONNECTED && musicManager.player.getPlayingTrack() != null) {
                    musicManager.cancelScheduledDisconnect();
                }
            }
        });
    }

    public static boolean shouldOpenAudioConnection(AudioManager audioManager, AudioChannel targetChannel) {
        ConnectionStatus status = audioManager.getConnectionStatus();
        AudioChannel connectedChannel = audioManager.getConnectedChannel();

        if (status == ConnectionStatus.CONNECTED && isSameChannel(connectedChannel, targetChannel)) {
            return false;
        }

        return switch (status) {
            case CONNECTING_AWAITING_ENDPOINT,
                    CONNECTING_AWAITING_WEBSOCKET_CONNECT,
                    CONNECTING_AWAITING_AUTHENTICATION,
                    CONNECTING_ATTEMPTING_UDP_DISCOVERY,
                    CONNECTING_AWAITING_READY -> false;
            default -> true;
        };
    }

    private static boolean isSameChannel(AudioChannel first, AudioChannel second) {
        return first != null && second != null && first.getId().equals(second.getId());
    }

    public static String normalizePlayInput(String rawInput) {
        if (rawInput == null) {
            return "";
        }

        String value = rawInput.trim();
        while (true) {
            String lower = value.toLowerCase();

            if (lower.startsWith("!play ")) {
                value = value.substring(6).trim();
                continue;
            }
            if (lower.equals("!play")) {
                return "";
            }
            if (lower.startsWith("play ")) {
                value = value.substring(5).trim();
                continue;
            }
            if (value.startsWith("!")) {
                value = value.substring(1).trim();
                continue;
            }
            if (value.startsWith("<") && value.endsWith(">") && value.length() > 2) {
                value = value.substring(1, value.length() - 1).trim();
                continue;
            }

            break;
        }

        return value;
    }

    public static boolean looksLikeUrl(String value) {
        if (value == null) {
            return false;
        }
        String lower = value.toLowerCase();
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    public static String toLoadIdentifier(String normalizedInput) {
        if (normalizedInput == null || normalizedInput.isBlank()) {
            return "";
        }
        if (looksLikeUrl(normalizedInput)) {
            return normalizedInput;
        }
        return "ytsearch:" + normalizedInput;
    }

    public static int clampVolume(int value) {
        if (value < MIN_VOLUME) {
            return MIN_VOLUME;
        }
        if (value > MAX_VOLUME) {
            return MAX_VOLUME;
        }
        return value;
    }

    public void resetAll() {
        for (GuildMusicManager manager : musicManagers.values()) {
            try {
                manager.destroy();
            } catch (Exception e) {
                log.debug("Failed to destroy guild music manager: {}", e.getMessage());
            }
        }
        musicManagers.clear();
    }

    public void shutdown() {
        resetAll();
        idleScheduler.shutdownNow();
        audioPlayerManager.shutdown();
    }

    private void sendIfPresent(@Nullable MessageChannel channel, String message) {
        if (channel != null) {
            channel.sendMessage(message).queue(
                    ignored -> { },
                    error -> log.debug("Could not send message to channel: {}", error.getMessage())
            );
        }
    }
}

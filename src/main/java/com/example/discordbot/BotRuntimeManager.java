package com.example.discordbot;

import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.discordbot.audio.GuardedAudioSendFactory;
import com.example.discordbot.audio.PlayerManager;
import com.sedmelluq.discord.lavaplayer.jdaudp.NativeAudioSendFactory;
import com.sedmelluq.discord.lavaplayer.udpqueue.natives.UdpQueueManagerLibrary;

import moe.kyokobot.libdave.NativeDaveFactory;
import moe.kyokobot.libdave.jda.LDJDADaveSessionFactory;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.audio.AudioModuleConfig;
import net.dv8tion.jda.api.audio.factory.DefaultSendFactory;
import net.dv8tion.jda.api.audio.factory.IAudioSendFactory;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.requests.GatewayIntent;

public class BotRuntimeManager {
    private static final Logger log = LoggerFactory.getLogger(BotRuntimeManager.class);
    private static final Logger daveLog = LoggerFactory.getLogger("moe.kyokobot.libdave.native");
    private static final AtomicBoolean DAVE_LOG_SINK_INSTALLED = new AtomicBoolean(false);
    public static final int NATIVE_UDP_BUFFER_MS = 200;

    private final String token;
    private final boolean disableNativeUdp;
    private final Object lock;

    private volatile JDA jda;
    private volatile boolean daveEnabled;
    private volatile boolean nativeUdpQueueActive;

    public BotRuntimeManager(String token) {
        this(token, false);
    }

    public BotRuntimeManager(BotConfig config) {
        this(config.getToken(), config.isDisableNativeUdp());
    }

    private BotRuntimeManager(String token, boolean disableNativeUdp) {
        this.token = token;
        this.disableNativeUdp = disableNativeUdp;
        this.lock = new Object();
    }

    static IAudioSendFactory createAudioSendFactory() {
        return createAudioSendFactory(false);
    }

    static IAudioSendFactory createAudioSendFactory(boolean disableNativeUdp) {
        IAudioSendFactory rawFactory;
        if (disableNativeUdp) {
            log.info("BOT_DISABLE_NATIVE_UDP is enabled; using DefaultSendFactory.");
            rawFactory = new DefaultSendFactory();
        } else {
            try {
                UdpQueueManagerLibrary.getInstance();
                rawFactory = new NativeAudioSendFactory(NATIVE_UDP_BUFFER_MS);
            } catch (Throwable t) {
                log.warn("Native udpqueue send system unavailable ({}); falling back to DefaultSendFactory.", t.getMessage());
                rawFactory = new DefaultSendFactory();
            }
        }
        return new GuardedAudioSendFactory(rawFactory);
    }

    static void installDaveLogSinkOnce() {
        if (!DAVE_LOG_SINK_INSTALLED.compareAndSet(false, true)) {
            return;
        }
        try {
            NativeDaveFactory.setLogSink((severity, file, line, message) -> {
                switch (severity) {
                    case 3 -> daveLog.error("{}:{} {}", file, line, message);
                    case 2 -> daveLog.warn("{}:{} {}", file, line, message);
                    case 1 -> daveLog.debug("{}:{} {}", file, line, message);
                    default -> daveLog.trace("{}:{} {}", file, line, message);
                }
            });
            log.debug("Installed native libdave log sink.");
        } catch (Throwable t) {
            log.warn("Could not install native libdave log sink: {}", t.getMessage());
        }
    }

    static AudioModuleConfig createAudioModuleConfig() {
        return createAudioModuleConfig(false);
    }

    static AudioModuleConfig createAudioModuleConfig(boolean disableNativeUdp) {
        NativeDaveFactory.ensureAvailable();
        installDaveLogSinkOnce();
        IAudioSendFactory sendFactory = createAudioSendFactory(disableNativeUdp);
        return new AudioModuleConfig()
                .withDaveSessionFactory(new LDJDADaveSessionFactory(new NativeDaveFactory()))
                .withAudioSendFactory(sendFactory);
    }

    public String startBot() {
        synchronized (lock) {
            if (isOnlineUnsafe()) {
                return "Bot is already online.";
            }

            try {
                AudioModuleConfig audioConfig = createAudioModuleConfig(disableNativeUdp);
                this.daveEnabled = true;
                this.nativeUdpQueueActive = audioConfig.getAudioSendFactory() instanceof GuardedAudioSendFactory guarded
                        && guarded.getDelegate() instanceof NativeAudioSendFactory;

                JDA started = JDABuilder.createDefault(token)
                        .enableIntents(
                                GatewayIntent.GUILD_MESSAGES,
                                GatewayIntent.MESSAGE_CONTENT,
                                GatewayIntent.GUILD_VOICE_STATES
                        )
                        .setAudioModuleConfig(audioConfig)
                        .addEventListeners(new BotListener())
                        .build()
                        .awaitReady();

                this.jda = started;
                log.info("Bot is online as {} (DAVE={}, NativeUDP={}).",
                        started.getSelfUser().getName(), this.daveEnabled, this.nativeUdpQueueActive);
                return "Bot is now online.";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "Bot startup was interrupted.";
            } catch (Exception | UnsatisfiedLinkError e) {
                log.error("Failed to start bot", e);
                return "Failed to start bot: " + e.getMessage();
            }
        }
    }

    public String stopBot() {
        synchronized (lock) {
            JDA current = this.jda;
            if (current == null) {
                PlayerManager.getInstance().resetAll();
                return "Bot is already offline.";
            }

            for (Guild guild : current.getGuilds()) {
                try {
                    PlayerManager.getInstance().disconnectFromVoice(guild);
                } catch (Exception e) {
                    log.debug("Failed to close audio connection for guild '{}': {}", guild.getName(), e.getMessage());
                }
            }
            PlayerManager.getInstance().resetAll();

            current.shutdownNow();
            this.jda = null;
            return "Bot is now offline.";
        }
    }

    public boolean isOnline() {
        synchronized (lock) {
            return isOnlineUnsafe();
        }
    }

    public boolean isDaveEnabled() {
        return daveEnabled;
    }

    public boolean isNativeUdpQueueActive() {
        return nativeUdpQueueActive;
    }

    public long getGatewayPing() {
        JDA current = this.jda;
        if (current == null || current.getStatus() != JDA.Status.CONNECTED) {
            return -1L;
        }
        return current.getGatewayPing();
    }

    public String getBotTag() {
        JDA current = this.jda;
        if (current == null || current.getStatus() != JDA.Status.CONNECTED) {
            return null;
        }
        return current.getSelfUser().getName();
    }

    public String getStatusLabel() {
        synchronized (lock) {
            JDA current = this.jda;
            if (current == null) {
                return "OFFLINE";
            }

            return current.getStatus().name();
        }
    }

    public JDA getJda() {
        return this.jda;
    }

    private boolean isOnlineUnsafe() {
        JDA current = this.jda;
        if (current == null) {
            return false;
        }

        return current.getStatus() == JDA.Status.CONNECTED;
    }
}

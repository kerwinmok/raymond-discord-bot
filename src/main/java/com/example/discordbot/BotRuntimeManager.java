package com.example.discordbot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.discordbot.audio.PlayerManager;

import moe.kyokobot.libdave.NativeDaveFactory;
import moe.kyokobot.libdave.jda.LDJDADaveSessionFactory;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.audio.AudioModuleConfig;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.requests.GatewayIntent;

public class BotRuntimeManager {
    private static final Logger log = LoggerFactory.getLogger(BotRuntimeManager.class);

    private final String token;
    private final Object lock;

    private volatile JDA jda;

    public BotRuntimeManager(String token) {
        this.token = token;
        this.lock = new Object();
    }

    static AudioModuleConfig createAudioModuleConfig() {
        NativeDaveFactory.ensureAvailable();
        return new AudioModuleConfig()
                .withDaveSessionFactory(new LDJDADaveSessionFactory(new NativeDaveFactory()));
    }

    public String startBot() {
        synchronized (lock) {
            if (isOnlineUnsafe()) {
                return "Bot is already online.";
            }

            try {
                AudioModuleConfig audioConfig = createAudioModuleConfig();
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
            if (current == null || !isOnlineUnsafe()) {
                this.jda = null;
                return "Bot is already offline.";
            }

            for (Guild guild : current.getGuilds()) {
                try {
                    guild.getAudioManager().closeAudioConnection();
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

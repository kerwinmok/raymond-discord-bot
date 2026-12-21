package com.example.discordbot;

import com.example.discordbot.audio.PlayerManager;
import com.example.discordbot.web.WebControlServer;

public class BotMain {
    public static void main(String[] args) {
        BotConfig config = BotConfig.load();
        String token = config.getToken();

        if (token == null || token.isBlank()) {
            throw new IllegalStateException("Missing DISCORD_TOKEN");
        }

        PlayerManager.configure(config);

        BotRuntimeManager runtimeManager = new BotRuntimeManager(config);
        WebControlServer webServer = new WebControlServer(runtimeManager, config);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            webServer.stop();
            runtimeManager.stopBot();
            PlayerManager.getInstance().shutdown();
        }, "bot-shutdown"));

        webServer.start();

        if (config.isAutoStart()) {
            runtimeManager.startBot();
        }
    }
}

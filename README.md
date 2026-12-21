# Raymond Discord Bot (Java)

I built this project as a Discord music and utility bot in Java using JDA 6 + LavaPlayer, with a local browser console so I can manage runtime, play/queue audio, and send bot messages quickly.

## What this bot does

- Plays YouTube links, direct audio URLs, playlists, and search queries with `!play <url or search>` (`!p`)
- Controls playback with `!pause`, `!resume`, `!skip` (`!s`), `!stop` (`!leave`, `!dc`), `!clear`
- Shows live playback state and queue with `!np` and `!queue` (`!q`)
- Gets/sets guild volume with `!volume` and `!volume <0-150>` (`!vol`)
- Sends a bot message with `!say <message>` (permission-gated) and lists commands with `!help`
- Auto-disconnects when idle for 5 minutes or left alone in a voice channel for 30 seconds
- Hosts a local dark audio console (`127.0.0.1`) with live status polling, server/channel selectors, transport controls, volume slider, queue editing, and message/embed sending

## Screenshots

### Local Web Control Panel
![Local Web Control Panel](docs/images/web-panel.png)

Use **Start Bot** / **Stop Bot** at the top to manage the JDA runtime connection, pick a server and voice channel in the **Audio Deck** to queue/pause/skip/adjust volume (`0–150%`), or pick a text channel in the **Message Composer** to send messages and optional image embeds.

## Core architecture

- `BotConfig`: loads `.env` values with environment variable overrides
- `BotMain`: app entry point, config validation, optional auto-start, and graceful shutdown hook
- `BotRuntimeManager`: JDA lifecycle with `libdave-jvm` (DAVE E2EE) and `udpqueue` (native Rust audio send pacing)
- `BotListener`: command parsing, voice state tracking, and alone-in-channel disconnect
- `audio/*`: low-latency guild-scoped player manager, queue scheduler with consecutive failure breaker, bounded voice reconnect guard, direct-buffer send handler with Opus silence tail, JDA packet guard, and idle timers
- `web/WebControlServer` + `src/main/resources/web/*`: multi-threaded local HTTP server with cached static UI assets and JSON API (plus legacy form redirects)

## Audio pipeline & latency design

- **DAVE E2EE**: JDA 6.8 + `libdave-jvm` 0.2.1 with bundled Windows/Linux/macOS JNI binaries (works on Java 17+), plus native libdave log forwarding to SLF4J.
- **Zero-GC-stutter packet pacing**: `udpqueue` `NativeAudioSendFactory` (200 ms native Rust queue) with graceful fallback to JDA's default sender if natives cannot load or `BOT_DISABLE_NATIVE_UDP=true` is set.
- **Packet guard & Opus silence tail**: `GuardedAudioSendFactory` blocks JDA 6.8.0's idle/stale `PacketProvider` buffer when no fresh frame was produced, and `AudioPlayerSendHandler` sends 5 standard Opus silence frames (`0xF8 0xFF 0xFE`) when playback stops/pauses before going quiet.
- **Bounded voice reconnects**: JDA's unbounded auto-reconnect is disabled; `VoiceConnectionGuard` retries transient disconnects up to 3 times with backoff (`1 s`, `2.5 s`, `5 s`), requires 10 s of stability before resetting the failure count, preserves the queue across transient leave events, and aborts immediately on fatal statuses (missing permission, kicked, deleted channel, unsupported encryption).
- **Track failure breaker & logs**: `TrackScheduler` stops advancing after 3 consecutive failed/stuck tracks (10 s stuck threshold), and `simplelogger.properties` enables timestamped `DEBUG` logs for `AudioWebSocket`, `AudioConnection`, and `libdave`.
- **Zero-copy send frames**: `AudioPlayerSendHandler` uses a direct `ByteBuffer` so JDA does not copy every 20 ms Opus frame before encryption.
- **Responsive controls**: Lavaplayer runs with a 1000 ms frame buffer, filter hot-swap enabled (instant volume changes), high resampling/Opus encoding quality, and 5 s / 10 s HTTP timeouts for faster YouTube client fallback.

## Requirements

- Java 17+
- Maven 3.9+
- Discord bot token
- Discord Developer Portal **Message Content Intent** enabled

## Setup

Set your token via environment variable or a `.env` file in the repo root (see `.env.example`):

```text
DISCORD_TOKEN=your-token
```

Optional settings (supported in both environment variables and `.env`):

- `BOT_WEB_PORT` (default `8080`)
- `BOT_DEFAULT_CHANNEL_ID` (pre-fills the Channel ID field)
- `BOT_WEB_KEY` (protects panel write actions via `X-Panel-Key` / key input)
- `BOT_AUTO_START` (`true` to connect to Discord automatically on launch)
- `BOT_DISABLE_NATIVE_UDP` (`true` to force JDA's `DefaultSendFactory` instead of `udpqueue` for debugging)
- `YOUTUBE_REFRESH_TOKEN` (optional OAuth2 refresh token for `youtube-source`)
- `YOUTUBE_PO_TOKEN` and `YOUTUBE_VISITOR_DATA` (optional Web client PoToken pair to help avoid YouTube bot-check errors)

## Run

```powershell
mvnw.cmd exec:java -Dexec.mainClass=com.example.discordbot.BotMain
```

Web panel:

- `http://127.0.0.1:8080`

## Build & Test

```powershell
mvnw.cmd clean test package
java -jar target/discord-music-bot-1.0.0.jar
```

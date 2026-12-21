# Raymond Discord Bot

A self-hosted Java Discord music bot with reliable `!play` playback, DAVE end-to-end encrypted voice audio, bounded voice reconnects, low-latency native packet pacing, and a built-in dark web console for managing playback, queues, and channel messages from your browser.

## Highlights

- **Reliable `!play` music & playlists:** Plays YouTube links, direct audio URLs, playlists, and search queries with a consecutive track failure breaker (stops after 3 failed/stuck tracks), clear error reporting, and automatic idle/empty-channel disconnects.
- **Modern Discord voice stack (DAVE E2EE):** Built on JDA 6.8 with `libdave-jvm` end-to-end voice encryption, native log forwarding, and bundled Windows, Linux, and macOS libraries (Java 17+).
- **Low-latency audio pacing & clean silence handling:** Uses `udpqueue` native Rust packet pacing (`NativeAudioSendFactory`, 200 ms buffer with fallback), a packet guard against stale idle frames, 5 Opus silence tail frames on stop/pause, zero-copy direct send buffers, and hot-swap volume filtering (`0–150%`).
- **Bounded voice reconnect guard:** Replaces JDA's unbounded reconnect loop with up to 3 backed-off retries (`1 s`, `2.5 s`, `5 s`), preserves the queue across transient disconnects, and aborts cleanly on fatal errors (missing permissions, kicked, deleted channel).
- **Built-in local web console:** Dark browser UI hosted on `http://127.0.0.1:8080` with **Start / Stop Bot**, live gateway/voice status, server and voice channel pickers, transport controls, volume slider, queue editing, and a message/embed composer.

## Screenshots

### Local Web Control Panel
![Raymond Discord Bot dark local web control panel with Audio Deck and Message Composer](docs/images/web-panel.png)

### Discord Voice & Chat Playback
> **Screenshot needed:** Add `docs/images/discord-playback.png` (recommended `760–1000 px` wide showing `!play`, `!np`, or `!queue` output in chat alongside the bot connected in a voice channel), then uncomment the image tag below.
<!-- <img src="docs/images/discord-playback.png" alt="Discord !play and queue playback" width="760" /> -->

## Easy Download & Run

### Requirements
- **Java 17+** installed on your machine
- A **Discord bot token** from the [Discord Developer Portal](https://discord.com/developers/applications) with **Message Content Intent** enabled

### Option 1 — Run the Pre-Packaged JAR (Once Released)
1. Download `discord-music-bot-1.0.0.jar` from the [**Releases page**](https://github.com/kerwinmok/raymond-discord-bot/releases) *(when published)*.
2. Place a `.env` file beside the JAR with your bot token:
   ```text
   DISCORD_TOKEN=your-bot-token
   ```
3. Run:
   ```bash
   java -jar discord-music-bot-1.0.0.jar
   ```
4. Open **`http://127.0.0.1:8080`** in your browser and click **Start Bot**.

### Option 2 — Build & Run from Source (Windows / macOS / Linux)
The repo bundles Maven Wrapper (`mvnw.cmd`) so you do not need Maven pre-installed on Windows:

```powershell
git clone https://github.com/kerwinmok/raymond-discord-bot.git
cd raymond-discord-bot
copy .env.example .env
# Edit .env and set DISCORD_TOKEN=your-bot-token

mvnw.cmd clean package
java -jar target/discord-music-bot-1.0.0.jar
```

On macOS/Linux (with Maven 3.9+):

```bash
cp .env.example .env
mvn clean package
java -jar target/discord-music-bot-1.0.0.jar
```

To attach a downloadable JAR to a GitHub Release, build `target/discord-music-bot-1.0.0.jar` with the package command above and upload it to a new release tag.

## Optional `.env` Settings

All optional variables work in both `.env` and system environment variables (see `.env.example`):

| Variable | Default | Purpose |
| --- | --- | --- |
| `DISCORD_TOKEN` | *(required)* | Bot token from the Discord Developer Portal |
| `BOT_WEB_PORT` | `8080` | Local web console port on `127.0.0.1` |
| `BOT_AUTO_START` | `false` | Set `true` to connect to Discord automatically on launch |
| `BOT_DEFAULT_CHANNEL_ID` | *(empty)* | Pre-fills the Channel ID field in the web composer |
| `BOT_WEB_KEY` | *(empty)* | Requires a key (`X-Panel-Key`) for write actions in the web console |
| `BOT_DISABLE_NATIVE_UDP` | `false` | Set `true` to force JDA's `DefaultSendFactory` instead of `udpqueue` for debugging |
| `YOUTUBE_REFRESH_TOKEN` | *(empty)* | Optional OAuth2 refresh token for `youtube-source` |
| `YOUTUBE_PO_TOKEN` / `YOUTUBE_VISITOR_DATA` | *(empty)* | Optional Web client PoToken pair to reduce YouTube bot-check errors |

## Discord Commands

| Command | Aliases | What it does |
| --- | --- | --- |
| `!play <url or search>` | `!p` | Play or queue a track, search query, or playlist |
| `!pause` | — | Pause the current track |
| `!resume` | — | Resume paused playback |
| `!skip` | `!s` | Skip to the next queued track |
| `!stop` | `!leave`, `!dc` | Stop playback, clear the queue, and disconnect |
| `!queue` | `!q` | Show now playing and upcoming tracks |
| `!np` | `!nowplaying` | Show the current track, progress, and volume |
| `!clear` | — | Clear upcoming tracks from the queue |
| `!volume [0-150]` | `!vol` | Check or set guild playback volume |
| `!say <message>` | — | Send a message as the bot (*Manage Server* permission required) |
| `!help` | — | Show the command list in chat |

The bot disconnects automatically after 5 minutes of inactivity or 30 seconds alone in a voice channel.

## Troubleshooting

- **Bot connects but ignores `!play`:** Open the Discord Developer Portal -> your app -> **Bot** -> enable **Message Content Intent**, save changes, and restart the bot.
- **YouTube returns 403 / "Sign in to confirm you're not a bot":** Configure `YOUTUBE_PO_TOKEN` + `YOUTUBE_VISITOR_DATA` (or `YOUTUBE_REFRESH_TOKEN`) in `.env` and restart.
- **Web console won't start (`Address already in use`):** Another app is using port `8080`. Set `BOT_WEB_PORT=8081` (or another free port) in `.env`.
- **Bot joins voice but there is no audio (or voice disconnects repeatedly):** Check that the bot has **Connect** and **Speak** permissions, confirm `DAVE E2EE` is active in the web console, check the timestamped `DEBUG` logs for `AudioWebSocket`/`AudioConnection`/`libdave`, and try `BOT_DISABLE_NATIVE_UDP=true` to isolate native `udpqueue` issues.
- **`Missing DISCORD_TOKEN` on startup:** Make sure `.env` sits in the working directory where you launch `java -jar` (or export `DISCORD_TOKEN` as an environment variable).

## Development & Tests

```bash
mvn test
mvn clean package
```

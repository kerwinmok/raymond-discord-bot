(() => {
  "use strict";

  const POLL_INTERVAL_MS = 1500;
  const PROGRESS_TICK_MS = 250;
  const VOLUME_DEBOUNCE_MS = 120;
  const PANEL_KEY_STORAGE = "raymond_panel_key";
  const SELECTED_GUILD_STORAGE = "raymond_selected_guild";

  const els = {
    statusDot: document.getElementById("statusDot"),
    botStatusText: document.getElementById("botStatusText"),
    gatewayPingText: document.getElementById("gatewayPingText"),
    voicePingSep: document.getElementById("voicePingSep"),
    voicePingText: document.getElementById("voicePingText"),
    daveTag: document.getElementById("daveTag"),
    udpTag: document.getElementById("udpTag"),
    keyGroup: document.getElementById("keyGroup"),
    panelKeyInput: document.getElementById("panelKeyInput"),
    startBotBtn: document.getElementById("startBotBtn"),
    stopBotBtn: document.getElementById("stopBotBtn"),
    guildSelect: document.getElementById("guildSelect"),
    voiceChannelBadge: document.getElementById("voiceChannelBadge"),
    refreshBtn: document.getElementById("refreshBtn"),

    queueCountText: document.getElementById("queueCountText"),
    trackArtwork: document.getElementById("trackArtwork"),
    trackTitle: document.getElementById("trackTitle"),
    liveBadge: document.getElementById("liveBadge"),
    trackAuthor: document.getElementById("trackAuthor"),
    trackLink: document.getElementById("trackLink"),
    elapsedText: document.getElementById("elapsedText"),
    durationText: document.getElementById("durationText"),
    progressBar: document.getElementById("progressBar"),
    progressFill: document.getElementById("progressFill"),
    pauseBtn: document.getElementById("pauseBtn"),
    pauseBtnLabel: document.getElementById("pauseBtnLabel"),
    skipBtn: document.getElementById("skipBtn"),
    clearQueueBtn: document.getElementById("clearQueueBtn"),
    stopAudioBtn: document.getElementById("stopAudioBtn"),
    volumeSlider: document.getElementById("volumeSlider"),
    volumeValue: document.getElementById("volumeValue"),
    playForm: document.getElementById("playForm"),
    voiceChannelSelect: document.getElementById("voiceChannelSelect"),
    playQueryInput: document.getElementById("playQueryInput"),
    playSubmitBtn: document.getElementById("playSubmitBtn"),
    queueList: document.getElementById("queueList"),

    sendForm: document.getElementById("sendForm"),
    textChannelSelect: document.getElementById("textChannelSelect"),
    channelIdInput: document.getElementById("channelIdInput"),
    messageInput: document.getElementById("messageInput"),
    imageUrlInput: document.getElementById("imageUrlInput"),
    imagePreviewWrap: document.getElementById("imagePreviewWrap"),
    imagePreview: document.getElementById("imagePreview"),
    sendMessageBtn: document.getElementById("sendMessageBtn"),

    toast: document.getElementById("toast"),
  };

  let state = {
    data: null,
    selectedGuildId: sessionStorage.getItem(SELECTED_GUILD_STORAGE) || "",
    lastPollAt: 0,
    isDraggingVolume: false,
    volumeTimer: null,
    toastTimer: null,
    defaultChannelApplied: false,
    pollInFlight: false,
  };

  const savedKey = sessionStorage.getItem(PANEL_KEY_STORAGE) || "";
  if (savedKey) {
    els.panelKeyInput.value = savedKey;
  }

  function showToast(message, type = "info") {
    if (!message) return;
    els.toast.textContent = message;
    els.toast.className = "toast " + type;
    if (state.toastTimer) clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(() => {
      els.toast.classList.add("hidden");
    }, 3500);
  }

  function formatDuration(ms, isStream) {
    if (isStream) return "LIVE";
    if (!ms || ms <= 0) return "0:00";
    const totalSeconds = Math.floor(ms / 1000);
    const hours = Math.floor(totalSeconds / 3600);
    const minutes = Math.floor((totalSeconds % 3600) / 60);
    const seconds = totalSeconds % 60;
    const secStr = String(seconds).padStart(2, "0");
    if (hours > 0) {
      return `${hours}:${String(minutes).padStart(2, "0")}:${secStr}`;
    }
    return `${minutes}:${secStr}`;
  }

  function isSafeHttpUrl(raw) {
    if (!raw) return false;
    try {
      const parsed = new URL(raw);
      return parsed.protocol === "http:" || parsed.protocol === "https:";
    } catch {
      return false;
    }
  }

  function getPanelKey() {
    return els.panelKeyInput.value || "";
  }

  async function apiPost(path, payload = {}) {
    const headers = { "Content-Type": "application/json" };
    const key = getPanelKey();
    if (key) headers["X-Panel-Key"] = key;

    const response = await fetch(path, {
      method: "POST",
      headers,
      body: JSON.stringify(payload),
    });

    let body = null;
    try {
      body = await response.json();
    } catch {
      body = null;
    }

    if (!response.ok || (body && body.ok === false)) {
      const msg = (body && body.message) || `Request failed (${response.status})`;
      throw new Error(msg);
    }
    return body || { ok: true };
  }

  function getSelectedGuild() {
    if (!state.data || !Array.isArray(state.data.guilds) || state.data.guilds.length === 0) {
      return null;
    }
    const found = state.data.guilds.find((g) => g.id === state.selectedGuildId);
    if (found) return found;
    state.selectedGuildId = state.data.guilds[0].id;
    sessionStorage.setItem(SELECTED_GUILD_STORAGE, state.selectedGuildId);
    return state.data.guilds[0];
  }

  function syncSelectOptions(selectEl, items, emptyLabel, preferredValue) {
    const prevValue = preferredValue !== undefined ? preferredValue : selectEl.value;
    const signature = items.map((item) => `${item.id}:${item.name}`).join("|");

    if (selectEl.dataset.sig !== signature || (items.length === 0 && selectEl.options.length !== 1)) {
      selectEl.innerHTML = "";
      if (items.length === 0) {
        const opt = document.createElement("option");
        opt.value = "";
        opt.textContent = emptyLabel;
        selectEl.appendChild(opt);
      } else {
        for (const item of items) {
          const opt = document.createElement("option");
          opt.value = item.id;
          opt.textContent = item.name;
          selectEl.appendChild(opt);
        }
      }
      selectEl.dataset.sig = signature;
    }

    if (items.length > 0 && items.some((i) => i.id === prevValue)) {
      selectEl.value = prevValue;
    } else if (items.length > 0) {
      selectEl.value = items[0].id;
    }
  }

  function renderStatus(data) {
    state.data = data;
    state.lastPollAt = performance.now();

    const online = Boolean(data.online);
    const status = String(data.status || "OFFLINE");
    const isConnecting = !online && status !== "OFFLINE";

    els.statusDot.className = "status-dot " + (online ? "online" : isConnecting ? "connecting" : "offline");
    els.botStatusText.textContent = online
      ? data.botTag ? `Online · ${data.botTag}` : "Online"
      : isConnecting ? status.replaceAll("_", " ") : "Offline";

    els.gatewayPingText.textContent = online && data.gatewayPing >= 0 ? `GW ${data.gatewayPing} ms` : "GW --";

    els.daveTag.classList.toggle("active", Boolean(data.daveEnabled));
    els.udpTag.classList.toggle("active", Boolean(data.nativeUdpQueue));
    els.keyGroup.classList.toggle("hidden", !data.requiresKey);

    els.startBotBtn.disabled = online;
    els.stopBotBtn.disabled = !online && status === "OFFLINE";

    if (!state.defaultChannelApplied && data.defaultChannelId && !els.channelIdInput.value) {
      els.channelIdInput.value = data.defaultChannelId;
      state.defaultChannelApplied = true;
    }

    const guilds = Array.isArray(data.guilds) ? data.guilds : [];
    syncSelectOptions(els.guildSelect, guilds, online ? "No servers found" : "Start bot to load servers", state.selectedGuildId);
    els.guildSelect.disabled = !online || guilds.length === 0;

    renderGuild(getSelectedGuild(), online);
  }

  function renderGuild(guild, online) {
    const hasGuild = Boolean(online && guild);

    if (!hasGuild) {
      els.voicePingSep.classList.add("hidden");
      els.voicePingText.classList.add("hidden");
      els.voiceChannelBadge.textContent = "Not in voice";
      els.voiceChannelBadge.classList.remove("connected");

      syncSelectOptions(els.voiceChannelSelect, [], "No voice channels", "");
      syncSelectOptions(els.textChannelSelect, [], "No text channels", "");
      els.voiceChannelSelect.disabled = true;
      els.textChannelSelect.disabled = true;
      els.playQueryInput.disabled = true;
      els.playSubmitBtn.disabled = true;
      els.volumeSlider.disabled = true;
      els.pauseBtn.disabled = true;
      els.skipBtn.disabled = true;
      els.clearQueueBtn.disabled = true;
      els.stopAudioBtn.disabled = true;

      renderNowPlaying(null, false);
      renderQueue([]);
      return;
    }

    const connectedId = guild.connectedVoiceChannelId || "";
    const connectedName = guild.connectedVoiceChannelName || "";
    if (connectedName) {
      els.voiceChannelBadge.textContent = `Connected · ${connectedName}`;
      els.voiceChannelBadge.classList.add("connected");
    } else {
      els.voiceChannelBadge.textContent = "Not in voice";
      els.voiceChannelBadge.classList.remove("connected");
    }

    if (connectedId && guild.voicePing >= 0) {
      els.voicePingSep.classList.remove("hidden");
      els.voicePingText.classList.remove("hidden");
      els.voicePingText.textContent = `Voice ${guild.voicePing} ms`;
    } else {
      els.voicePingSep.classList.add("hidden");
      els.voicePingText.classList.add("hidden");
    }

    const preferredVoice = connectedId || els.voiceChannelSelect.value;
    syncSelectOptions(els.voiceChannelSelect, guild.voiceChannels || [], "No voice channels", preferredVoice);
    els.voiceChannelSelect.disabled = (guild.voiceChannels || []).length === 0;

    syncSelectOptions(els.textChannelSelect, guild.textChannels || [], "No text channels", els.textChannelSelect.value);
    els.textChannelSelect.disabled = (guild.textChannels || []).length === 0;

    els.playQueryInput.disabled = false;
    els.playSubmitBtn.disabled = false;
    els.volumeSlider.disabled = false;

    if (!state.isDraggingVolume) {
      const vol = typeof guild.volume === "number" ? guild.volume : 100;
      els.volumeSlider.value = String(vol);
      els.volumeValue.textContent = `${vol}%`;
    }

    const nowPlaying = guild.nowPlaying || null;
    const queue = Array.isArray(guild.queue) ? guild.queue : [];

    els.pauseBtn.disabled = !nowPlaying;
    els.pauseBtnLabel.textContent = guild.paused ? "Resume" : "Pause";
    els.skipBtn.disabled = !nowPlaying && queue.length === 0;
    els.clearQueueBtn.disabled = queue.length === 0;
    els.stopAudioBtn.disabled = !connectedId && !nowPlaying && queue.length === 0;

    renderNowPlaying(nowPlaying, Boolean(guild.paused));
    renderQueue(queue);
  }

  function renderNowPlaying(track, paused) {
    if (!track) {
      els.trackArtwork.classList.add("hidden");
      els.trackArtwork.removeAttribute("src");
      els.trackTitle.textContent = "Nothing playing";
      els.trackTitle.classList.add("idle");
      els.liveBadge.classList.add("hidden");
      els.trackAuthor.textContent = "Select a voice channel and queue a link or search query.";
      els.trackLink.classList.add("hidden");
      els.elapsedText.textContent = "0:00";
      els.durationText.textContent = "0:00";
      els.progressFill.style.width = "0%";
      els.progressBar.setAttribute("aria-valuenow", "0");
      return;
    }

    if (isSafeHttpUrl(track.artworkUrl)) {
      if (els.trackArtwork.getAttribute("src") !== track.artworkUrl) {
        els.trackArtwork.src = track.artworkUrl;
      }
      els.trackArtwork.classList.remove("hidden");
    } else {
      els.trackArtwork.classList.add("hidden");
      els.trackArtwork.removeAttribute("src");
    }

    els.trackTitle.textContent = track.title || "Unknown track";
    els.trackTitle.classList.remove("idle");
    els.liveBadge.classList.toggle("hidden", !track.stream);
    els.trackAuthor.textContent = paused
      ? `${track.author || "Unknown"} · Paused`
      : track.author || "Unknown";

    if (isSafeHttpUrl(track.uri)) {
      els.trackLink.href = track.uri;
      els.trackLink.classList.remove("hidden");
    } else {
      els.trackLink.classList.add("hidden");
    }

    updateProgress(track, paused);
  }

  function updateProgress(track, paused) {
    if (!track) return;
    if (track.stream) {
      els.elapsedText.textContent = "LIVE";
      els.durationText.textContent = "LIVE";
      els.progressFill.style.width = "100%";
      els.progressBar.setAttribute("aria-valuenow", "100");
      return;
    }

    const duration = Math.max(0, track.durationMs || 0);
    const drift = paused ? 0 : Math.max(0, performance.now() - state.lastPollAt);
    const position = Math.min(duration, Math.max(0, (track.positionMs || 0) + drift));
    const pct = duration > 0 ? Math.min(100, (position / duration) * 100) : 0;

    els.elapsedText.textContent = formatDuration(position, false);
    els.durationText.textContent = formatDuration(duration, false);
    els.progressFill.style.width = `${pct.toFixed(1)}%`;
    els.progressBar.setAttribute("aria-valuenow", String(Math.round(pct)));
  }

  function renderQueue(queue) {
    els.queueCountText.textContent = `${queue.length} queued`;
    els.queueList.innerHTML = "";

    if (queue.length === 0) {
      const li = document.createElement("li");
      li.className = "queue-empty";
      li.textContent = "Queue is empty. Add a link or search above.";
      els.queueList.appendChild(li);
      return;
    }

    queue.forEach((item, index) => {
      const li = document.createElement("li");
      li.className = "queue-item";

      const idx = document.createElement("span");
      idx.className = "queue-index mono-num";
      idx.textContent = String(index + 1);

      const meta = document.createElement("div");
      meta.className = "queue-meta";

      const title = document.createElement("div");
      title.className = "queue-title";
      title.textContent = item.title || "Unknown track";

      const author = document.createElement("div");
      author.className = "queue-author";
      author.textContent = item.author || "Unknown";

      meta.appendChild(title);
      meta.appendChild(author);

      const dur = document.createElement("span");
      dur.className = "queue-duration mono-num";
      dur.textContent = formatDuration(item.durationMs, item.stream);

      const removeBtn = document.createElement("button");
      removeBtn.type = "button";
      removeBtn.className = "queue-remove";
      removeBtn.title = "Remove from queue";
      removeBtn.setAttribute("aria-label", `Remove ${item.title || "track"} from queue`);
      removeBtn.textContent = "×";
      removeBtn.addEventListener("click", () => handleRemoveQueueItem(index));

      li.appendChild(idx);
      li.appendChild(meta);
      li.appendChild(dur);
      li.appendChild(removeBtn);
      els.queueList.appendChild(li);
    });
  }

  async function pollStatus() {
    if (state.pollInFlight) return;
    state.pollInFlight = true;
    try {
      const response = await fetch("/api/status", { cache: "no-store" });
      if (!response.ok) return;
      const data = await response.json();
      renderStatus(data);
    } catch {
      els.statusDot.className = "status-dot offline";
      els.botStatusText.textContent = "Panel disconnected";
    } finally {
      state.pollInFlight = false;
    }
  }

  async function runAction(button, fn) {
    const prevDisabled = button ? button.disabled : false;
    if (button) button.disabled = true;
    try {
      const result = await fn();
      if (result && result.message) showToast(result.message, "success");
      await pollStatus();
    } catch (err) {
      showToast(err.message || "Action failed.", "error");
    } finally {
      if (button && !prevDisabled) button.disabled = false;
      await pollStatus();
    }
  }

  async function handleRemoveQueueItem(index) {
    const guild = getSelectedGuild();
    if (!guild) return;
    try {
      await apiPost("/api/player/remove", { guildId: guild.id, index });
      await pollStatus();
    } catch (err) {
      showToast(err.message, "error");
    }
  }

  // Event listeners
  els.panelKeyInput.addEventListener("input", () => {
    sessionStorage.setItem(PANEL_KEY_STORAGE, els.panelKeyInput.value);
  });

  els.guildSelect.addEventListener("change", () => {
    state.selectedGuildId = els.guildSelect.value;
    sessionStorage.setItem(SELECTED_GUILD_STORAGE, state.selectedGuildId);
    renderGuild(getSelectedGuild(), Boolean(state.data && state.data.online));
  });

  els.refreshBtn.addEventListener("click", () => pollStatus());

  els.startBotBtn.addEventListener("click", () => {
    runAction(els.startBotBtn, () => apiPost("/api/bot/start"));
  });

  els.stopBotBtn.addEventListener("click", () => {
    runAction(els.stopBotBtn, () => apiPost("/api/bot/stop"));
  });

  els.pauseBtn.addEventListener("click", () => {
    const guild = getSelectedGuild();
    if (!guild) return;
    runAction(els.pauseBtn, () => apiPost("/api/player/pause", { guildId: guild.id }));
  });

  els.skipBtn.addEventListener("click", () => {
    const guild = getSelectedGuild();
    if (!guild) return;
    runAction(els.skipBtn, () => apiPost("/api/player/skip", { guildId: guild.id }));
  });

  els.clearQueueBtn.addEventListener("click", () => {
    const guild = getSelectedGuild();
    if (!guild) return;
    runAction(els.clearQueueBtn, () => apiPost("/api/player/clear", { guildId: guild.id }));
  });

  els.stopAudioBtn.addEventListener("click", () => {
    const guild = getSelectedGuild();
    if (!guild) return;
    runAction(els.stopAudioBtn, () => apiPost("/api/player/stop", { guildId: guild.id }));
  });

  els.volumeSlider.addEventListener("pointerdown", () => {
    state.isDraggingVolume = true;
  });

  const endDrag = () => {
    state.isDraggingVolume = false;
  };
  els.volumeSlider.addEventListener("pointerup", endDrag);
  els.volumeSlider.addEventListener("pointercancel", endDrag);

  els.volumeSlider.addEventListener("input", () => {
    const value = Number(els.volumeSlider.value);
    els.volumeValue.textContent = `${value}%`;
    const guild = getSelectedGuild();
    if (!guild) return;

    if (state.volumeTimer) clearTimeout(state.volumeTimer);
    state.volumeTimer = setTimeout(async () => {
      try {
        await apiPost("/api/player/volume", { guildId: guild.id, volume: value });
      } catch (err) {
        showToast(err.message, "error");
      }
    }, VOLUME_DEBOUNCE_MS);
  });

  els.playForm.addEventListener("submit", async (event) => {
    event.preventDefault();
    const guild = getSelectedGuild();
    const query = els.playQueryInput.value.trim();
    if (!guild) {
      showToast("Start the bot first.", "error");
      return;
    }
    if (!query) {
      showToast("Paste a URL or enter a search query.", "error");
      return;
    }

    const voiceChannelId = els.voiceChannelSelect.value || "";
    const prevLabel = els.playSubmitBtn.textContent;
    els.playSubmitBtn.disabled = true;
    els.playSubmitBtn.textContent = "Loading...";
    try {
      const res = await apiPost("/api/player/play", { guildId: guild.id, voiceChannelId, query });
      els.playQueryInput.value = "";
      showToast(res.message || "Queued track.", "success");
      await pollStatus();
    } catch (err) {
      showToast(err.message, "error");
    } finally {
      els.playSubmitBtn.disabled = false;
      els.playSubmitBtn.textContent = prevLabel;
    }
  });

  els.messageInput.addEventListener("keydown", (event) => {
    if (event.key === "Enter" && !event.shiftKey) {
      event.preventDefault();
      els.sendForm.requestSubmit();
    }
  });

  els.imageUrlInput.addEventListener("input", () => {
    const url = els.imageUrlInput.value.trim();
    if (isSafeHttpUrl(url)) {
      els.imagePreview.src = url;
      els.imagePreviewWrap.classList.remove("hidden");
    } else {
      els.imagePreview.removeAttribute("src");
      els.imagePreviewWrap.classList.add("hidden");
    }
  });

  els.imagePreview.addEventListener("error", () => {
    els.imagePreviewWrap.classList.add("hidden");
  });

  els.sendForm.addEventListener("submit", async (event) => {
    event.preventDefault();
    const channelId = els.channelIdInput.value.trim() || els.textChannelSelect.value || "";
    const message = els.messageInput.value.trim();
    const imageUrl = els.imageUrlInput.value.trim();

    if (!channelId) {
      showToast("Select a text channel or enter a Channel ID.", "error");
      return;
    }
    if (!message && !imageUrl) {
      showToast("Write a message or provide an image URL.", "error");
      return;
    }

    els.sendMessageBtn.disabled = true;
    try {
      const res = await apiPost("/api/send", { channelId, message, imageUrl });
      els.messageInput.value = "";
      els.imageUrlInput.value = "";
      els.imagePreview.removeAttribute("src");
      els.imagePreviewWrap.classList.add("hidden");
      showToast(res.message || "Message sent.", "success");
    } catch (err) {
      showToast(err.message, "error");
    } finally {
      els.sendMessageBtn.disabled = false;
    }
  });

  // Smooth client-side progress interpolation without hammering backend.
  setInterval(() => {
    if (document.visibilityState !== "visible") return;
    const guild = getSelectedGuild();
    if (!guild || !guild.nowPlaying) return;
    updateProgress(guild.nowPlaying, Boolean(guild.paused));
  }, PROGRESS_TICK_MS);

  // Adaptive polling: pause when tab is hidden to save CPU.
  setInterval(() => {
    if (document.visibilityState === "visible") {
      pollStatus();
    }
  }, POLL_INTERVAL_MS);

  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible") {
      pollStatus();
    }
  });

  pollStatus();
})();

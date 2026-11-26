const context = cast.framework.CastReceiverContext.getInstance();
const manager = context.getPlayerManager();
const { Command, MediaCategory, PlayerState, StreamType } = cast.framework.messages;
const { EventType } = cast.framework.events;
const castPlayer = document.querySelector("cast-media-player");
const screen = document.getElementById("now-playing");
const episodeTitle = document.getElementById("episode-title");
const showTitle = document.getElementById("show-title");
const artwork = document.getElementById("artwork");
const timeline = document.getElementById("timeline");
const progress = document.getElementById("progress");
const elapsed = document.getElementById("elapsed");
const duration = document.getElementById("duration");
const back = document.getElementById("back");
const playPause = document.getElementById("play-pause");
const forward = document.getElementById("forward");
const controls = [back, playPause, forward];
const colorPattern = /^#[0-9a-f]{6}$/i;
const themeProperties = ["--surface", "--accent", "--accent-ink", "--secondary"];
let themeRequest = 0;
let artworkUrls = [];
let artworkIndex = 0;
let displayedTheme = "";

function rgb(hex) {
  return [1, 3, 5].map((offset) => parseInt(hex.slice(offset, offset + 2), 16));
}

function luminance(color) {
  const [r, g, b] = color.map((value) => {
    const channel = value / 255;
    return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
  });
  return r * 0.2126 + g * 0.7152 + b * 0.0722;
}

function applyTheme(background, accent) {
  const surface = rgb(background).map((value) => Math.round(value * 0.32));
  const accentColor = rgb(accent);
  let action = accentColor.map((value) => Math.round(value * 0.68 + 255 * 0.32));
  if ((luminance(action) + 0.05) / (luminance(surface) + 0.05) < 3) {
    action = accentColor.map((value) => Math.round(value * 0.35 + 255 * 0.65));
  }
  const secondary = accentColor.map((value) => Math.round(value * 0.13 + 255 * 0.87));
  screen.style.setProperty("--surface", `rgb(${surface.join(",")})`);
  screen.style.setProperty("--accent", `rgb(${action.join(",")})`);
  screen.style.setProperty("--accent-ink", luminance(action) >= 0.179 ? "#000" : "#fff");
  screen.style.setProperty("--secondary", `rgb(${secondary.join(",")})`);
  const dark = rgb(background).map((value) => Math.round(value * 0.4));
  const light = accentColor.map((value) => Math.round(value * 0.48 + 255 * 0.52));
  castPlayer.style.setProperty("--background", `rgb(${dark.join(",")})`);
  castPlayer.style.setProperty("--progress-color", `rgb(${light.join(",")})`);
}

function applyArtworkColor(url, request) {
  if (!url) return;
  const image = new Image();
  image.crossOrigin = "anonymous";
  image.onload = () => {
    if (request !== themeRequest) return;
    const canvas = document.createElement("canvas");
    canvas.width = canvas.height = 16;
    const drawing = canvas.getContext("2d");
    if (!drawing) return;
    drawing.drawImage(image, 0, 0, 16, 16);
    const pixels = drawing.getImageData(0, 0, 16, 16).data;
    const counts = new Map();
    for (let offset = 0; offset < pixels.length; offset += 4) {
      if (pixels[offset + 3] < 200) continue;
      const [red, green, blue] = pixels.subarray(offset, offset + 3);
      const key = ((red >> 4) << 8) | ((green >> 4) << 4) | (blue >> 4);
      counts.set(key, (counts.get(key) || 0) + 1);
    }
    let dominant = 0;
    let maximum = 0;
    for (const [color, count] of counts) {
      if (count > maximum) {
        dominant = color;
        maximum = count;
      }
    }
    if (maximum) {
      const hex = "#" + dominant.toString(16).padStart(3, "0").split("").map((digit) => digit + digit).join("");
      applyTheme(hex, hex);
    }
  };
  image.src = url;
}

function updateTheme(theme, url) {
  const request = ++themeRequest;
  if (colorPattern.test(theme?.background) && colorPattern.test(theme?.accent)) {
    applyTheme(theme.background, theme.accent);
    return;
  }
  for (const property of themeProperties) screen.style.removeProperty(property);
  castPlayer.style.removeProperty("--background");
  castPlayer.style.removeProperty("--progress-color");
  // Display artwork independently of the CORS-enabled image used for pixel sampling.
  applyArtworkColor(url, request);
}

function updateArtwork() {
  artwork.hidden = true;
  const url = artworkUrls[artworkIndex];
  if (url) artwork.src = url;
  else artwork.removeAttribute("src");
}

artwork.addEventListener("load", () => { artwork.hidden = false; });
artwork.addEventListener("error", () => {
  if (screen.hidden) return;
  artworkIndex++;
  updateArtwork();
  updateMedia();
});

function setAudioVisible(visible) {
  screen.hidden = !visible;
  castPlayer.classList.toggle("under-audio", visible);
}

function updateMedia() {
  const media = manager.getMediaInformation();
  const contentType = media?.contentType?.toLowerCase() || "";
  const isAudio = contentType.startsWith("audio/") || contentType === "application/ogg" ||
    (!contentType.startsWith("video/") && media?.mediaCategory === MediaCategory.AUDIO);
  const metadata = media?.metadata;
  const urls = (metadata?.images || []).map((image) => image.url)
    .filter((url) => typeof url === "string" && /^https:\/\//i.test(url));
  const displayUrls = isAudio ? urls : [];
  const artworkChanged = displayUrls.join("\n") !== artworkUrls.join("\n");
  if (artworkChanged) {
    artworkUrls = displayUrls;
    artworkIndex = 0;
    updateArtwork();
  }

  const theme = media?.customData?.brinkTheme;
  const artForTheme = isAudio ? artworkUrls[artworkIndex] : urls[0];
  const themeKey = `${theme?.background}|${theme?.accent}|${artForTheme}`;
  if (themeKey !== displayedTheme) {
    displayedTheme = themeKey;
    updateTheme(theme, artForTheme);
  }
  setAudioVisible(isAudio);
  if (!isAudio) return;

  const title = metadata?.title?.trim() || "Audio";
  const show = metadata?.artist?.trim() || metadata?.albumArtist?.trim() ||
    metadata?.albumName?.trim() || metadata?.subtitle?.trim() || "";
  episodeTitle.textContent = title;
  showTitle.textContent = show;
  showTitle.hidden = !show || show.toLowerCase() === title.toLowerCase();
  updatePlayback();
}

function formatTime(value) {
  const seconds = Math.floor(value);
  const minutes = Math.floor(seconds / 60);
  const remainder = String(seconds % 60).padStart(2, "0");
  if (minutes < 60) return `${minutes}:${remainder}`;
  return `${Math.floor(minutes / 60)}:${String(minutes % 60).padStart(2, "0")}:${remainder}`;
}

function updateProgress() {
  if (screen.hidden) return;
  const total = manager.getDurationSec();
  const current = manager.getCurrentTimeSec();
  timeline.hidden = manager.getMediaInformation()?.streamType === StreamType.LIVE ||
    !Number.isFinite(total) || total <= 0 || !Number.isFinite(current);
  if (timeline.hidden) return;
  const position = Math.max(0, Math.min(current, total));
  progress.max = total;
  progress.value = position;
  const elapsedText = formatTime(position);
  const durationText = formatTime(total);
  if (elapsed.textContent !== elapsedText) elapsed.textContent = elapsedText;
  if (duration.textContent !== durationText) duration.textContent = durationText;
}

function updatePlayback() {
  if (screen.hidden) return;
  updateProgress();
  const state = manager.getPlayerState();
  const playing = state === PlayerState.PLAYING || state === PlayerState.BUFFERING;
  const commands = manager.getCurrentSupportedMediaCommands();
  playPause.classList.toggle("is-playing", playing);
  playPause.setAttribute("aria-label", playing ? "Pause" : "Play");
  playPause.disabled = !(state === PlayerState.PAUSED || (playing && (commands & Command.PAUSE)));
  back.disabled = forward.disabled = timeline.hidden || !(commands & Command.SEEK);
  if (!playPause.disabled && !controls.includes(document.activeElement)) playPause.focus();
}

function skip(seconds) {
  const target = Math.max(0, Math.min(manager.getCurrentTimeSec() + seconds, manager.getDurationSec()));
  if (Number.isFinite(target)) manager.seek(target);
}

back.addEventListener("click", () => skip(-10));
forward.addEventListener("click", () => skip(30));
playPause.addEventListener("click", () => {
  if (manager.getPlayerState() === PlayerState.PAUSED) manager.play();
  else manager.pause();
});

document.addEventListener("keydown", (event) => {
  if (screen.hidden || (event.key !== "ArrowLeft" && event.key !== "ArrowRight")) return;
  const direction = event.key === "ArrowLeft" ? -1 : 1;
  const enabled = controls.filter((button) => !button.disabled);
  const index = enabled.indexOf(document.activeElement);
  const next = enabled[index + direction];
  if (next) next.focus();
  event.preventDefault();
  event.stopPropagation();
}, true);

manager.addEventListener(EventType.PLAYER_LOAD_COMPLETE, updateMedia);
manager.addEventListener(EventType.MEDIA_INFORMATION_CHANGED, updateMedia);
manager.addEventListener(EventType.MEDIA_STATUS, updatePlayback);
manager.addEventListener(EventType.TIME_UPDATE, updateProgress);
manager.addEventListener(EventType.MEDIA_FINISHED, () => {
  setAudioVisible(false);
  displayedTheme = "";
  updateTheme();
});
context.start();

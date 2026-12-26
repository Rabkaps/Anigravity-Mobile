# Agy Mobile (`com.hambalapps.agymobile`)

A native Kotlin + Jetpack Compose **Material 3 Expressive** Android client for **Antigravity CLI (`agy`)**, speaking the official **Agent Client Protocol (`agy acp`)** through a lightweight bridge daemon (`agy-bridge`) with auto-detecting Android device control (`su` → `Shizuku` → `Termux:API`).
In simple words, this apps installs the offical agy cli on Android's native terminal and acts as a gui wrapper for it.

> **Not affiliated with Google.** This is an unofficial, open-source Android client for the Antigravity CLI (`agy`).
>
> Google's official Antigravity mobile app is mainly a companion for pairing with your desktop over WebRTC or running cloud-hosted remote agents (requires Android 14+ and isn't available in every region yet).
>
> This app takes a different approach:
> - **Runs `agy` right on your phone** — no laptop or cloud VM needed. It packs its own local runtime (git, node, and optional Android build tools) and works down to Android 8.
> - **Can actually see and use your phone** — through an optional rootless Accessibility service, floating HUD, and on-screen highlights (plus optional root/Shizuku shell access if you have it).
> - **Still supports remote machines** — you can point it at your own PC or server using `agy-bridge` if you want.
>
> If you just want a simple, official remote dashboard for your desktop or cloud agents, use Google's app. If you want `agy` running natively on Android with device control, that's what this is for.

> **Heads up on ARTEMIS / phone control:** The built-in ARTEMIS Accessibility control, Floating HUD, Live Step Loop, and per-app memory are still under active development and may contain many bugs or rough edges. Phone control is completely optional — running `agy` locally on Android or connecting to a remote machine works independently if you leave it off.

## Architecture

- **`android/`** — Native Android app (`com.hambalapps.agymobile`, `v2.1.0-beta.4`, `minSdk 26`, `targetSdk 28` for native binary execution):
  - **Standalone On-Device Engine (`StandaloneEngineManager`):** Runs official `agy` natively on Android with its own bundled/downloaded runtime (no Termux or root required), with optional Termux/Shizuku/root (`su`) integration and optional remote PC/server mode.
  - **Rootless ARTEMIS Accessibility Engine & Native MCP (`ArtemisAccessibilityService`, `ArtemisBridgeServer`, `ArtemisMcpHandler`):** Exposes 17 `android_*` tools over a localhost-only native Kotlin Streamable HTTP MCP server (`POST /mcp`, auto-registered in `~/.gemini/config/mcp_config.json`, zero Node/`su`), plus the draggable Floating HUD, Set-of-Mark screen annotations, Fast HUD Flash/Helium side session, event-driven Live Step Loop, and per-app memory (`HudMemoryStore`).
  - **Material 3 Expressive & Adaptive UI:** Dynamic Color (Monet), optional AMOLED pure-black dark mode, 8-phase circadian Solar theme, desktop/tablet adaptive workspace, streaming chat & thinking pills, `/` slash command palette, tool call cards with inline screenshot previews, interactive Permission Request sheet, Diff/Artifact viewers, Session drawer, embedded terminal, and voice dictation.
- **`bridge/`** — Optional Node.js + TypeScript daemon (`agy-bridge`) for Remote PC / Server mode (LAN/Tailscale) and legacy Termux workflows.

---

## Setup

### 1. Standalone On-Device (Default — No Termux Required)
1. Install the **Agy Mobile** APK on Android 8+.
2. Open the app, tap to install/start the local runtime, and sign in with `agy`.
3. *(Optional)* Open **Overlay Control** to enable the rootless **ARTEMIS Accessibility Service** and **Floating HUD** for on-device phone control.

### 2. Remote PC / Server Mode
To control `agy` running on your desktop/server over LAN or Tailscale:

```bash
cd bridge
npm install
npm run build
npm run start:remote
```

Create a Remote profile in **Agy Mobile → `/config`** with your PC's LAN/Tailscale IP, port `4789`, and the printed Bearer token.

### 3. Optional Termux / Root / Shizuku Mode
You can also pair with **Termux** (`com.termux`) or grant optional **Shizuku** / **Root (`su`)** shell access if you want direct shell execution beyond the standalone runtime and ARTEMIS Accessibility service.

### 4. Building the Android APK (`android/`)
The Gradle `syncBridgeAssets` task automatically syncs `bridge/dist/` and `bridge/package.json` into `android/app/src/main/assets/bridge/` on build:

```bash
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
```

---

## Credits

- **[Google ARTEMIS](https://github.com/google/artemis)** (Apache-2.0) — inspiration for the rootless Accessibility-driven Android UI observation, Set-of-Mark grounding, and semantic device-control architecture.
- **[Google Antigravity CLI (`agy`)](https://antigravity.google/)** — the official CLI and Agent Client Protocol (ACP) engine wrapped by this app.

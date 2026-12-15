# PetAgent

PetAgent is an Android AI phone-agent with a floating Tamagotchi-style character face, built with Kotlin, Jetpack Compose, Android's Accessibility APIs, and Google's Gemini Live streaming voice API. No root, custom ROM, or hidden APIs are required.

This repository includes **Phase 1 (Perception & Action)**, **Phase 2 (The Brain)**, **Phase 3 (The Face: Floating Tamagotchi Overlay & Pet Layer)**, and **Phase 4 (Gemini Live Voice & Tool-Calling Companion)**.

---

## What Is Built

### Phase 1: Perception & Action Foundation
- **Screen Perception (`agent/perception/`, `agent/model/`)**:
  - Reads `AccessibilityNodeInfo` into framework-independent `ScreenSnapshot` models (detailed + LLM-ready compact dumps), redacts passwords, logs chunked output under tag `PetAgent`, and supports optional downscaled JPEG screenshots on Android 11+ (API 30+).
- **Phone Actions (`agent/action/`)**:
  - Back, Home, Recents, click by compact index (with coordinate tap fallback), coordinate tap, swipe, `ACTION_SET_TEXT`, scroll forward/backward, and `openApp(packageName)`.

### Phase 2: The Brain (`Perceive -> Think -> Act`)
- **Swappable LLM Layer (`agent/llm/`)**: `LlmClient` interface + `GeminiLlmClient` (direct HTTPS REST, `responseSchema` JSON mode, default `gemini-3.8-flash` editable in Settings), `AgentSystemPrompt` with `<UNTRUSTED_SCREEN_CONTENT>` injection defense, and `DecisionValidator` (1 corrective retry).
- **Loop & Safety (`agent/loop/`, `agent/safety/`, `agent/config/`, `agent/logging/`)**:
  - `AgentLoopController` + `StuckDetector` + configurable max steps (default 20) + confirmation timeout (default 60s, treated as Deny).
  - `SensitiveActionPolicy` (one file) gating banking/payment apps, password fields, messages, purchases, deletes, and uninstalls.
  - `SecureKeyStore` (`AndroidKeyStore` AES-256-GCM) and `TaskRunLogger` (`filesDir/petagent_runs/`).

### Phase 3: The Face (`avatar/`, `overlay/`, `agent/pet/`)
- **Floating Overlay (`overlay/`)**:
  - Hosted inside `AgentForegroundService` (`specialUse|microphone`) using `OverlayLifecycleOwner` + `ComposeView` + `TYPE_APPLICATION_OVERLAY`.
  - **Standby & Active modes**: **Show Pet** starts the overlay in standby (no LLM/perception runs until **Start**); **Hide Pet** is available in-app, via long-press, and on the notification.
  - **Window & Input Isolation**: `WRAP_CONTENT` sizing (never full-screen) + `FLAG_NOT_FOCUSABLE` when collapsed; temporarily sets `FLAG_NOT_TOUCHABLE` during synthetic agent gestures and `View.INVISIBLE` during API 30+ screenshots so the character never blocks or receives agent taps or enters screen data.
  - **Gestures & Edge Snapping**: Reliable raw-coordinate tap / long-press / drag detector with touch-slop threshold; snaps to the nearest horizontal edge inside safe system-bar/cutout insets and remembers its last position.
- **Separated Character & Animations (`avatar/`)**:
  - `AvatarStateMapper` + `rememberAvatarRenderParams` drive smooth transitions across `idle`, `listening`, `thinking`, `working`, `happy`, `confused`, `sad`, `sleeping`, `talking` (live PCM RMS mouth sync), and `attention` (pulsing halo + exclamation badge + short vibration on `WAITING_CONFIRMATION`).
  - `TamagotchiCharacterCanvas` is pure stateless Canvas art, isolated so Rive or sprites can replace it later without touching state logic.
- **In-Overlay Controls & Pet Layer (`agent/pet/`)**:
  - Tap while idle -> expand mini-panel to talk live, enter a goal, or tap **Start**; tap while running -> expand live status + big **STOP** button (and flush/interrupt live speech immediately); long-press -> **Open Main App** / **Hide Pet**; auto-expands with **Approve / Deny** on confirmation.
  - `PetRepository` tracks local `mood` (0–100) and `energy` (0–100), influencing the idle expression and Gemini Live personality.

### Phase 4: Gemini Live Streaming Voice, Vision & Tool Execution (`agent/voice/`)
- **Bidirectional WebSocket (`GeminiLiveClient`, `GeminiLiveProtocol`)**:
  - Connects via OkHttp (`com.squareup.okhttp3:okhttp:5.5.1`) to `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` with `x-goog-api-key`.
  - Sends `setup` (`models/gemini-4-live`, `AUDIO` response modality, `contextWindowCompression.slidingWindow`, configurable `speechConfig` preset voice, `inputAudioTranscription`, `outputAudioTranscription`, cheerful Tamagotchi `systemInstruction`, and declared device tools) and waits for `setupComplete` before streaming.
  - Handles clean disconnects, `audioStreamEnd` turn flushes, 3-minute inactivity timeouts, `goAway` notices, and automatic exponential-backoff reconnects.
- **Full-Duplex 16 kHz / 24 kHz PCM Audio (`LiveAudioEngine`)**:
  - Captures microphone audio continuously as raw 16-bit, 16 kHz mono little-endian PCM using `VOICE_COMMUNICATION` + `AcousticEchoCanceler` + `NoiseSuppressor` (when available) and `AudioManager.MODE_IN_COMMUNICATION`.
  - Plays incoming 24 kHz mono PCM chunks from `serverContent.modelTurn` immediately over a low-latency streaming `AudioTrack`, syncing mouth animation to live RMS amplitude.
  - **Instant Barge-In**: On `serverContent.interrupted` (or manual interrupt / tapping the character), immediately flushes queued playback buffers and returns to `listening`.
- **Real-Time Live Screen Sharing (`LiveScreenCapturer`)**:
  - Uses Android `MediaProjection` + `VirtualDisplay` + `ImageReader` inside `AgentForegroundService` (`mediaProjection` type promoted before obtaining the projection, with `MediaProjection.Callback.onStop()` teardown if stopped from the status bar).
  - Streams downscaled compressed JPEG frames (`realtimeInput.video`) at up to ~1 FPS only when the screen changes, skipping unchanged duplicate frames, hiding the floating overlay during capture so it never obscures the view, and automatically pausing on `FLAG_SECURE`, focused password fields, and banking/payment apps.
- **Hybrid Fast UI Control & Tactile SFX (`PetAccessibilityService`, `AccessibilityActionPerformer`, `LiveToolExecutor`, `PetSoundEffects`)**:
  - Reactive Accessibility window/content events trigger immediate screen frames and replace fixed polling settle delays with fast event-driven debouncing (`awaitUiSettled`).
  - Exposes `open_settings_panel` (direct Wi-Fi, Internet, Bluetooth, Volume, Display, Battery, Apps panels) and friendly app-name resolution in `open_app`, returning fresh compact screen state after actions cleanly.
  - Synthesizes low-latency 24 kHz PCM chimes/chirps with `±5%` pitch randomization on connect, listening start, user speech end, live tool start, barge-in, and errors.

---

## Setup & Permissions

1. Enable **PetAgent Accessibility** in **Settings -> Accessibility -> Installed apps** (on Android 13+ sideloads, allow restricted settings in **Settings -> Apps -> PetAgent -> ⋮ -> Allow restricted settings** first).
2. Tap **Grant Overlay Permission** in PetAgent and enable **Appear on top**.
3. Open **Agent Settings**, paste your Gemini API key, select your Gemini Live model/voice, and grant **Notifications** (Android 13+) and **Microphone** (`RECORD_AUDIO`).
4. On Samsung One UI, set **Settings -> Apps -> PetAgent -> Battery -> Unrestricted** so One UI does not kill the foreground service in the background.

## Data & Privacy Notes

- **Microphone audio**: PetAgent never records or stores audio files on disk. During an active Gemini Live session, raw 16 kHz PCM frames stream directly over TLS (`wss://`) to Gemini's `BidiGenerateContent` endpoint.
- **Safety boundaries**: Screen trees treat app UI content as untrusted data and redact password fields. Sensitive device actions (`SensitiveActionPolicy`) pause for an explicit physical **Approve** tap and cannot be approved by voice.

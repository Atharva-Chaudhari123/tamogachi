# PetAgent

PetAgent is an Android AI phone-agent with a floating Tamagotchi-style character face, built with Kotlin, Jetpack Compose, and Android's Accessibility APIs. No root, custom ROM, or hidden APIs are required.

This repository includes **Phase 1 (Perception & Action)**, **Phase 2 (The Brain)**, **Phase 3 (The Face: Floating Tamagotchi Overlay & Pet Layer)**, and **Phase 4 (Voice & Conversation)**.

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
  - `AvatarStateMapper` + `rememberAvatarRenderParams` drive smooth transitions across `idle`, `listening`, `thinking`, `working`, `happy`, `confused`, `sad`, `sleeping`, `talking`, and `attention` (pulsing halo + exclamation badge + short vibration on `WAITING_CONFIRMATION`).
  - `TamagotchiCharacterCanvas` is pure stateless Canvas art, isolated so Rive or sprites can replace it later without touching state logic.
- **In-Overlay Controls & Pet Layer (`agent/pet/`)**:
  - Tap while idle -> expand mini-panel to enter a goal or speak and **Start**; tap while running -> expand live status + big **STOP** button (and stop speech immediately); long-press -> **Open Main App** / **Hide Pet**; auto-expands with **Approve / Deny** on confirmation.
  - `PetRepository` tracks local `mood` (0–100) and `energy` (0–100), influencing the idle expression (tired/bored looks) and voice personality, and recovering while idle.

### Phase 4: Voice & Conversation (`agent/voice/`)
- **Hybrid Chat vs. Task Routing (`VoiceRouterClient`, `GeminiVoiceRouterClient`, `VoiceRouterValidator`, `PetPersonalityPrompt`)**:
  - Local deterministic `"stop"` / `"cancel"` (including Hindi phrases like `"ruko"`, `"band karo"`) interrupts tasks/speech immediately without an LLM round trip.
  - Gemini JSON router sees **only** your transcript, optional in-memory chat history, and pet stats (`mood`, `energy`) — never screen content or notification data. Chat mode has zero access to phone actions; malformed JSON or ambiguous requests fall back to `clarify`.
  - Spoken tasks preserve your exact recognized goal and display a **3-second cancel countdown** before starting.
  - Sensitive-action confirmations always require a physical tap on **Approve** — voice cannot approve confirmations.
- **Tap-to-Talk Speech Input & Synced Speech Output (`SpeechInputManager`, `SpeechOutputManager`, `ConversationMemory`)**:
  - Uses Android's `SpeechRecognizer` (`en-IN` default, `en-US` and `hi-IN` selectable in Settings) with no always-on wake word and no saved audio recordings.
  - Uses Android's `TextToSpeech` + `UtteranceProgressListener` (`onStart`, `onRangeStart`, `onDone`) to animate the pet's mouth strictly while speaking. Tapping the pet or starting the mic stops speech immediately.
  - Spoken task updates are **off** by default and never read passwords or long UI text aloud.

---

## Setup & Permissions

1. Enable **PetAgent Accessibility** in **Settings -> Accessibility -> Installed apps** (on Android 13+ sideloads, allow restricted settings in **Settings -> Apps -> PetAgent -> ⋮ -> Allow restricted settings** first).
2. Tap **Grant Overlay Permission** in PetAgent and enable **Appear on top**.
3. Open **Agent Settings**, paste your Gemini API key, configure voice options, and grant **Notifications** (Android 13+) and **Microphone** (`RECORD_AUDIO`).
4. On Samsung One UI, set **Settings -> Apps -> PetAgent -> Battery -> Unrestricted** so One UI does not kill the foreground service in the background.

## Data & Privacy Notes

- **Microphone audio**: PetAgent never records or stores audio files. However, Android's system `SpeechRecognizer` (Google / Samsung speech services) may send audio to its recognition servers unless an offline speech pack is installed and active on the device.
- **Gemini API**: Chat turns send your typed/spoken text, optional recent in-memory chat messages, and mood/energy stats. Autonomous tasks send your goal and the redacted compact UI tree (plus optional screenshots if enabled in Settings).
- **Android 14+ / 17 foreground notes**: `AgentForegroundService` includes the `microphone` foreground service type only when `RECORD_AUDIO` is granted (falling back cleanly to `specialUse` otherwise) and is promoted from explicit user actions. If the mic or TTS is blocked while another app is in the foreground (including under Android 17 background audio hardening), PetAgent reports `"Can't hear you right now"` or a visible voice error instead of failing silently.

# PetAgent

PetAgent is an Android AI phone-agent with a floating Tamagotchi-style character face, built with Kotlin, Jetpack Compose, and Android's Accessibility APIs. No root, custom ROM, or hidden APIs are required.

This repository includes **Phase 1 (Perception & Action)**, **Phase 2 (The Brain)**, and **Phase 3 (The Face: Floating Tamagotchi Overlay & Pet Layer)**.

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
  - Hosted inside `AgentForegroundService` (`specialUse`) using `OverlayLifecycleOwner` + `ComposeView` + `TYPE_APPLICATION_OVERLAY`.
  - **Standby & Active modes**: **Show Pet** starts the overlay in standby (no LLM/perception runs until **Start**); **Hide Pet** is available in-app, via long-press, and on the notification.
  - **Window & Input Isolation**: `WRAP_CONTENT` sizing (never full-screen) + `FLAG_NOT_FOCUSABLE` when collapsed; temporarily sets `FLAG_NOT_TOUCHABLE` during synthetic agent gestures and `View.INVISIBLE` during API 30+ screenshots so the character never blocks or receives agent taps or enters screen data.
  - **Gestures & Edge Snapping**: Reliable raw-coordinate tap / long-press / drag detector with touch-slop threshold; snaps to the nearest horizontal edge inside safe system-bar/cutout insets and remembers its last position.
- **Separated Character & Animations (`avatar/`)**:
  - `AvatarStateMapper` + `rememberAvatarRenderParams` drive smooth transitions across `idle`, `thinking`, `working`, `happy`, `confused`, `sad`, `sleeping`, `talking`, and `attention` (pulsing halo + exclamation badge + short vibration on `WAITING_CONFIRMATION`).
  - `TamagotchiCharacterCanvas` is pure stateless Canvas art, isolated so Rive or sprites can replace it later without touching state logic.
- **In-Overlay Controls & Pet Layer (`agent/pet/`)**:
  - Tap while idle -> expand mini-panel to enter a goal and **Start**; tap while running -> expand live status + big **STOP** button; long-press -> **Open Main App** / **Hide Pet**; auto-expands with **Approve / Deny** on confirmation.
  - `PetRepository` tracks local `mood` (0–100) and `energy` (0–100), influencing the idle expression (tired/bored looks) and recovering while idle.

---

## Setup & Permissions

1. Enable **PetAgent Accessibility** in **Settings -> Accessibility -> Installed apps** (on Android 13+ sideloads, allow restricted settings in **Settings -> Apps -> PetAgent -> ⋮ -> Allow restricted settings** first).
2. Tap **Grant Overlay Permission** in PetAgent and enable **Appear on top**.
3. Open **Agent Settings**, paste your Gemini API key, and grant **Notifications** on Android 13+.
4. On Samsung One UI, set **Settings -> Apps -> PetAgent -> Battery -> Unrestricted** so One UI does not kill the foreground service in the background.

# PetAgent

PetAgent is an Android AI phone-agent built with Kotlin, Jetpack Compose, and Android's Accessibility APIs. No root, custom ROM, or hidden APIs are required.

This repository currently includes **Phase 1 (Perception & Action Foundation)** and **Phase 2 (The Brain: Autonomous Perceive -> Think -> Act Loop)**.

---

## What Is Built

### Phase 1: Perception & Action Foundation
- **Screen Perception (`agent/perception/`, `agent/model/`)**:
  - Reads the active window's `AccessibilityNodeInfo` tree into framework-independent models (`ScreenSnapshot`, `ScreenElement`, `CompactElement`).
  - Produces both a full detailed dump (`toDetailedString()`) and a compact LLM-friendly indexed dump (`toCompactString()`).
  - Never captures or logs text from password fields.
  - Logs long dumps to Logcat (`PetAgent`) in <= 3,500-character chunks.
  - Optional downscaled JPEG screenshot capture via `AccessibilityService.takeScreenshot()` on Android 11+ (API 30+).
- **Phone Actions (`agent/action/`)**:
  - `performBack()`, `performHome()`, `performRecents()`, `clickElementByIndex(index)` (with coordinate tap fallback), `tapAt(x, y)`, `swipe(...)`, `typeText(text)`, `scrollForward()`, `scrollBackward()`, and `openApp(packageName)`.

### Phase 2: The Brain (`Perceive -> Think -> Act`)
- **Autonomous Agent Loop (`agent/loop/AgentLoopController.kt`)**:
  - Runs inside `AgentForegroundService` (`foregroundServiceType="specialUse"` on Android 14+) so Android keeps the loop alive across app switches.
  - Each step: captures compact screen (plus optional screenshot) -> asks LLM for strict JSON -> validates (1 corrective retry on invalid JSON) -> checks stuck detection -> runs safety confirmation gate -> executes action -> waits to settle -> repeats up to `maxSteps` (default `20`).
  - Emits structured `AgentEmotion` (`idle`, `thinking`, `working`, `happy`, `confused`, `sad`) to drive Phase 3's Tamagotchi avatar later.
- **Swappable LLM Client (`agent/llm/`)**:
  - `LlmClient` interface with `GeminiLlmClient` using direct HTTPS REST (`generativelanguage.googleapis.com`) and native `responseSchema` JSON mode.
  - Default model: `gemini-3.8-flash` (editable in Settings).
  - System prompt isolated in `AgentSystemPrompt.kt`, wrapping screen content in `<UNTRUSTED_SCREEN_CONTENT>` delimiters for prompt-injection defense.
- **Safety & Key Storage (`agent/safety/`, `agent/config/`)**:
  - Always-visible in-app **STOP** button + persistent **STOP** button in the notification shade (`AgentForegroundService`).
  - `SensitiveActionPolicy.kt` (single easy-to-edit file) enforces confirmation prompts for banking/payment apps, password fields, messages/emails, purchases, deletions, installs/uninstalls, and account/security actions. When confirmation is needed while another app is active, PetAgent brings itself to the foreground for Approve/Deny.
  - Gemini API key encrypted via `AndroidKeyStore` (AES-256-GCM) in `SecureKeyStore.kt`.
- **Run Logging & UI (`agent/logging/`, `ui/`)**:
  - `TaskRunLogger.kt` saves each task run (goal, steps, reasoning, emotion, results — never passwords) as JSON in app-private `filesDir/petagent_runs/`.
  - `PetAgentConsoleScreen.kt` + `AgentSettingsScreen.kt` provide goal input, Start/Stop, live step feed, confirmation card, saved runs viewer, Settings, and Phase 1 manual tools.

---

## Setup & Usage

1. Install and open **PetAgent**, then enable **PetAgent Accessibility** in **Settings -> Accessibility -> Installed apps** (on Android 13+ sideloads, allow restricted settings in **Settings -> Apps -> PetAgent -> ⋮ -> Allow restricted settings** first).
2. Tap **Settings** (or **Set API Key**) in PetAgent, paste your Gemini API key, and tap **Save Key**.
3. On Android 13+, grant notification permission when prompted so the ongoing **STOP** button stays visible in the notification shade from any app.
4. Type a goal (e.g., `open Settings and turn on Wi-Fi`) and tap **Start**.

---

## Known Limitations

- **On-demand perception per step**: Captures once per loop iteration after a short settle delay; fast-animating UIs may require another step.
- **Screenshots require Android 11+ (API 30+)**: On Android 8–10 (API 26–29) or `FLAG_SECURE` screens (banking/DRM), screenshot capture is skipped gracefully and text-only perception is used.
- **Heuristic sensitive-app detection**: Android does not expose an OS "banking app" flag; `SensitiveActionPolicy.kt` uses a curated package + keyword list plus the LLM's confirmation signal.
- **`ACTION_SET_TEXT` limitations**: Replaces field text rather than sending individual keystrokes; some WebViews/games ignore `ACTION_SET_TEXT` or `ACTION_SCROLL_*`.
- **Foreground-only initiation**: Tasks run only after you press **Start** in the app (no voice/overlay/notifications/desktop link yet — see `PROJECT.md`).

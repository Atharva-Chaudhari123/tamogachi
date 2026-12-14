# PetAgent — Architecture & Roadmap

This document provides architectural context and roadmap status for **PetAgent** (package `com.example.tamogachi`, Gradle module `:app`). Future sessions should read this file first before adding features.

---

## Tech Stack & Constraints
- **Language / UI**: Kotlin, Jetpack Compose (Material 3), Gradle Kotlin DSL (`app/build.gradle.kts`)
- **SDK**: `minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`
- **Install model**: Standard non-root Android app using public Android SDK APIs only
- **Dependencies**: Minimal — AndroidX Compose BOM, Core KTX, Activity Compose, Lifecycle Runtime KTX (no external HTTP/JSON/crypto SDKs)

---

## Current Architecture

```text
+-------------------------------------------------------------------+
|                        Presentation & I/O                         |
|  - MainActivity / PetAgentConsoleScreen (goal, STOP, live steps)  |
|  - AgentSettingsScreen (API key, model, maxSteps, screenshots)    |
|  - [Future] Floating Overlay Window (Tamagotchi Avatar + mood)    |
|  - [Future] Voice I/O (SpeechRecognizer / TTS)                    |
+---------------------------------+---------------------------------+
                                  |
                                  v
+-------------------------------------------------------------------+
|               Agent Orchestration & Foreground Host               |
|  - AgentForegroundService (specialUse FGS + shade STOP button)    |
|  - AgentRuntime (facade: StateFlows, settings, delegates)         |
|  - AgentLoopController:                                           |
|      Perceive -> Think -> Validate -> StuckCheck -> SafetyGate    |
|      -> Act -> Settle -> Repeat                                   |
|  - AgentEmotion (idle, thinking, working, happy, confused, sad)   |
|  - SensitiveActionPolicy (banking/payment & sensitive guardrails) |
|  - TaskRunLogger (JSON run logs in filesDir/petagent_runs/)       |
+----------+----------------------+----------------------+----------+
           |                      |                      |
           v                      v                      v
+-------------------+  +--------------------+  +--------------------+
| Perception Layer  |  |    LLM Layer       |  |   Action Layer     |
| ScreenPerceiver   |  | LlmClient          |  | ActionPerformer    |
| Accessibility-    |  | GeminiLlmClient    |  | Accessibility-     |
|  ScreenPerceiver  |  | AgentSystemPrompt  |  |  ActionPerformer   |
| ScreenTreeBuilder |  | DecisionValidator  |  |                    |
+---------+---------+  +--------------------+  +---------+----------+
          |                                              |
          +----------------------+-----------------------+
                                 |
                                 v
                  +-------------------------------+
                  |    PetAccessibilityService    |
                  |  (Android System Binding)     |
                  +-------------------------------+
```

### Key Boundaries for Future Phases
1. **Avatar Integration (Phase 3)**: Observe `AgentRuntime.loopState` (`phase`, `emotion`, `statusMessage`, `pendingConfirmation`, `isRunning`) — `AgentEmotion` values (`idle`, `thinking`, `working`, `happy`, `confused`, `sad`) are already emitted at every step.
2. **Swappable LLM Providers**: Implement `LlmClient` (`agent/llm/LlmModels.kt`) and inject it in `AgentRuntime.ensureInitialized`.
3. **Safety Rules**: All banking/payment packages and sensitive-action keywords live in one file: `agent/safety/SensitiveActionPolicy.kt`.
4. **System Prompt**: All prompt-engineering instructions and JSON schema descriptions live in `agent/llm/AgentSystemPrompt.kt`.

---

## Roadmap

### Phase 1: Perception & Action Foundation — **DONE**
- [x] `PetAccessibilityService` + manifest `<queries>` + XML config (`res/xml/` and `res/xml-v30/`).
- [x] `ScreenTreeBuilder` + `AccessibilityScreenPerceiver` (detailed + compact outputs, password redaction, chunked Logcat `"PetAgent"`, API 30+ optional JPEG screenshot).
- [x] `AccessibilityActionPerformer` (global nav, index click + coordinate fallback, tap, swipe, `ACTION_SET_TEXT`, scroll, `openApp`).
- [x] Phase 1 manual test console & sandbox.

### Phase 2: The Brain (`Perceive -> Think -> Act`) — **DONE**
- [x] `LlmClient` interface + `GeminiLlmClient` (direct HTTPS REST, default `gemini-3.8-flash`, `responseSchema` JSON mode, timeouts & offline error handling).
- [x] `AgentSystemPrompt` with `<UNTRUSTED_SCREEN_CONTENT>` prompt-injection defense and `AgentEmotion` output.
- [x] `DecisionValidator` (strict JSON & parameter validation with 1 corrective retry).
- [x] `AgentLoopController` + `StuckDetector` + configurable step limit (default 20).
- [x] `SensitiveActionPolicy` + in-app Approve/Deny confirmation gate (auto-brings `MainActivity` to foreground when triggered).
- [x] `AgentForegroundService` (`specialUse`) with persistent notification-shade **STOP** button.
- [x] `SecureKeyStore` (`AndroidKeyStore` AES-256-GCM) + `AgentSettingsRepository` + `AgentSettingsScreen`.
- [x] `TaskRunLogger` (JSON task history without passwords) + live step UI + unit tests.

### Phase 3: Tamagotchi Avatar & Floating Overlay — **TODO**
- [ ] Request `SYSTEM_ALERT_WINDOW` and render a draggable Compose overlay avatar (`WindowManager` + `ComposeView`).
- [ ] Animate the Tamagotchi character directly from `AgentRuntime.loopState.value.emotion` & `phase`.
- [ ] Tap avatar to expand quick goal input, view confirmation prompts, or tap STOP without leaving the current app.

### Phase 4: Notification Listener & Proactive Triggers — **TODO**
- [ ] Implement `NotificationListenerService` feeding structured notifications into perception.
- [ ] User-approved notification summaries and reply workflows.

### Phase 5: Voice Interface — **TODO**
- [ ] `RECORD_AUDIO` permission, Speech-to-Text goal input, and Text-to-Speech responses synced with avatar speaking animations.

### Phase 6: Desktop Companion Link — **TODO**
- [ ] Secure WebSocket / LAN / Tailscale bridge between PetAgent on the phone and a desktop companion daemon.

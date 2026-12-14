# PetAgent — Architecture & Roadmap

This document provides architectural context and roadmap status for **PetAgent** (package `com.example.tamogachi`, Gradle module `:app`). Future sessions should read this file first before adding features.

---

## Tech Stack & Constraints
- **Language / UI**: Kotlin, Jetpack Compose (Material 3 + Canvas), Gradle Kotlin DSL (`app/build.gradle.kts`)
- **SDK**: `minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`
- **Install model**: Standard non-root Android app using public Android SDK APIs only
- **Dependencies**: Minimal — AndroidX Compose BOM, Core KTX, Activity Compose, Lifecycle Runtime KTX (no external HTTP/JSON/crypto/animation SDKs)

---

## Current Architecture

```text
+-------------------------------------------------------------------+
|                        Presentation & Face                        |
|  - MainActivity / PetAgentConsoleScreen + AgentSettingsScreen     |
|  - FloatingOverlayManager + FloatingOverlayContent (WRAP_CONTENT) |
|  - OverlayLifecycleOwner (Lifecycle + SavedState + ViewModelStore)|
|  - Avatar: AvatarStateMapper -> AvatarAnimator -> Canvas Renderer |
+---------------------------------+---------------------------------+
                                  |
                                  v
+-------------------------------------------------------------------+
|               Agent Orchestration & Foreground Host               |
|  - AgentForegroundService (specialUse: Standby & Active modes)    |
|  - AgentRuntime (facade: StateFlows, settings, pet, overlay)      |
|  - AgentLoopController:                                           |
|      Perceive -> Think -> Validate -> StuckCheck -> SafetyGate    |
|      (with timeout) -> Act -> Settle -> Repeat                    |
|  - PetRepository (mood & energy persisted in SharedPreferences)   |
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
| (hides overlay on |  | DecisionValidator  |  | (overlay touch     |
|  API 30+ shots)   |  |                    |  |  passthrough)      |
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
1. **Swapping Character Art (Rive / Sprites)**: Replace only `avatar/TamagotchiCharacterCanvas.kt`; `avatar/AvatarModels.kt` (`AvatarRenderParams`, `AvatarStateMapper`) and `avatar/AvatarAnimator.kt` remain intact.
2. **Voice Talking Animation (Phase 5)**: `AvatarExpression.TALKING` is already implemented and animated; wire TTS speaking state into `AvatarStateMapper`.
3. **Swappable LLM Providers**: Implement `LlmClient` (`agent/llm/LlmModels.kt`) and inject it in `AgentRuntime.ensureInitialized`.
4. **Safety Rules & System Prompt**: Edit `agent/safety/SensitiveActionPolicy.kt` and `agent/llm/AgentSystemPrompt.kt`.

---

## Roadmap

### Phase 1: Perception & Action Foundation — **DONE**
- [x] `PetAccessibilityService` + manifest `<queries>` + XML config (`res/xml/` and `res/xml-v30/`).
- [x] `ScreenTreeBuilder` + `AccessibilityScreenPerceiver` + `AccessibilityActionPerformer`.
- [x] Phase 1 manual test console & sandbox.

### Phase 2: The Brain (`Perceive -> Think -> Act`) — **DONE**
- [x] `LlmClient` + `GeminiLlmClient` (`gemini-3.8-flash` default, `responseSchema` JSON mode).
- [x] `AgentSystemPrompt` (`<UNTRUSTED_SCREEN_CONTENT>` injection defense + target accuracy rules).
- [x] `DecisionValidator`, `AgentLoopController`, `StuckDetector`, `SensitiveActionPolicy`, `SecureKeyStore`, `TaskRunLogger`.
- [x] `AgentForegroundService` (`specialUse`) with notification-shade **STOP**.

### Phase 3: Tamagotchi Avatar & Floating Overlay — **DONE**
- [x] `OverlayLifecycleOwner` + `FloatingOverlayManager` (`TYPE_APPLICATION_OVERLAY`, `WRAP_CONTENT`, edge-snapping, saved position, `FLAG_NOT_TOUCHABLE` gesture passthrough, screenshot hiding).
- [x] `AgentForegroundService` standby mode (`Show Pet` / `Hide Pet` in-app, long-press menu, and notification).
- [x] Separated `AvatarModels` / `AvatarAnimator` / `TamagotchiCharacterCanvas` (`idle`, `thinking`, `working`, `happy`, `confused`, `sad`, `sleeping`, `talking`, `attention`).
- [x] Auto-expanding in-overlay confirmation card with short vibration + configurable timeout (default 60s, treated as Deny).
- [x] Light `PetRepository` (`mood` & `energy` stats influencing idle animation).

### Phase 4: Notification Listener & Proactive Triggers — **TODO**
- [ ] Implement `NotificationListenerService` feeding structured notifications into perception.
- [ ] User-approved notification summaries and reply workflows.

### Phase 5: Voice Interface — **TODO**
- [ ] `RECORD_AUDIO` permission, Speech-to-Text goal input, and Text-to-Speech responses driving `AvatarExpression.TALKING`.

### Phase 6: Desktop Companion Link — **TODO**
- [ ] Secure WebSocket / LAN / Tailscale bridge between PetAgent on the phone and a desktop companion daemon.

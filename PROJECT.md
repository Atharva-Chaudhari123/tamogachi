# PetAgent — Architecture & Roadmap

This document provides architectural context and roadmap status for **PetAgent** (package `com.example.tamogachi`, Gradle module `:app`). Future sessions should read this file first before adding features.

---

## Tech Stack & Constraints
- **Language / UI**: Kotlin, Jetpack Compose (Material 3 + Canvas), Gradle Kotlin DSL (`app/build.gradle.kts`)
- **SDK**: `minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`
- **Install model**: Standard non-root Android app using public Android SDK APIs only
- **Dependencies**: Minimal — AndroidX Compose BOM, Core KTX, Activity Compose, Lifecycle Runtime KTX, plus `com.squareup.okhttp3:okhttp` (`5.5.1`) for bidirectional `wss://` Gemini Live WebSocket streaming

---

## Current Architecture

```text
+-------------------------------------------------------------------+
|                        Presentation & Face                        |
|  - MainActivity / PetAgentConsoleScreen + AgentSettingsScreen     |
|  - FloatingOverlayManager + FloatingOverlayContent (WRAP_CONTENT) |
|  - OverlayLifecycleOwner (Lifecycle + SavedState + ViewModelStore)|
|  - Avatar: AvatarStateMapper -> AvatarAnimator (PCM RMS mouth sync)|
|            -> TamagotchiCharacterCanvas Renderer                  |
+---------------------------------+---------------------------------+
                                  |
                                  v
+-------------------------------------------------------------------+
|               Agent Orchestration & Foreground Host               |
|  - AgentForegroundService (specialUse | microphone: Live, Face,   |
|    and Task loop host)                                            |
|  - AgentRuntime (facade: StateFlows, settings, pet, overlay, live)|
|  - AgentLoopController:                                           |
|      Perceive -> Think -> Validate -> StuckCheck -> SafetyGate    |
|      (with timeout + external confirmation) -> Act -> Settle      |
|  - Gemini Live Voice Layer (agent/voice/):                        |
|      LiveAudioEngine (16kHz AEC capture + 24kHz AudioTrack out)   |
|      <-> GeminiLiveClient / GeminiLiveProtocol (BidiGenerateContent)|
|      -> LiveToolExecutor (toolCall/toolResponse + SafetyGate)     |
|      -> PetSoundEffects (24kHz synthesized tactile SFX chirps)    |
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
| ScreenPerceiver   |  | AgentSystemPrompt  |  |  ActionPerformer   |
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
2. **Voice Personality & Live Tools**: Edit `agent/voice/PetPersonalityPrompt.kt` or `agent/voice/LiveToolDeclarations.kt` / `LiveToolExecutor.kt` without touching `AgentLoopController`.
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
- [x] Separated `AvatarModels` / `AvatarAnimator` / `TamagotchiCharacterCanvas` (`idle`, `listening`, `thinking`, `working`, `happy`, `confused`, `sad`, `sleeping`, `talking`, `attention`).
- [x] Auto-expanding in-overlay confirmation card with short vibration + configurable timeout (default 60s, treated as Deny).
- [x] Light `PetRepository` (`mood` & `energy` stats influencing idle animation).

### Phase 4: Gemini Live Voice & Real-Time Assistant — **DONE**
- [x] `RECORD_AUDIO` runtime permission + guarded `FOREGROUND_SERVICE_MICROPHONE` fallback in `AgentForegroundService`.
- [x] Persistent OkHttp WebSocket (`GeminiLiveClient`, `GeminiLiveProtocol`) to `BidiGenerateContent` with `gemini-4-live`, `AUDIO` modality, `speechConfig` preset voices (`Aoede`/`Puck`/`Kore`/`Charon`/`Fenrir`), `inputAudioTranscription`, `outputAudioTranscription`, `setupComplete` handshake, inactivity timeout, and auto-reconnect.
- [x] Full-duplex streaming PCM (`LiveAudioEngine`): 16 kHz mono capture with `VOICE_COMMUNICATION` + `AcousticEchoCanceler` + `NoiseSuppressor`; low-latency 24 kHz mono streaming `AudioTrack` output with real-time RMS mouth sync.
- [x] Instant barge-in (`serverContent.interrupted` flushes queued playback immediately and transitions back to `listening`).
- [x] Synthesized 24 kHz local SFX (`PetSoundEffects` / `LiveSfxSynthesizer`) with subtle pitch randomization for connect, speech-end chirp, tool start, barge-in, and errors.
- [x] Live function calling (`LiveToolDeclarations`, `LiveToolExecutor`) wiring phone actions and autonomous `run_phone_task` loops with `SensitiveActionPolicy` manual confirmation gates.

### Phase 5: Notification Listener & Proactive Triggers — **TODO**
- [ ] Implement `NotificationListenerService` feeding structured notifications into perception.
- [ ] User-approved notification summaries and reply workflows.

### Phase 6: Desktop Companion Link — **TODO**
- [ ] Secure WebSocket / LAN / Tailscale bridge between PetAgent on the phone and a desktop companion daemon.

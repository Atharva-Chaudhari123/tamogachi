# PetAgent — Architecture & Roadmap

This document provides architectural context and roadmap status for **PetAgent** (package `com.example.tamogachi`, Gradle module `:app`). Future sessions should read this file first before adding features.

---

## Tech Stack & Constraints
- **Language / UI**: Kotlin, Jetpack Compose (Material 3), Gradle Kotlin DSL (`app/build.gradle.kts`)
- **SDK**: `minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`
- **Install model**: Standard non-root Android app using public Android SDK APIs only (`AccessibilityService`, `GestureDescription`, `PackageManager`, and future standard Android services)
- **Dependencies**: Minimal — only standard AndroidX Compose BOM, Core KTX, Activity Compose, and Lifecycle Runtime KTX

---

## Planned Architecture

PetAgent separates device I/O (Perception & Action) from decision-making (LLM Loop) and presentation (Tamagotchi Avatar):

```text
+-------------------------------------------------------------------+
|                        Presentation & I/O                         |
|  - MainActivity / PetAgentConsoleScreen (manual test console)     |
|  - [Future] Floating Overlay Window (Tamagotchi Avatar + mood)    |
|  - [Future] Voice I/O (SpeechRecognizer / TTS / wake/push-to-talk)|
+---------------------------------+---------------------------------+
                                  |
                                  v
+-------------------------------------------------------------------+
|                    Agent Orchestration Layer                      |
|  - AgentRuntime (current facade: StateFlows + delegates)          |
|  - [Future] AgentLoopController:                                  |
|      Perceive -> Think (LLM) -> Safety Gate -> Act -> Repeat      |
|  - [Future] AgentState (Idle, Observing, Thinking, Acting, Happy, |
|      Confused, Error) driving Avatar animations                   |
+----------------+---------------------------------+----------------+
                 |                                 |
                 v                                 v
+--------------------------------+ +--------------------------------+
|       Perception Layer         | |          Action Layer          |
|  Interface: ScreenPerceiver    | |  Interface: ActionPerformer    |
|  - AccessibilityScreenPerceiver| |  - AccessibilityActionPerformer |
|  - ScreenTreeBuilder           | |  - Global nav, index click     |
|  - [Future] NotificationFeed   | |    (+ tap fallback), gestures, |
|  - [Future] DesktopContext     | |    typeText, scroll, openApp   |
+----------------+---------------+ +---------------+----------------+
                 |                                 |
                 +----------------+----------------+
                                  |
                                  v
                  +-------------------------------+
                  |    PetAccessibilityService    |
                  |  (Android System Binding)     |
                  +-------------------------------+
```

### Key Architectural Boundaries (Keep Clean!)
1. **`ScreenPerceiver` (`agent/perception/ScreenPerceiver.kt`)**: Returns pure-Kotlin `ScreenSnapshot` models with no `AccessibilityNodeInfo` leakage. The LLM prompt builder should consume `snapshot.toCompactString()` (or `snapshot.compactElements`) directly.
2. **`ActionPerformer` (`agent/action/ActionPerformer.kt`)**: Accepts simple primitives (`index`, coordinates, text, package name) and returns `ActionResult`. Future LLM tool calls map 1:1 to methods on `ActionPerformer`.
3. **`AgentRuntime` (`agent/AgentRuntime.kt`)**: Single coordination point holding `isServiceConnected`, `lastSnapshot`, and `logs`. Future `AgentLoopController` and `AvatarState` flows should live alongside or compose with `AgentRuntime`.
4. **Safety Policy**: Any future autonomous loop must enforce explicit confirmation gates before sensitive actions (sending messages, emails, calls, payments, deleting data, changing security settings).

---

## Roadmap

### Stage 1: Perception & Action Foundation — **DONE**
- [x] Configure `minSdk = 26`, `<queries>` package visibility, and `PetAccessibilityService` manifest + XML metadata (`canRetrieveWindowContent`, `canPerformGestures`, `flagReportViewIds`, `flagRetrieveInteractiveWindows`).
- [x] Implement `ScreenTreeBuilder` + `AccessibilityScreenPerceiver` with full & compact outputs, password field redaction, edge-case handling, and chunked Logcat logging (`PetAgent`).
- [x] Implement `AccessibilityActionPerformer` (back, home, recents, click by compact index with coordinate tap fallback, tap, swipe, type into focused field, scroll forward/backward, open app by package name).
- [x] Build `AgentRuntime` facade and `PetAccessibilityService` lifecycle wiring.
- [x] Build Material 3 test console (`PetAgentConsoleScreen`) with status indicator, settings shortcut, 5s delayed screen dump, action testers, local sandbox, and in-app log panel.
- [x] Unit tests for `ScreenTreeBuilder` and `PetLogger`.

### Stage 2: LLM Reasoning Loop (`Perceive -> Think -> Act`) — **TODO**
- [ ] Define `AgentLoopState` (`IDLE`, `PERCEIVING`, `THINKING`, `ACTING`, `WAITING_CONFIRMATION`, `ERROR`, `DONE`) as a `StateFlow`.
- [ ] Add `LlmClient` interface + structured action schema (JSON tool calls mapping to `ActionPerformer` + `DONE` / `ASK_USER` / `WAIT`).
- [ ] Add step budget, loop detection (repeated identical screenshots/actions), and human confirmation guardrails for sensitive apps/actions.

### Stage 3: Tamagotchi Avatar & Floating Overlay — **TODO**
- [ ] Add `SYSTEM_ALERT_WINDOW` permission flow and foreground overlay service (`WindowManager` + Compose `ComposeView` with `LifecycleOwner`).
- [ ] Design Tamagotchi-style animated character reacting in real time to `AgentLoopState` (blinking idle, scanning eyes while perceiving, thinking bubble, happy bounce on success, dizzy/sad on failure).
- [ ] Tap avatar to expand quick chat/goal prompt or pause/stop the agent immediately.

### Stage 4: Notification Listener & Proactive Triggers — **TODO**
- [ ] Implement `NotificationListenerService` (`BIND_NOTIFICATION_LISTENER_SERVICE`) feeding structured notification events into the perception layer.
- [ ] Allow rule-based or LLM-assisted summaries and user-approved replies.

### Stage 5: Voice Interface — **TODO**
- [ ] Add `RECORD_AUDIO` permission, Speech-to-Text (`SpeechRecognizer` or Whisper/cloud endpoint), and Text-to-Speech (`TextToSpeech`) tied to avatar mouth/speaking animations.

### Stage 6: Desktop Companion Link — **TODO**
- [ ] Add secure WebSocket / LAN / Tailscale bridge between PetAgent on the phone and a desktop companion daemon for cross-device commands and shared context.

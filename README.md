# PetAgent

PetAgent is an Android AI phone-agent foundation built with Kotlin, Jetpack Compose, and Android's Accessibility APIs. No root, custom ROM, or hidden APIs are required.

This repository currently implements **Stage 1: Perception & Action Foundation** — the sensory and motor layers that read any on-screen UI and perform user-like interactions, plus a Material 3 test console for manual verification.

---

## What Was Built (Stage 1)

### 1. Screen Perception (`agent/perception/`, `agent/model/`)
- Reads the active window's `AccessibilityNodeInfo` tree into framework-independent data models (`ScreenSnapshot`, `ScreenElement`, `CompactElement`).
- Captures text, `contentDescription`, `hintText`, class name / short type, `viewIdResourceName`, screen bounds + center coordinates, and flags (`clickable`, `longClickable`, `editable`, `scrollable`, `focused`, `checkable`, `checked`, `enabled`, `visibleToUser`, `password`).
- Produces two outputs:
  - **Detailed (`toDetailedString()`)**: indented full tree dump of traversed nodes.
  - **Compact (`toCompactString()`)**: filtered list containing only visible, non-empty elements that either carry text/description/hint or are interactive, numbered `[0], [1], ...` with center coordinates and bounds for LLM consumption.
- **Password protection**: detects `isPassword` and `InputType` password variations and never reads or stores text from password fields.
- **Graceful edge-case handling**: handles disconnected service, `null` active window (`NO_ACTIVE_WINDOW`), empty trees (`EMPTY_SCREEN`), and `SecurityException` / blocked windows (`ACCESS_BLOCKED`) without crashing.
- **Chunked Logcat output**: logs both detailed and compact dumps under the tag `PetAgent`, split into <= 3,500-character chunks along newline boundaries so Logcat never truncates long trees.

### 2. Phone Actions (`agent/action/`)
- **System navigation**: `performBack()`, `performHome()`, `performRecents()` via `AccessibilityService.performGlobalAction`.
- **Click element by compact index**: `clickElementByIndex(index)` tries `AccessibilityNodeInfo.ACTION_CLICK` first and falls back to a coordinate tap gesture at the element's center if the node is stale or rejects `ACTION_CLICK`.
- **Touch gestures**: `tapAt(x, y)` and `swipe(startX, startY, endX, endY, durationMs)` via `dispatchGesture` (`GestureDescription`).
- **Text input**: `typeText(text)` locates the focused editable input (`FOCUS_INPUT`) and runs `ACTION_SET_TEXT` (redacting password field values from logs).
- **Scrolling**: `scrollForward()` and `scrollBackward()` locate the best visible scrollable container (preferring nodes that advertise the requested scroll action and largest area).
- **App launching**: `openApp(packageName)` uses `PackageManager.getLaunchIntentForPackage` with an Android 11+ `<queries>` `MAIN`/`LAUNCHER` declaration in `AndroidManifest.xml`.
- Every action returns an `ActionResult(success, actionName, message)` and logs both to Logcat (`PetAgent`) and the in-app log panel.

### 3. Material 3 Test Console (`ui/PetAgentConsoleScreen.kt`)
- Displays live Accessibility service connection status and a button to open **Settings -> Accessibility**.
- **Dump Now** and **Dump in 5s** (with countdown so you can switch to any other app before capture).
- Switchable **Compact (LLM)** vs **Detailed** snapshot viewer.
- Interactive testers for every action, optional **5s delay** toggle for cross-app action testing, a **Local Test Sandbox** (click counter, text field, password field), and an **In-App Action Log**.

---

## Project Structure

```text
app/src/main/java/com/example/tamogachi/
├── MainActivity.kt
├── service/
│   └── PetAccessibilityService.kt          # Android AccessibilityService lifecycle
├── agent/
│   ├── AgentRuntime.kt                     # Facade & StateFlow hub (ScreenPerceiver + ActionPerformer)
│   ├── model/
│   │   ├── ScreenModels.kt                 # ScreenSnapshot, ScreenElement, CompactElement, ElementBounds
│   │   └── ActionModels.kt                 # ActionResult, AgentLogEntry
│   ├── perception/
│   │   ├── ScreenPerceiver.kt              # Perception interface
│   │   ├── ScreenTreeBuilder.kt            # Pure-Kotlin filtering, password redaction, formatting
│   │   └── AccessibilityScreenPerceiver.kt # AccessibilityNodeInfo traversal + index-to-node cache
│   ├── action/
│   │   ├── ActionPerformer.kt              # Action interface
│   │   └── AccessibilityActionPerformer.kt # Global actions, click+fallback, gestures, typing, scroll, launch
│   └── util/
│       └── PetLogger.kt                    # Logcat "PetAgent" chunked logger
└── ui/
    ├── PetAgentConsoleScreen.kt            # Material 3 verification console
    └── theme/                              # Material 3 theme
```

---

## Enabling the Accessibility Service (Samsung / Android 13+)

1. Install and open **PetAgent** once.
2. Tap **Accessibility Settings** in the app (or open **Settings -> Accessibility -> Installed apps -> PetAgent Accessibility**).
3. If the toggle is greyed out with *"Restricted setting"* (Android 13+ sideload protection):
   - Open **Settings -> Apps -> PetAgent**.
   - Tap the **⋮ (three-dot menu)** in the top-right corner -> **Allow restricted settings** -> confirm with PIN/biometric.
   - Return to **Settings -> Accessibility -> Installed apps -> PetAgent Accessibility** and toggle it **On**.

---

## Known Limitations

- **On-demand perception only**: Screen snapshots are captured when requested (`captureScreen()`), not continuously on every UI event.
- **Secure / protected windows**: Apps or screens marked `FLAG_SECURE` (banking apps, incognito tabs, lock screen, biometric/system permission prompts) return `NO_ACTIVE_WINDOW` or block content access by Android design.
- **Custom-rendered UIs (games, Flutter/Canvas without semantics, some WebViews)**: May expose few or no `AccessibilityNodeInfo` nodes, or reject `ACTION_SET_TEXT` / `ACTION_SCROLL_*`. Coordinate `tapAt` and `swipe` still work on these screens.
- **`ACTION_SET_TEXT` behavior**: `typeText` sets the text of the focused field rather than simulating individual keystrokes; appending requires reading existing text first or custom key injection (not implemented in Stage 1).
- **Android 11+ package visibility**: `openApp(packageName)` queries launchable `MAIN`/`LAUNCHER` apps via `<queries>` in `AndroidManifest.xml`; packages without a launcher activity cannot be launched.
- **No LLM, overlay avatar, voice, notifications, or desktop link yet**: Planned for upcoming stages (see `PROJECT.md`).

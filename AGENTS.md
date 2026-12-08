# AGENTS.md — Jarvis Android (Token-Efficient Codebase Index)

Read this file first before scanning source files. Target device: **Samsung Galaxy S24 Ultra (One UI 9, minSdk 29, targetSdk 34)**.

## 1. Architecture & File Map
All Kotlin sources live under `android/app/src/main/java/com/jarvis/assistant/`:

- `JarvisApp.kt` — `Application` singleton; exposes `database: JarvisDatabase`.
- `ui/MainActivity.kt` — Jetpack Compose HUD (`Titanium Slate` theme: `#0D0E10` bg, `#17191D` surface, `#22252B` elevated, `#F4F4F5` fg, `#93C5FD`/`#C4B5FD` accents). Contains `SiriGeminiOrb`, floating capsule navbar (`Home`, `Routines`, `Activity`, `Settings`), and bottom command pill.
- `ui/JarvisOverlayManager.kt` — Gemini-style floating Titanium Slate bottom sheet rendered over any foreground app via `WindowManager` (`TYPE_APPLICATION_OVERLAY`).
- `audio/BudsAudioManager.kt` — Samsung Buds 3 audio router. Keeps A2DP stereo by default; opens Bluetooth SCO / `AudioDeviceInfo.TYPE_BLE_HEADSET` mic **only** during `askAndListen()` / `listenOnce()` windows, then restores A2DP.
- `audio/HotwordManager.kt` — Always-on offline `"Jarvis"` wake-word spotter (Vosk grammar KWS on phone `VOICE_RECOGNITION` mic; works with or without Buds 3 connected).
- `service/JarvisCoreService.kt` — Persistent `ForegroundService`. Runs proactive loop (usage sampling + 15-min calendar meeting check), schedules exact alarms, and handles Buds 3 voice triggers (`ACTION_VOICE_TRIGGER`).
- `service/JarvisNotificationService.kt` — `NotificationListenerService`. Caches `RemoteInput` inline reply actions and delegates incoming messages to `JarvisBrain.evaluateIncomingMessage()`.
- `service/JarvisAccessibilityService.kt` — `AccessibilityService`. Launches meeting URLs and clicks `"Join now"` / `"Join meeting"` / `"Join"`.
- `service/JarvisVoiceInteractionService.kt` — Registers Jarvis as default assistant for Buds 3 pinch-and-hold (`VoiceInteractionService` + `JarvisVoiceSessionService`).
- `service/BootReceiver.kt` & `service/RoutineAlarmReceiver.kt` — Boot restart & exact meeting-join alarm receiver.
- `brain/JarvisBrain.kt` — Hybrid ReAct agent (`processUserQuery`, `evaluateIncomingMessage`). Fast deterministic router + JSON tool-calling loop via `LocalLlmManager` (or optional Gemini API fallback).
- `brain/AgentTools.kt` — 18 device & app tools (Screen/UI Automation, Notifications & Messaging, Calendar/Alarms/Timers, Phone/Contacts/Apps, Media/System Controls, Web Search).
- `brain/CalendarWatcher.kt` — Queries `CalendarContract.Events` for Teams/Meet/Zoom URLs.
- `brain/UsageHabitTracker.kt` — Samples `UsageStatsManager` into Room.
- `brain/SamsungRoutineBridge.kt` — Classifies habits (`SAMSUNG_NATIVE` vs `JARVIS_INTERNAL`) and deep-links to `com.samsung.android.app.routines`.
- `data/Entities.kt`, `data/JarvisDao.kt`, `data/JarvisDatabase.kt` — Room DB (`jarvis_memory.db`) with `habit_events`, `auto_reply_rules`, `interaction_logs`.

## 2. CI / Build Pipeline
- Workflow: `.github/workflows/build-apk.yml` (JDK 17, Gradle 8.0, AGP 8.0.2, Kotlin 1.9.22).
- Scripts: `scripts/generate_icons.py` (Pillow launcher icons), `scripts/generate_version_json.py` (OTA metadata).
- Keystores: `android/keystore/release.keystore` (`jarviskey`), `android/keystore/debug.keystore`.
- Outputs committed to `builds/jarvis-v<VERSION>.apk`, `builds/jarvis-latest.apk`, and `version.json`.

## 3. Rules for Agents Editing This Repo
1. **Do not** keep Bluetooth SCO mic open continuously—always use windowed `BudsAudioManager.askAndListen()` / `listenOnce()`.
2. **Keep `android/app/build.gradle` in Groovy DSL** so the CI `sed` version-bump command works.
3. **Maintain Titanium Slate tokens** (`#0D0E10`, `#17191D`, `#22252B`, `#F4F4F5`, `#A1A1AA`, `#93C5FD`) and minimal cardless Home layout in `MainActivity.kt`.
4. **Delegate system toggles** (DND, Wi-Fi, Battery) to `SamsungRoutineBridge`; keep AI/voice/UI automation in Jarvis.
5. **Always update `docs/ui-preview.html`** whenever any UI-related changes are made so the interactive preview stays in sync with the Android app.

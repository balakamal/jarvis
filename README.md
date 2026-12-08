# Jarvis Assistant (Samsung S24 Ultra • One UI 9)

Offline-first, hands-free personal assistant built with **Kotlin + Jetpack Compose**, tuned for **Samsung Galaxy S24 Ultra** and **Samsung Galaxy Buds 3**.

## Key Capabilities
- **Samsung Buds 3 Windowed Voice:** Stays in high-quality A2DP stereo; opens the Bluetooth mic only during active prompt/reply windows or Pinch-and-Hold (`VoiceInteractionService`).
- **Auto-Join Meetings:** Watches `CalendarContract` and uses `AccessibilityService` to open Teams/Meet/Zoom links and tap **Join** automatically.
- **Background Message Auto-Reply:** Uses `NotificationListenerService` + `RemoteInput` to reply inline (or ask for confirmation via Buds 3 when unsure).
- **Hybrid Routines:** Delegates system-level habits (DND, Wi-Fi, Battery) to **Samsung Modes & Routines** (`SamsungRoutineBridge`) and handles AI/app automation internally.
- **Offline-First Brain:** Local Room memory + intent routing, calling the internet only when live web data is required.

## Sideloading & Restricted Settings (Android 13+ / One UI)
When installing the APK directly (via GitHub/browser/file manager), Android 13+ marks sideloaded apps as restricted (`ACCESS_RESTRICTED_SETTINGS`), which greys out **Hands-Free Accessibility** and **Notification Auto-Reply** in system settings.

To enable them:
1. In Jarvis (**System** tab → **One UI 9 Permissions**), tap **Hands-Free Accessibility** or **Notification Auto-Reply**.
2. Tap **1. Settings** and tap the greyed-out Jarvis entry once (Android 14+ requires this attempt before showing the App Info option).
3. Tap **2. App Info** → tap **⋮** (top-right) → **Allow restricted settings**, then return to enable the toggle.

For ADB / developer installs, you can also grant it directly:
```bash
adb shell appops set com.jarvis.assistant ACCESS_RESTRICTED_SETTINGS allow
```

For AI agents working on this repo, read [AGENTS.md](AGENTS.md) first for the complete codebase index.

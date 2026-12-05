# Jarvis Assistant (Samsung S24 Ultra • One UI 9)

Offline-first, hands-free personal assistant built with **Kotlin + Jetpack Compose**, tuned for **Samsung Galaxy S24 Ultra** and **Samsung Galaxy Buds 3**.

## Key Capabilities
- **Samsung Buds 3 Windowed Voice:** Stays in high-quality A2DP stereo; opens the Bluetooth mic only during active prompt/reply windows or Pinch-and-Hold (`VoiceInteractionService`).
- **Auto-Join Meetings:** Watches `CalendarContract` and uses `AccessibilityService` to open Teams/Meet/Zoom links and tap **Join** automatically.
- **Background Message Auto-Reply:** Uses `NotificationListenerService` + `RemoteInput` to reply inline (or ask for confirmation via Buds 3 when unsure).
- **Hybrid Routines:** Delegates system-level habits (DND, Wi-Fi, Battery) to **Samsung Modes & Routines** (`SamsungRoutineBridge`) and handles AI/app automation internally.
- **Offline-First Brain:** Local Room memory + intent routing, calling the internet only when live web data is required.

For AI agents working on this repo, read [AGENTS.md](AGENTS.md) first for the complete codebase index.

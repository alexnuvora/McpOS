# McpOS Android Companion — 0.1.1 alpha
Private development build for Android 10+ (API 29), Kotlin, target API 35. Existing Android pairing codes remain platform-specific.

## Status session
Pair via the dashboard's Android option. Press Start foreground connection. The authenticated heartbeat enables the status-only capability for this Android device; leaving the app stops polling and attempts to clear permission and mark offline. Network failure can delay the offline indicator; no local action is accepted after stopping.

## One screenshot per explicit request
Enable screenshot requests before starting the session and grant notification permission. AI must target the Android device ID. Approve the specific request in McpOS, then choose a screen or app in the Android system consent UI. The visible foreground service takes one frame, releases MediaProjection, rechecks command authorization, then returns a JPEG. Notification Stop cancels pending capture. Secure/protected content may be blank or unavailable; no bypass. The session stops when leaving the companion. Restart it to accept another request.

## Limitations
No touch, text, accessibility inspection, app launching or unattended background control in this version. Requires updated server and APK; actual Samsung capture and consent still need device testing. Debug APK builds can use different signing certificates; if Android refuses an update, revoke the old phone in the dashboard before uninstalling and re-pair the new installation. Do not disable security protections. Stable owner-controlled release signing is needed before wider distribution.

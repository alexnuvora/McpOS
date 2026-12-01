# McpOS Android 0.2.0 alpha — private testing

Android 10+ companion. Pair with an Android code from the dashboard. Start a visible, user-initiated background session (30 minutes maximum; no boot restart). Android may terminate the session; stop via the persistent notification or app. Notification permission is mandatory.

## Optional approved app control
Select up to five non-sensitive launcher apps in McpOS. Enable the optional McpOS accessibility service in Android Settings, then tick app controls and start the session. Every action needs a fresh approval via its notification. Review the exact action and package; return to the selected app. No silent or unattended accessibility execution. Locked devices, system/permission/installer UI, sensitive/password nodes and mismatched active packages are refused. Accessibility classification is not a guarantee against exposing sensitive content: never select banking, authentication or private apps. Turn the service off in Android Settings when finished.

The explicit `mcpos_android_action` tool supports snapshot (bounded visible labels, classes and bounds), tap/swipe (coordinates relative to target app), scroll up/down, replace focused non-password text, Back/Enter, and launch/switch to selected apps. It returns a command ID for status retrieval; do not retry pending actions. Windows tools remain Windows-only by default.

Enable screenshot requests for standalone MediaProjection screenshots. For action screenshots on Android 14+, the AI may request a screenshot and the phone user must tick the separate screenshot checkbox on that approval. It captures only the approved app window, if still active and not protected by Android. Older Android versions report unavailable. An action may dispatch without achieving the intended outcome; confirm results visually.

Private debug APK only: signing may differ between CI runs, requiring reinstall and re-pairing. Android app-store accessibility and foreground-service policy review, stable signing, on-device validation and production rollout remain outstanding. Do not bypass OS restrictions.

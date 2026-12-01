# McpOS Android 0.2.1 alpha — private testing

Android 10+ companion. Pair with an Android code from the dashboard. Start a visible, user-initiated background session (30 minutes maximum; no boot restart). Android may terminate the session; stop via the persistent notification or app. Notification permission is mandatory.

## Optional approved app control
Select up to five non-sensitive launcher apps in McpOS. Enable the optional McpOS accessibility service in Android Settings, then tick app controls and start the session. Manual mode requires a fresh approval via its notification. Optional Auto mode requires a separate local confirmation when starting a session; it auto-approves only launch, snapshot, tap, swipe and scroll in selected apps. Text and keyboard actions remain manual. A separate opt-in allows after-action screenshots of the approved app in Auto mode. Standalone screen sharing retains Android system consent. Review the exact action and package; return to the selected app. No hidden service, boot restart, lock-screen automation or system permission bypass. Locked devices, system/permission/installer UI, sensitive/password nodes and mismatched active packages are refused. Accessibility classification is not a guarantee against exposing sensitive content: never select banking, authentication or private apps. Turn the service off in Android Settings when finished.

The explicit `mcpos_android_action` tool supports snapshot (bounded visible labels, classes and bounds), tap/swipe (coordinates relative to target app), scroll up/down, replace focused non-password text, Back/Enter, and launch/switch to selected apps. It returns a command ID for status retrieval; do not retry pending actions. Windows tools remain Windows-only by default.

Enable screenshot requests for standalone MediaProjection screenshots. For action screenshots on Android 14+, the AI may request a screenshot and the phone user must tick the separate screenshot checkbox in Manual mode or separately opt in to automatic app screenshots at session start. It captures only the approved app window, if still active and not protected by Android. Older Android versions report unavailable. An action may dispatch without achieving the intended outcome; confirm results visually.

Private debug APK only: signing may differ between CI runs, requiring reinstall and re-pairing. Android app-store accessibility and foreground-service policy review, stable signing, on-device validation and production rollout remain outstanding. Do not bypass OS restrictions.

## 0.2.2 alpha: responsive gestures
- Auto polling targets 750 ms instead of 3 seconds; heartbeat refreshes every 12 seconds or on permission change. Network failures back off. These are scheduling intervals, not measured end-to-end latency.
- Drag uses a 180 ms press-and-hold followed by a continuous movement (400–1800 ms); placement success must be checked visually.
- A batch can contain 1–6 tap/swipe/drag/scroll steps in one selected app, with per-step server authorization, active-window and bounds checks, and a final optional app screenshot. It stops on failure or a changed window; earlier UI actions cannot be rolled back. No text or keyboard actions in batches. Avoid blind batches across screen changes.
- Native scroll may optionally use an explicit gesture fallback, never if the target is inactive or protected.
- Text/keyboard still require manual approval. Whole-screen capture retains system consent.

## 0.2.3 alpha: local visual feedback
- `observe` captures the current approved app window without clicking or relaunching it; `afterScreenshot:true` and local screenshot consent are mandatory.
- `visual_batch` accepts 1–6 pointer steps, each with `verifyRegion:{left,top,right,bottom,minChanged}` in normalized app-window coordinates. Default minChanged is 0.12. Before each step, sample a 24×24 grid of RGB pixels; after dispatch, compare up to three samples. Stop immediately on failed capture, inadequate region change, revoked authorization or changed target. Report dispatched and visually verified counts separately; no automatic re-execution. Only a final app-window screenshot is returned, intermediate samples remain local and ephemeral.
- A changed region is a signal, not recognition of a specific game block or semantic proof of success. Animated regions can cause false positives. Select precise static areas, avoid timers and effects; inspect final screenshot. No autonomous AI game solver or continuous screen streaming. Requires API 34+, selected app, approved screenshot sharing and relay v6. Manual approval remains required for text/keyboard, and system consent for standalone whole-screen capture.

## 0.2.4 alpha: time-sensitive verified plans
- Up to 30 same-app steps per visual_batch, with a 90-second command deadline. Ordinary unverified batches retain the six-step limit. Older companions reject extended visual plans.
- Drag duration is 400–1800 ms; invalid durations report a distinct validation error. Plan moves before dispatch; every move still reauthorizes immediately before acting, requires a valid app window and passes the existing local visual check. Only the redundant pre-baseline authorization round trip is removed.
- Report elapsed batch time and successful step times. No automatic retry of input after a failed visual check: inspect the final screenshot and plan recovery. Visual pixel change is not proof of semantic success. Long plans may exceed the deadline and stop early.

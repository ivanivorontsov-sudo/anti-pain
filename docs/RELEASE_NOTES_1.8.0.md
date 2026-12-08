# Anti-Pain 1.8.0

## Virtual workspace interface

- Reworked the virtual-container home screen into a searchable app-icon grid.
- Added a compact Space selector for switching, creating, and deleting virtual profiles.
- Added a floating + action to import installed apps into the active profile.
- Added long-press app actions and retained per-profile home-screen shortcuts.

## Compatibility note

This release changes the container interface, not the underlying virtualization engine. App sign-in, notifications, and background execution still depend on Android 16, device firmware, and the selected app. CI success does not replace testing on a Realme 15 5G.

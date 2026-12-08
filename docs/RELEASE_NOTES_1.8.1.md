# Anti-Pain 1.8.1

## Virtual ContentProvider startup

- Resolve the Android `ActivityThread.installProvider` method by its compatible parameter signature instead of selecting the first overload by name.
- Log the virtual provider list, authority, process matching and installation failures rather than silently swallowing provider errors.
- Use direct `ContentProvider.attachInfo` only when the framework reflection bridge itself is unavailable; do not retry after a provider has already thrown from its own startup.
- This targets the Firebase initialization failure reported by Suno on Android 16.

## Compatibility note

The attached Realme 15 5G log showed Suno crashing in `SunoApp.onCreate()` because the default Firebase app had not been initialized. Network access succeeded immediately before the crash. This build addresses the provider-install path, but Suno launch, Google sign-in and audio playback still require validation on the device. CI success is not a substitute for that test.

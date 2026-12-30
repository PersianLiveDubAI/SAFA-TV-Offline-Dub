# SAFA TV 0.8.104 — live translation, offline startup and Gemini diagnostics

## Online dubbing
- Switched the Live WebSocket session to the dedicated `gemini-4-live-translate` speech-to-speech translation model.
- Set the output language explicitly to Persian (`fa`) and disabled echoing already-Persian input.
- Removed conversational VAD/turn settings from the continuous translation session; input remains 16 kHz mono PCM in documented 100 ms frames.
- Reduced the stale-audio buffers and flushes queued output immediately when the server reports an interruption.

## Offline dubbing
- Fixed a startup race: the offline toggle waits for the asynchronous scan of already-installed local models instead of switching itself off prematurely.
- Added an explicit ML Kit source-language model preflight.
- The second Persian voice is now optional on memory-constrained phones. When enough RAM is available and the alternate voice plus speaker-diarization models are installed, both TTS engines run together; otherwise the selected local voice still works instead of aborting the whole session.
- Pyannote/ERes2Net diarization is initialized once per session, not reconstructed for every audio phrase, and is skipped when free RAM is too low.
- Reduced the offline audio queues, VAD silence hold, and incomplete-sentence flush timeout to limit delayed dubbing.

## Gemini cloud assist in local mode
- Clarified in the UI that Gemini is an optional internet-based helper, not an offline model.
- The test now checks API-key access, text translation, and TTS separately so the failed stage is visible.
- Removed the unsupported `temperature` field from the Gemini 3.8 Flash text request and set low thinking effort for faster translation.
- 403 messages now point users to Gemini API key restrictions and AI Studio account verification. Code cannot override a Google-side project/account restriction.

## Validation limits
- ZIP structure and CRC are validated after packaging.
- Android APK build and device runtime tests were not possible in this container (no Gradle executable or Android SDK). A GitHub Actions/Android Studio build and on-device playback test are still required.
- Gemini 403 cannot be proven fixed without testing the user's own key/project. The app now reports whether key access, text translation, or TTS is the failing stage.

# ytlink-demo-app

A minimal Android demo app for [`ytlink-android`](https://github.com/manhduonghn/ytlink-android) — a library that resolves YouTube links **without a self-hosted intermediary server**.

It demonstrates:
- resolving a YouTube URL / ID
- local `n`/`sig` JS solving (yt-dlp/ejs in hidden WebView)
- local BotGuard PO token minting when needed (hidden WebView)
- listing extracted streams and playing a selected (progressive/muxed) stream via ExoPlayer

## Build

Open in Android Studio (Giraffe+), let it sync, then run on a device/emulator with network access.

Or from CLI (with Android SDK installed):

```bash
./gradlew :app:assembleDebug
```

## How to use

1. Paste a YouTube URL or video ID.
2. Tap **Resolve**.
3. Pick a stream (muxed/progressive is easiest) and tap **Play selected**.

The library module is vendored in `ytlink-android/` (same code as the standalone repo) so this demo builds out of the box.

## Notes

- No self-hosted server. The device talks directly to YouTube/Google endpoints.
- Some videos (age/login/DRM) may not be playable anonymously. SABR-only responses are not handled in this minimal build.
- See the library README for details/limitations.

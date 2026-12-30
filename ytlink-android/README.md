# ytlink-android

A small **Android (Kotlin) library** to resolve YouTube links and extract playable stream URLs for 3rd-party YouTube apps, **without a self-hosted intermediary server**.

It talks directly to YouTube/Google endpoints and does the 2026-required work locally on-device:

- **`sig` decipher** and **`n` throttling** solving via the `yt-dlp/ejs` solver bundle (Unlicense) executed in a hidden Android `WebView`.
- **PO token minting (BotGuard, WEB)** locally via a hidden Android `WebView` (no `bgutil` HTTP server, no remote token provider). Content-bound (`videoId`) tokens for `MWEB`/`WEB` GVS.
- **Client ladder fallback** (no-POT first): `VISIONOS` → `WEB_EMBEDDED_PLAYER` → `TVHTML5` (5.x downgraded) → `MWEB` → `WEB`.

> Legal/ToS note: extracting YouTube streams may violate YouTube Terms of Service. Use responsibly and follow applicable laws and platform policies. This project is not affiliated with Google/YouTube.

## Why Android/WebView (the "easiest to add to an Android app" choice)

- No native V8/Deno binary to ship, no NDK toolchain, no Rust/Go cross-compile.
- Uses the system `WebView` (Chromium) that is already on Android to run the JS solver and BotGuard.
- Pure Kotlin + OkHttp + coroutines; drop-in as a Gradle module / AAR.

## Install (Gradle module)

Copy the `ytlink-android/` folder into your project and include it:

```kotlin
// settings.gradle.kts
include(":ytlink-android")
```

```kotlin
// app/build.gradle.kts
dependencies {
    implementation(project(":ytlink-android"))
}
```

Requirements: `minSdk 21`, `compileSdk 34`, Java 17, AndroidX, INTERNET permission (declared by the library).

## Usage

```kotlin
import io.ytlink.core.YtLink
import io.ytlink.core.YtLinkOptions

class PlayerActivity : AppCompatActivity() {
    private lateinit var yt: YtLink

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        yt = YtLink(applicationContext) // uses safe defaults

        lifecycleScope.launch {
            val info = yt.video("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
            // pick a progressive (muxed) stream
            val progressive = info.streams
                .filter { it.isMuxed && it.url.isNotBlank() }
                .maxByOrNull { (it.height ?: 0) }

            // or pick separate audio/video for DASH-style playback
            val bestVideo = info.streams.filter { it.isVideoOnly }.maxByOrNull { it.height ?: 0 }
            val bestAudio = info.streams.filter { it.isAudioOnly }.maxByOrNull { it.bitrate ?: 0 }

            // feed progressive?.url (or the DASH urls) to ExoPlayer / MediaPlayer
            Log.d("ytlink", "title=${info.title} client=${info.clientUsed} pot=${info.usedPoToken}")
        }
    }

    override fun onDestroy() {
        yt.release() // destroys hidden WebViews
        super.onDestroy()
    }
}
```

### Options

```kotlin
val yt = YtLink(
    context,
    YtLinkOptions(
        enablePoToken = true,            // mint PO token locally when needed (WEB/MWEB)
        decipherUrls = true,             // solve n/sig so URLs are ready to play
        timeoutMs = 20_000
        // clientLadder = listOf(...)    // override client order if you know what you need
    )
)
```

### API surface

- `YtLink.resolve(urlOrId): VideoRef`
- `YtLink.video(urlOrId): VideoInfo` (suspend) — resolves + extracts + deciphers
- `YtLink.videoById(videoId): VideoInfo` (suspend)
- `YtLink.release()`

`VideoInfo` contains `streams: List<Stream>` with `url, itag, mimeType, qualityLabel/height, audioQuality, isMuxed/isVideoOnly/isAudioOnly, codec, ...` plus metadata and which client/PO token was used.

## How it works (details)

1. **Resolve** URL/id (`youtu.be`, `/watch`, `/shorts`, `/embed`, `/live`).
2. **Fetch** `embed` page to get the real `base.js` URL and `signatureTimestamp` (sts).
3. **Call `/youtubei/v1/player`** directly for the selected client with a matching context (no server).
4. **Decipher**: the ejs solver bundle (`assets/yt.solver.core.min.js`, from `yt-dlp/ejs` 0.9.0) is run in a WebView to solve `n` and `sig` challenges; results are applied to stream URLs.
5. **PO token (when needed)**: `assets/po_token_minter.html` loads the BotGuard interpreter, runs the VM, calls `GenerateIT` to obtain an integrity token, then mints a content-bound PO token for the `videoId`. The token is cached (TTL ~integrity TTL).
6. **Fallback**: if a client fails (bot check / age / login / no formats), the next client in the ladder is tried.

## Important limitations (honest)

- **No SABR/UMP implementation (yet).** Some `WEB`/`MWEB` responses return `serverAbrStreamingUrl` only (SABR). This build throws `SABR-only response...` for that case and falls back to other clients. (SABR needs a protobuf/UMP reader; see NewPipeExtractor `feat/sabr`.)
- **BotGuard fragility.** Google changes BotGuard/attestation often (e.g. 2026-07 challenge bound to `ytcfg.EVENT_ID`). The minter uses the att/get + GenerateIT flow in a real WebView; if YouTube rolls out a stricter binding for your session, you may need to refresh the minter logic (homepage `ytAtN` + `ytcfg` injection, like MediaServiceCore `TvPoTokenWebView4` / BgUtils#44). The library isolates this in `PoTokenMinter`/`po_token_minter.html`.
- **Age/age-verify/login-restricted** videos may require logged-in cookies (not handled) and/or a different client; the ladder will report the playability error.
- **n/sig** depend on the current player JS; the ejs solver tracks yt-dlp's solver and is the most robust option, but catastrophic player changes can still break it until ejs updates.
- **DRM / paid** content is not supported.
- **WebView required.** Runs on the Android main thread for WebView calls; the public API is `suspend` and moves work off-main internally where possible.

## Project layout

```
ytlink-android/
  build.gradle.kts
  src/main/
    AndroidManifest.xml
    assets/
      yt.solver.core.min.js      # yt-dlp/ejs solver (Unlicense)
      po_token_minter.html       # BotGuard mint harness (runs in WebView)
    java/io/ytlink/core/
      YtLink.kt                  # public API
      Models.kt                  # data models / errors / options
      Clients.kt                 # InnerTube client definitions + request builder
      InnerTubeParser.kt         # /player response -> formats/metadata
      Cipher.kt                  # apply n/sig to URLs
      JsSolver.kt                # ejs solver bridge
      JsEvaluator.kt             # WebView JS evaluator
      PlayerJsFetcher.kt         # fetch/cache base.js, parse sts
      PoTokenMinter.kt           # hidden-WebView PO token mint + cache
      YouTubeUrlResolver.kt      # URL -> videoId
      Http.kt                    # OkHttp helpers
```

## References / credits

- [yt-dlp/yt-dlp](https://github.com/yt-dlp/yt-dlp) (Unlicense) and [yt-dlp/ejs](https://github.com/yt-dlp/ejs) (Unlicense) — solver contract/bundle.
- [LuanRT/BgUtils](https://github.com/LuanRT/BgUtils) (MIT) — BotGuard/PO token protocol reference.
- [yuliskov/MediaServiceCore](https://github.com/yuliskov/MediaServiceCore) (MIT) — client ladder / PoTokenGate / WebView POT reference.
- [TeamNewPipe/NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0) — extractor architecture reference (no GPL code copied).
- [iv-org/youtube-trusted-session-generator](https://github.com/iv-org/youtube-trusted-session-generator) concept; [rustypipe-botguard](https://codeberg.org/ThetaDev/rustypipe-botguard) (MIT).

## License

The code in this folder is provided as MIT-style sample implementation for your app; verify third-party asset licenses (yt-dlp/ejs is Unlicense) before distributing.

## Version 1.6.0
- Display each resolution label (1080p, 720p, 480p, 360p, 240p, 144p) in the format chooser.
- Rebuild the video player when entering landscape and show a dedicated full-screen landscape layout.
- Preserve the current playback position and play/pause state when switching between portrait and landscape.
- Correct the Compose layout branch structure for the full-screen player.
- Fix selecting a YouTube search result so the selected video's exact URL is inspected rather than a stale search-field value.
- Prefetch metadata and available formats for the first two search results while the results list is displayed; use cached data immediately when ready.
- Skip yt-dlp format availability probes during metadata extraction to reduce information-fetch latency.
- Keep the existing download and FFmpeg merge implementation unchanged.

# YT Download

Android video downloader powered by [yt-dlp](https://github.com/yt-dlp/yt-dlp) and FFmpeg.

## Version 1.5.0
- Search YouTube by video title or keywords directly from the home screen, or paste a YouTube URL.
- Select a search result to inspect its available resolutions and start downloading.
- Show available resolutions from 144p through 1080p, with up to three genuine format choices per resolution. Estimated sizes are marked with `~` when YouTube does not report an exact file size.
- Merge separate video and audio streams using FFmpeg when required.
- Keep paused and unfinished download tasks in the task list after an app/device restart; restored tasks can be resumed manually.
- Use concurrent fragment transfers where the source supports them, while retaining the existing two-task download limit.
- Browse audio and video files indexed on the device in My Files.
- Keep the selected audio track playing while navigating between the app's pages, with a clear active-track indicator.
- Rotate the video player between portrait and landscape and adjust playback brightness.
- Save completed videos to `Movies/YT Download`.

## Build
GitHub Actions builds an APK for `arm64-v8a`. A signed Release APK is produced by running the **Android CI** workflow manually, or by the one-time signed-release marker used for this version. The release workflow verifies the APK signature before uploading its artifact.

## Important notes
- A successful CI build confirms compilation only; real testing on an Android device is still required.
- Some formats may not report an exact file size. The app estimates size from the reported bitrate and duration when possible; otherwise it displays an unknown size without inventing a number.
- YouTube availability can vary because of account, age, region, platform, or anti-bot restrictions. Updating yt-dlp may help but cannot guarantee every video will work.
- Restored paused tasks require the user to press Resume. Download progress may restart from the last recoverable partial file if the source allows continuation.
- Audio playback is preserved while navigating inside the app. Continuous playback after the app is fully closed is not part of this version.

## Technology
- Kotlin + Jetpack Compose
- youtubedl-android 0.18.1
- yt-dlp + QuickJS runtime + FFmpeg

<!-- [signed-release] -->

## Version 1.7.0
- Inline audio playback from the My Files page.
- Ordered automatic playlist playback.
- Background playback service with lock-screen/notification media controls.
- Playback continues when the app is left or the screen is off.


## Version 1.8.0
- Rebuilt the video player with minimal auto-hiding controls, seek gestures, speed control, compact brightness adjustment, lock mode, and resume position.
- Search metadata is prefetched concurrently for visible results.
- Each resolution now exposes only its smallest available format.
- Audio playback notifications show track names and playback stops cleanly at the end of the queue.
- The downloader engine and format download execution path remain unchanged.


## Version 1.8.1
- Selecting a search result now waits for its existing background metadata prefetch instead of cancelling and repeating the same lookup.
- Cancelling a search also stops pending result-prefetch jobs.


## Version 1.9.0 — Expanded YouTube extraction

- Add direct InnerTube search as the first fast-search path, returning up to 20 visible video results.
- Add NewPipe Extractor v0.27.1 as a maintained fallback for YouTube search and video metadata extraction.
- Use NewPipe's YouTube stream extractor for background metadata refresh. Its internal player extraction handles YouTube's `youtubei/v1/player` flow and the player JavaScript deobfuscation pipeline.
- Include Rhino for the JavaScript player runtime and the required Java NIO core-library desugaring for Android versions below API 33.
- Cache descriptive video metadata briefly. Do not cache or hand off expiring media URLs.
- Keep yt-dlp as the only component that resolves and executes downloads. The existing quality-choice implementation and download execution code are intentionally unchanged.
- Retain the existing two-download concurrency limit and yt-dlp's four concurrent fragments where the source supports them.

## Extraction architecture

1. Direct InnerTube search provides the first result set.
2. NewPipe's `YoutubeSearchExtractor` is the second search path.
3. Existing yt-dlp search remains the final compatibility fallback.
4. On a selected video, NewPipe's `YoutubeStreamExtractor` refreshes descriptive metadata in the background. The JavaScript extractor/player manager and Rhino are used internally by NewPipe.
5. yt-dlp independently re-resolves the source URL and formats when a download begins or resumes. NewPipe stream URLs are never reused as download URLs.

## Third-party licensing

NewPipe Extractor v0.27.1 is distributed under **GPL-3.0-or-later**. Review the license obligations for the complete application before distributing APKs; merely adding a third-party notice does not replace those obligations. See the [NewPipe Extractor source and license](https://github.com/TeamNewPipe/NewPipeExtractor).

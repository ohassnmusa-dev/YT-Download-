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

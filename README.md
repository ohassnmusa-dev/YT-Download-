# YT Download

Android video downloader powered by [yt-dlp](https://github.com/yt-dlp/yt-dlp) and FFmpeg.

## Current features
- Inspect supported YouTube video links and show available resolutions: 144p, 240p, 360p, 480p, 720p and 1080p.
- Select the smallest reported-size original format at each available resolution. No video re-encoding is requested.
- Merge separate video and audio streams when required by the selected format.
- Show download progress and allow cancellation.
- View, share and delete files downloaded by the app.
- Update the bundled yt-dlp engine from Settings.
- Dark interface with emerald accents and Arabic UI.

## Build
GitHub Actions builds Debug APKs for `arm64-v8a` and `armeabi-v7a`. Open the latest successful run under Actions and download the `YT-Download-debug` artifact ZIP. Most recent Samsung phones use arm64-v8a.

## Download location
Files are stored in the app-specific external downloads directory:
`Android/data/com.ohassnmusa.ytdownload/files/Download/YT Download`
Use the in-app Share action to export a downloaded file to another app or location.

## Important limitations
- This is an early functional build. A successful CI build confirms compilation only; real device testing is still required.
- The size comparison depends on yt-dlp reporting `filesize` or `filesize_approx`. Formats without a reported size are omitted, and the final merged size can differ from the estimate.
- Some YouTube videos may fail because of platform changes, account restrictions, age/region restrictions, or anti-bot requirements. Updating yt-dlp may help but cannot guarantee every video will work.
- The current app handles one active download at a time. Pause/resume, persistent background downloads and notifications are not implemented yet.
- Respect copyright and the platform's terms when downloading content.

## Technology
- Kotlin + Jetpack Compose
- youtubedl-android 0.18.1
- yt-dlp + QuickJS runtime + FFmpeg

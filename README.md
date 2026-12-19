# YT Download

Native Android YouTube search, extraction and download application. The current development branch uses NewPipe Extractor as the only YouTube stream extractor and downloader resolver; yt-dlp is not part of the application.

## Version 2.0.0 — NewPipe-native engine

- Direct InnerTube search remains the first search path; NewPipe Extractor is the fallback.
- NewPipe Extractor v0.27.1 supplies video metadata and current stream identifiers.
- Media URLs are resolved again when a download starts; expiring stream URLs are not stored in task history.
- Progressive muxed streams are downloaded directly.
- Separate MP4 video and M4A/AAC audio streams are downloaded independently and muxed with Android MediaExtractor/MediaMuxer.
- Audio-only downloads use the selected NewPipe audio stream.
- Range requests support resuming partial HTTP downloads when the server accepts byte ranges.
- Existing download task history, pause/resume controls, file publishing and the current quality-picker layout are retained.
- The quality picker keeps the 1080p, 720p, 480p, 360p, 240p and 144p groups, with up to three size-ranked options per resolution.

## Build

GitHub Actions builds an APK for `arm64-v8a`. A successful CI build confirms compilation only; actual downloads, pause/resume, and audio/video synchronization must also be tested on an Android device.

## Format and compatibility notes

- NewPipe Extractor exposes stream metadata and URLs; it is not itself a complete download manager. This app implements HTTP transfer and MP4 muxing separately.
- Separate-stream muxing is currently limited to MP4/M4V video with M4A/MP4 audio. Unsupported container combinations fail clearly rather than producing a silent or invalid output.
- Resume depends on the source server honoring HTTP Range requests. A source that rejects ranges may require the affected partial transfer to restart.
- Some videos may be unavailable due to age, region, account, or YouTube anti-automation restrictions.
- Estimated file sizes are derived from stream bitrate and video duration when exact sizes are unavailable.

## Technology

- Kotlin + Jetpack Compose
- NewPipe Extractor v0.27.1
- Rhino 1.8.1 (used by NewPipe's YouTube player extraction)
- Android MediaExtractor / MediaMuxer
- Java NIO core-library desugaring

## Third-party licensing

NewPipe Extractor v0.27.1 is licensed under **GPL-3.0-or-later**. Review the license obligations for the complete application before distributing APKs. See the [NewPipe Extractor source and license](https://github.com/TeamNewPipe/NewPipeExtractor).

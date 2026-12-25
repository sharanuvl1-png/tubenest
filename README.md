# TubeNest 🪺

A personal YouTube downloader for Android: single videos, Shorts, batches of links, whole playlists or channels, and audio-only MP3/M4A.

It runs [yt-dlp](https://github.com/yt-dlp/yt-dlp) and ffmpeg **on the phone** (via [youtubedl-android](https://github.com/yausername/youtubedl-android)), so downloads use your own internet connection. No server, no account.

## Install
1. Open the latest [release](../../releases/latest) on your phone and download `TubeNest-buildN.apk`.
2. Open it and allow "Install unknown apps" for your browser when asked.
3. In the YouTube app tap **Share → TubeNest** on any video or Short.

Files are saved to `Movies/TubeNest` (video) and `Music/TubeNest` (audio), so they show in your gallery and music apps.

## Features
- **Single**: paste or share a link, see title/thumbnail, pick quality (Best, 4K…360p; only real options are enabled).
- **Batch**: paste any messy text; every YouTube link in it is found and queued.
- **Playlist**: playlists, channels and `@channel/shorts` (every Short of a channel).
- **Search**: search YouTube inside the app, with topic shelves (Presenting, Leadership, Coaching, Speak clearly, Big talks), length filters and Newest. Tap a result to preview it, tap ⬇ to save it.
- **Key takeaways**: for any result or saved video, TubeNest reads the talk's own captions and chapters and picks out the key lines, one thing to try at work and the big ideas (no AI, nothing made up). "Deeper summary in Claude" copies the transcript and opens Claude. "Practise it" opens Speak Up in Rise.
- **Audio only**: MP3 or M4A with cover art.
- Subtitles (English/Hindi) built into the video, SponsorBlock skipping.
- Background downloads with a notification, 2 at a time.
- Library with search, filters (Videos / Shorts / Audio), play, share, delete.
- Engine auto-updates daily (YouTube changes often); manual "Update engine" in Settings.

## Code
- `app/src/main/assets/web/index.html`: the whole UI (opens in a desktop browser in demo mode).
- `app/src/main/java/.../Engine.kt`: queue, yt-dlp options, progress.
- `Saver.kt`: puts files in the phone's media folders. `DownloadService.kt`: keeps downloads alive in the background.
- Builds in GitHub Actions (`.github/workflows/android.yml`) and publishes the APK as a release.

Personal use only. YouTube Premium covers offline viewing inside the YouTube app; downloading files is against YouTube's Terms of Service.

# Kotatsu Reader

Kotatsu Reader is a free, open-source Android manga reader fork of Kotatsu-Redo, adapted for E-Ink tablets. It exists to make long-form webtoon scrolling less disruptive on slow-refreshing screens while keeping the upstream reader and library features.

For the original project's documentation and credits, see the [Kotatsu-Redo README](https://github.com/Kotatsu-Redo/Kotatsu-Redo/blob/devel/README.md).

## Reading and library
- Browse and search online manga sources, or read downloaded chapters and local CBZ/ZIP archives offline.
- Read in standard, right-to-left, vertical and webtoon modes, with adjustable zoom, gaps, cropping, gestures and an E-Ink mode.
- Organize favorites, categories, history and bookmarks; check for new chapters and download them.
- Sync favorites and history, back up your library, and use supported tracking services such as AniList and MyAnimeList.
- Use the app on Android 6.0 and newer, on phones and tablets.

## E-Ink changes in this fork

The optional **Refresh after webtoon scrolling** setting refreshes once scrolling settles, including when stopping within a long page. In webtoon mode, it replaces page-change flashes with a refresh after scrolling.

The fork tries a one-shot Musnap Aura C panel update when available and falls back to a brief screen flash otherwise. Existing E-Ink flash settings remain available.

## Building

The project uses the Android SDK and the Gradle wrapper. To assemble a debug APK, run `./gradlew :app:assembleDebug`.

This checkout currently lacks the historical Room schema snapshots for HiddenImagesDatabase versions 1-6, so a clean build can fail during KSP. A build made without those auto-migrations cannot migrate databases from those older versions.

## Credits and license

This fork builds on Kotatsu-Redo and its contributors' work. See the original README linked above for upstream credits, and the repository's license file for the applicable terms.

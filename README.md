# Catalogue-
A App With Player, Stream Providers And Catalogue Providers To Stream Movies For Free


## Catalogue and providers

- **TMDB / Cinemeta is the catalogue layer** (home shelves, search, details, seasons, cast, trailers).
- **Streaming providers come from our manifest:** `https://cdn.jsdelivr.net/gh/gtastand937-cmyk/vega-providers@main/manifest.json`. On first launch every working provider is downloaded once and cached in IndexedDB (progress shows in Settings > Providers). Each provider has its own on/off switch.
- Playback races all enabled providers and starts with the first working stream. The in-player provider list only shows providers that resolved a playable stream, and quality, audio/dub and subtitles are switched within the selected provider. Downloads use the same providers.

## Build and runtime verification

Build with the included GitHub Actions workflow or Android Studio, then test catalogue browsing, search, details, playback, downloads and Live TV on a device.

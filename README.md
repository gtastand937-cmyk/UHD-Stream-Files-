# Catalogue-
A App With Player, Stream Providers And Catalogue Providers To Stream Movies For Free


## Catalogue and providers

- **TMDB / Cinemeta is the catalogue layer** (home shelves, search, details, seasons, cast, trailers).
- **No streaming providers are installed.** The Vega manifest runtime, Castle TV, MovieBox Web and all other earlier providers were removed. The native provider bridge (`ProviderHub`) and the player, quality dialog, downloads and Live TV (M3U) are unchanged, so new providers can be added later.

## Build and runtime verification

Build with the included GitHub Actions workflow or Android Studio, then test catalogue browsing, search, details and Live TV on a device.

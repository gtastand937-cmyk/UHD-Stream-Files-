# Catalogue-
A App With Player, Stream Providers And Catalogue Providers To Stream Movies For Free


## Provider integration

- **TMDB/Cinemeta remains the catalogue layer**; provider integrations search for a matching title after the user opens its details.
- Added **Castle TV** using the existing Castle search, detail and play-info integration.
- Added **MovieBox Web** as a second independent provider using the supplied `movieBoxWeb` source as the implementation reference.
- MovieBox Web searches by title, checks year and movie/series type, resolves detail metadata and available audio/dub variants, and adapts non-VIP stream and caption results to UHD Stream's existing player format.
- Both providers use the existing native provider bridge and shared Media3/ExoPlayer player. Castle retains first provider priority; MovieBox Web is next.
- MovieBox Web requests use the source's public anonymous web/API request pattern. VIP-locked sources are excluded; no account/session bypass is implemented.

## Build and runtime verification

JavaScript syntax checks passed for the updated `index.html`. A Gradle/Android build and live MovieBox endpoint test were not run in this environment. Open the project in Android Studio, build it, then test a movie and a series on-device. The provider depends on the third-party MovieBox website/API remaining available and compatible.

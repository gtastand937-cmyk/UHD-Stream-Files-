# Catalogue-
A App With Player, Stream Providers And Catalogue Providers To Stream Movies For Free


## Provider integration

- MovieBox Internal and MovieBox API remain available through the existing UHD Stream provider clients. MovieBox Internal now falls back to AnyFilm's direct signed-search client when its current search returns no match; playback continues through the existing UHD Stream stream resolver.
- Added **Castle TV** using the Castle search, detail and play-info endpoints from the supplied AnyFilm project.
- Castle search results are adapted to UHD Stream's existing provider result shape; playback results are adapted to the existing stream/subtitle shape.
- Castle TV can be enabled or disabled in Settings → Sources.
- Preview-playlist expansion/reconstruction code from the reference project was intentionally not ported.

The project ZIP was modified from the supplied UHD Stream source. A Gradle/Android build was not run in this environment, so open it in Android Studio and build before installing.

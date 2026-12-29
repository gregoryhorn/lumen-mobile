# Build Lumen from source

Lumen Mobile and Lumen TV use the same Android project. Use JDK 17 and Android SDK API 36. Download `LUMEN-TV-Motion-Update.zip` from the [TV UI framework motion release](https://github.com/gregoryhorn/android-tv-ui-framework/releases/tag/v0.1.0-motion.1), extract it, and point `TVUI_MAVEN_REPO` at its `maven` directory.

```sh
export ANDROID_HOME="$HOME/Android/Sdk"
export TVUI_MAVEN_REPO=/absolute/path/to/maven
./gradlew :app:assembleMobile :app:testMobileUnitTest   # Android phones
./gradlew :app:assembleDebug :app:testDebugUnitTest    # Android TV
```

The APKs are under `app/build/outputs/apk/mobile/` and `app/build/outputs/apk/debug/`. They are development builds for sideloading. Install only on the intended device; an existing install signed with another key cannot be updated in place. For local development no catalogue, TV subscription or Trakt key is required to build or run the tests. Use your own authorized provider to browse and play.

A plain build does not include the optional catalogue asset. To use a catalogue you already have permission to use, point `-PpublicCatalogue=/absolute/path/to/staging` at a directory containing only `public-catalogue.lumen`. Cached content retains its original license and applicable terms. Do not commit APKs, signing keys, cache exports, or account information.

For releases, use `vMAJOR.MINOR.PATCH` tags and keep Android `versionName` aligned. Increase `versionCode` for each distributed update to an app ID. Update [the changelog](../CHANGELOG.md) and record the build source commit in the release notes. GitHub Issues: [Mobile](https://github.com/gregoryhorn/lumen-mobile/issues) · [TV](https://github.com/gregoryhorn/lumen-tv/issues).

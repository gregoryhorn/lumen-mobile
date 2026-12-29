# Contributing to Lumen

Lumen has two public repositories: [Lumen Mobile](https://github.com/gregoryhorn/lumen-mobile) for Android phones and [Lumen TV](https://github.com/gregoryhorn/lumen-tv) for Android TV. Use the repository for the device affected. If a bug affects both, open one issue and name both devices. The apps share playback, provider, and catalogue code.

## Report a problem

Include the app version or commit, Android version and device model, the steps to reproduce, and what you expected to happen. Say whether you used a touchscreen or a TV remote. Attach a screenshot or log only after removing account names, portal addresses, tokens, and viewing history. Never post account details, playable URLs, or a personal catalogue export. Report suspected vulnerabilities through GitHub's private vulnerability report if enabled; otherwise contact the maintainer privately before posting details.

## Submit a change

1. Fork the relevant repo and create a branch from `main`. Keep the pull request focused and describe the user-visible change.
2. Use JDK 17 or newer, Android SDK 36, and the Maven directory from the [Lumen TV UI Framework motion preview](https://github.com/gregoryhorn/android-tv-ui-framework/releases/tag/v0.1.0-motion.1). Set `TVUI_MAVEN_REPO` to the extracted `maven` directory.
3. For Mobile, run `./gradlew :app:assembleMobile :app:testMobileUnitTest`. For TV, run `./gradlew :app:assembleDebug :app:testDebugUnitTest`. If you touch shared code, run both. Use the local fixture or an account you are authorized to test with; do not add its details to the pull request.
4. For UI or playback changes, try the relevant flow on an Android device or emulator and say which device and states you checked. Update the docs if behavior changed. Open a pull request with the test results and any limits.

## Code, catalogue and artwork

Contribute only work you can share under the [PolyForm Noncommercial License 1.0.0](LICENSE.md). By submitting an original contribution for inclusion, you offer it under that license. Preserve required notices. Identify third-party code or media and its license in the pull request. Use synthetic samples in tests. Do not add generated APKs, private catalogue exports, or large media files to Git.

Any content in Lumen’s caches retains its original license and any other applicable terms. Lumen’s software license does not grant additional rights to that content.

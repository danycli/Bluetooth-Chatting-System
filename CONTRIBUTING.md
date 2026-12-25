# Contributing

Thank you for helping. Small fixes are as welcome as big ones.

## Most useful right now

- **Testing on different phones.** Bluetooth behaves differently on every brand. Tell us the two phone models, their Android versions, and what happened.
- **Reviewing the protocol** in `mesh/`, above all the encryption.
- **Translations and accessibility.**

## Setting up

1. Open the project in Android Studio, or use JDK 17 and the Android SDK.
2. Run the unit tests. No phone is needed: `./gradlew testDebugUnitTest`
3. Try your change in **Practice mode** (under **You**). Changes to `ble/` need two real phones.

`./gradlew connectedDebugAndroidTest` also tests on a connected phone, but removes the app **and its chats** afterwards.

## Pull requests

- Keep one topic per pull request, and say how you tested it.
- Add a test when you fix a bug in `mesh/`, `media/` or `data/`.
- Keep `mesh/` free of Android code, so that it stays testable.
- Say so clearly if a change breaks compatibility between versions.

## Security problems

Please don't post details of a serious weakness in a public issue. Open one that only asks for a private contact.

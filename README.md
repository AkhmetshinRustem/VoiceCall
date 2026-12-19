# VoiceCall

[English](README.md) · [Русский](README.ru.md)

VoiceCall lets you call a saved contact by speaking their name. It is for people who want to start a call from the home screen without typing or browsing their contacts.

- Say a name, surname or saved nickname. VoiceCall looks for similar spellings and pronunciations, including run-together names and transliterations. It reads up to three matching contacts at a time. Say “next” for more results when offered.
- Confirm before the call starts, or say “stop” when the app is listening. Once confirmed, VoiceCall starts the call directly through Android.
- Speech recognition runs on the device with the included English and Russian Vosk models. Prompts use the default Android speech engine and an installed offline voice. VoiceCall uses the primary Android system language when it is English or Russian. For other primary languages, it shows a message and exits before recording.

## Download and install

**Requirements** — Android 12 or later, a device that can place calls, and an offline voice for the language in use. One APK supports ARM64, ARMv7, x86 and x86-64.

1. Open [GitHub Releases](../../releases) and download the universal APK from the latest stable release under **Assets**. Use the release APK for regular installation.
2. Open the APK and follow Android’s prompts. Android may ask you to allow app installs from your browser or file manager.
3. Launch VoiceCall from the home screen and grant microphone, contacts and phone permissions. Say a contact’s name when prompted.

## Build from source

Install JDK 17, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` or open the project in Android Studio. The first build downloads pinned dependencies and verifies their checksums.

```sh
sh ./gradlew :app:assembleRelease :app:lintRelease
```

On Windows, use `gradlew.bat` with the same tasks. The APK is written to `app/build/outputs/apk/release/`. A clean checkout produces an unsigned release APK. Sign it before installing, or use `:app:assembleDebug` for local testing.

## License

VoiceCall’s application code is licensed under [GPL-3.0-only](LICENSE). See [third-party licenses and sources](app/src/main/assets/licenses/THIRD_PARTY.md) for the included libraries and models.

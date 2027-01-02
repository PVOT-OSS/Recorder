<!--
SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
SPDX-License-Identifier: Apache-2.0
-->

# Recorder

Recorder is an open source audio recorder for Android that turns meetings, lectures and ideas into
text you can search, all on your phone.

<a href="https://play.google.com/store/apps/details?id=org.prauga.recorder"><img src="https://play.google.com/intl/en_us/badges/images/generic/en_badge_web_generic.png" alt="Get it on Google Play" height="80"></a>
<a href="https://github.com/PVOT-OSS/Recorder/releases"><img src="https://user-images.githubusercontent.com/69304392/148696068-0cfea65d-b18f-4685-82b5-329a330b1c0d.png" alt="Get it on GitHub" height="80"></a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/PVOT-OSS/Recorder"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/b1c8ac6f2ab08497189721a788a5763e28ff64cd/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="80"></a>

<p>
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Recordings" width="230">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="Playing a recording along with its transcript" width="230">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" alt="Searching the words in every recording" width="230">
</p>

## Features

- Standard, high quality or lossless audio, from the phone, a headset or a USB microphone
- Live transcript in English, German, French, Spanish, Hindi, Chinese, Japanese and more, offline
- Speaker labels, and labels for music, applause and laughter
- Search every word across all your recordings
- Playback from 0.5× to 3× with skip silence, and a transcript that follows along
- Trim, cut, or turn a moment into a video clip with captions
- Share text as SRT or WebVTT subtitles

Requires Android 12 or newer.

## Privacy

Nothing is uploaded. The internet is used only to download the speech models you choose. See the
[privacy policy](PrivacyPolicy.md).

## Build

```sh
git clone https://github.com/PVOT-OSS/Recorder
cd Recorder
./gradlew assembleDebug
```

You need JDK 21 and the Android SDK.

## Chat

You can chat with the community on [Discord](https://discord.gg/mkYWaJhV6U).

## Reporting bugs

Open an [issue](https://github.com/PVOT-OSS/Recorder/issues) with:

- Steps to reproduce it
- What you did, and what happened
- Recorder version
- Device / OS information

Leave out anything private.

## Contributing

Contributions welcome! Please see the [contributing guide](https://pvot-oss.github.io/contribute/guide/), and
sign off your commits (`git commit -s`).

## Credits

Forked from the [LineageOS Recorder](https://github.com/LineageOS/android_packages_apps_Recorder).

## Contact

Recorder is developed and maintained by [Saalim Quadri](https://github.com/danascape).

## License

Apache-2.0, see [LICENSES](LICENSES).

Google Play and the Google Play logo are trademarks of Google LLC.

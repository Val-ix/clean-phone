# Clean phone

A simple Android app that frees up space and memory, and stops the apps you choose from running in the background.

> **New:** Clean phone is brand new and still being tested, so expect a few rough edges. Bug reports, ideas and feedback are very welcome: please [open an issue](../../issues).

No ads, no fake "boost" animations and no tracking: nothing about your phone or your apps leaves it. The only time the app goes online is to ask GitHub for the newest release: when you tap **Check for updates** on the About page, and once a week for a "new version" notification (switch it off on the About page).

## What it does

- **Clean**: one tap clears every app's cache, closes background apps, and stops and blocks the apps you've ticked. Shows how much storage and memory it freed.
- **Choose apps to block**: tick the apps that drain your battery. The list starts empty, and apps that run in the background a lot are suggested from your phone's own usage.
- **App check**: finds apps you haven't used in 60 days, big apps you don't use, and apps that run in the background far more than you open them. Tick several and remove them in one go.
- **Preinstalled apps**: remove bloat that came with the phone (for your user only, so it can be restored at any time). Core system apps, keyboards and your default phone, texts and home screen apps are never listed.
- **Shortcuts** (off until you switch them on): a Clean button in Quick Settings, a home-screen widget and a weekly reminder.
- **Warnings** before removing banking, password or messaging apps, as removing them can lose logins, codes or chats.

## How it cleans

Android doesn't let an ordinary app clear other apps' caches or close them, so Clean phone picks the best way your phone allows:

| Mode | Needs | Each clean |
|---|---|---|
| Shizuku | [Shizuku](https://shizuku.rikka.app/) running (Android 11+ pairs over Wi-Fi, no PC needed) | One tap, about 5 seconds |
| Rooted | Root + Shizuku | One tap, about 5 seconds |
| Guided | Nothing | Walks you through setting each ticked app to *Restricted* yourself, once per app |

There is deliberately no Accessibility-based auto mode (removed in 5.5): some banking apps refuse to run while a sideloaded app has an Accessibility service.

The full setup guide, with steps for Xiaomi, Samsung and older phones, is built into the app (**Guide** on the home screen) and is in [`app/src/main/assets/guide.html`](app/src/main/assets/guide.html).

## Install

1. Download the latest `Clean-phone-*.apk` from [Releases](../../releases) and open it on your phone.
2. Allow installing from your browser or file manager when asked.
3. Open Clean phone and follow the setup. Installing Shizuku first gives the one-tap clean.

Needs Android 8 or later.

## Build

```sh
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`.

The build is signed with the debug key unless you add your own. To use your own key, create `keystore.properties` next to `settings.gradle.kts`. Git ignores this file.

```properties
storeFile=/path/to/your.jks
alias=your-key-alias
password=your-password
```

## License

[MIT](LICENSE)

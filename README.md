# Échoppe

Échoppe is one store in place of three: [F-Droid](https://f-droid.org), [Aurora Store](https://gitlab.com/AuroraOSS/AuroraStore)
and [Obtainium](https://github.com/ImranR98/Obtainium). On the phone it is simply called *Store*. *Échoppe* is French for
a small shop, which is what the icon shows.

<img src="docs/screenshot.png" alt="Échoppe: the updates, an app and its sources" width="720">

## Features

- **F-Droid repositories**, as many as you like: F-Droid, IzzyOnDroid, microG and others with a tap, any other by its
  address or a `fdroidrepos://` link, also with a login or on a mirror.
- **Links**: releases on GitHub, GitLab, Codeberg and other Forgejo sites and SourceHut, web pages with APK files, and
  single APKs. Rules pick early versions, titles, files and pages where a project needs that.
- **Google Play**: free apps, without an account. Off until you turn it on.
- **One search** over all of them, and one page for each app that shows which sources have it, in which version, and
  whether they could update the one on the phone.
- **One list of updates**, looked for in the background, and installed by itself if you want that.
- **Installs through [Shizuku](https://shizuku.rikka.app)**. When it does not run, the store says so and offers Android's
  own dialog; it never changes over by itself.
- **Takes over** what Obtainium exported. It can export and import its own list as well.
- **Colours, corners and look** from [Escale](https://github.com/CommanderSouza/escale) when it is the launcher, else from
  the phone. Escale has a widget with the updates.

## How it is kept safe

- An index of a repository counts only when it is signed with the key you added, and never when it is older than the one
  that is here. Each file has to have the hash that the index says.
- Before anything is installed, the store looks into the APK: it has to be the right app, signed as its source announced
  and by the same developer as the app on the phone, and not older.
- An app stays with its source. The store never takes another one because it is newer; where it cannot tell where an app
  came from, it asks.
- Sites that hand out other people's apps are left out, as nobody can tell what was changed in them: APKMirror, APKPure,
  Aptoide, Uptodown and the like.
- The helper that Shizuku runs can install and uninstall and nothing else, and only the store can reach it.
- Passwords and the GitHub token are encrypted with a key of the phone's hardware. There are no trackers.

Left out: paid apps and those bought with an account, Play apps with extra data files or a shared library (Chrome is one),
APKMirror-style bundles (`.apks`, `.xapk`), and pages that need headers of their own.

## Google Play

The store asks Google the way Aurora does, with [gplayapi](https://gitlab.com/AuroraOSS/gplayapi), as a new and nameless
phone. That way was found by looking at how the Play Store works. Google does not offer it, may close it at any time, and
its terms do not foresee it. Google sees the phone's address and model, and which apps are asked for. No Google account is
involved, so none can be blocked.

## Build

```sh
mise exec -- gradle testDebugUnitTest assembleDebug
```

`gradle :app:recordRoborazziDebug` draws the screens into `app/src/test/screenshots`. `fish tools/release.fish` publishes the
version in `app/build.gradle.kts`, signed with the key in `~/.secrets/`.

## License

GPL-3.0-or-later. See [LICENSE](LICENSE).

## Credits

Thanks to these open source projects:

- [F-Droid](https://gitlab.com/fdroid/fdroidclient) (GPL-3.0): the format of the repositories, how their signature is
  checked, and the fingerprints of the known ones. One of its test files is used in the tests here.
- [Obtainium](https://github.com/ImranR98/Obtainium) (GPL-3.0): which addresses of each site to ask, and what its exports hold.
- [Aurora Store](https://gitlab.com/AuroraOSS/AuroraStore) and [gplayapi](https://gitlab.com/AuroraOSS/gplayapi) by Aurora OSS
  (GPL-3.0): everything about Google Play. The recorded answers in the tests are gplayapi's.
- [Shizuku](https://github.com/RikkaApps/Shizuku-API) by Rikka (MIT): the rights of adb without a computer.
- [OkHttp](https://github.com/square/okhttp) (Apache-2.0): the network.
- [jsoup](https://github.com/jhy/jsoup) (MIT): reading web pages.
- [Jetpack Compose and Material 3](https://developer.android.com/jetpack/androidx) (Apache-2.0): the interface.
- [Material Symbols](https://github.com/google/material-design-icons) (Apache-2.0): the icons.
- [Kotlin coroutines and serialization](https://github.com/Kotlin) (Apache-2.0): background work and JSON.

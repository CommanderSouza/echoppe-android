# Handoff: the store

For Claude Code on the laptop. Written on 2026-12-27 by Duet, Claude in the cloud, which made this app at Ricardo's request:
one store in place of F-Droid 2.0.3, Aurora Store 4.8.4 and Obtainium 1.7.6, as an app of its own that goes with Escale as
Courrier and Messages do, installing everything through Shizuku.

The project is **Echoppe** (`local.echoppe.android`, no accent anywhere in code), the label on the phone is **Store**.

## In which order to integrate

1. **This repository first.** `gradle testDebugUnitTest assembleDebug`, then read the tests and the pictures in
   `app/src/test/screenshots`.
2. **Make the release key** on the laptop and nowhere else, as for the other apps: `~/.secrets/echoppe-android.jks` with
   the alias `echoppe`, and its password in `~/.secrets/echoppe-android.pass`.
3. **Pin its certificate in Escale.** On the branch `duet/store` of escale, `CompanionApp.Store` has an empty certificate,
   which trusts nobody. Put the SHA-256 of the new certificate there, in lower case without colons
   (`keytool -list -v -keystore ~/.secrets/echoppe-android.jks`). Without it, the release builds of the two do not talk to
   each other; the colours and corners work all the same.
4. **Merge `duet/store` in escale** into its main, after its own checks. `docs/handoff-store.md` there says what changed.
5. **Try both on the phone** with the list below, debug builds first: a debug Escale knows a debug Store.
6. **Release** both when Ricardo says so. `tools/release.fish` is Coffret's with the names changed. It was not run here, and
   it wants the repositories on Disroot, GitHub and Codeberg and a Codeberg mirror cache.

## How it is built

| Where | What |
|---|---|
| `core/` | Everything that can be tested without Android: reading addresses, F-Droid's index, versions, releases, Obtainium's export, and which source an app follows (`Offers`) |
| `android/Store.kt` | The whole state, and everything that changes it. The screens only read `State` |
| `android/Repositories.kt`, `Catalogue.kt`, `SignedJar.kt` | F-Droid: fetching and checking an index, and keeping it in SQLite |
| `android/Links.kt` | Asking GitHub, GitLab, Forgejo, SourceHut, pages and files |
| `android/Play.kt` | Google Play through gplayapi |
| `android/Installer.kt`, `Helper.kt`, `ShizukuAccess.kt` | Fetching, checking and installing |
| `android/CheckJob.kt` | The look in the background, and the notification |
| `local/escale/` | The two files that every companion app has, copied unchanged from Escale |

## Choices

- **Its own Shizuku permission and helper.** Going through Escale's helper would have meant that Escale installs what
  another app hands it. This way each app has only what it needs, at the cost of one more question from Shizuku. The helper
  has two calls, install and remove, and Shizuku lets only the app that started it reach it.
- **The installer that Android remembers is the store** (`pm install-create -i`), so it and others can tell later.
- **Checks come before both ways of installing**: hash, package, signature and version. Android checks the signature again.
- **An app without a clear source gets no updates** until one is chosen. "Clear" is: chosen here, a link that names the
  package, or a repository that has the app with the very signature of the installed one. For apps that Play or Aurora
  installed only Play counts, and for those of Obtainium only a link.
- **A new link is trusted on first use.** Nothing says who signs an app on GitHub before it is here. From then on its
  signature may not change. GitHub announces a SHA-256 for newer files, which is checked.
- **A release whose name says nothing about its order** ("spring") shows as "may be newer". The store fetches it once, sees
  the version inside, and remembers. The background job leaves such apps to the user.
- **No Google account.** It would have opened bought apps, but nothing about it could be tried here, and an account can be
  blocked for it. Aurora itself fetches free apps without one now.
- **Always https**, also when an address says http. Certificates that the user installed count, as in Coffret.
- **English only**, as Coffret, Carnet and Tirelire.

## What the three can do that this cannot

- **F-Droid:** the archive of old versions, sharing apps with a phone nearby, categories and lists, Tor.
- **Aurora:** Google accounts and with them bought apps and betas, spoofing another phone, top lists and categories,
  reviews, privacy reports by Exodus, apps with extra data files (OBB) or a shared library such as Chrome.
- **Obtainium:** Jenkins, SourceForge, Telegram, itch.io and the stores of phone makers; sites that hand out other
  people's apps (APKMirror, APKPure, Aptoide, Uptodown and more, on purpose); apps that are only watched; `.apks` and
  `.xapk` files; headers for a single app; searching GitHub. An import lists what it left out, with the reason.

## Risks

- **Google Play can stop working at any time**, for a day or for good. gplayapi was made by watching the Play Store, and
  its own words are that it is for education and research. Google's terms do not foresee such use. When it breaks, look for a
  newer gplayapi first; `Play.kt` is the only file that knows it.
- **Automatic updates close an app that is open.** They are off by default.
- **An update of the store itself ends it.** That is why it comes last in "Update all".
- F-Droid's whole index is large; the first read takes a while, later ones only fetch what changed.

## Checked here

- `gradle testDebugUnitTest`: 97 tests. Signed, wrongly signed, weakly signed, changed and outdated indexes against a server
  on the same computer; Git sites and pages against made-up answers; Play against answers that Aurora's library recorded.
- All main screens as pictures, light and dark, square and round.
- On an emulator with Android 16: the store read a small signed repository, recognised an installed app by its signature,
  offered the right update and not a newer one signed by someone else, and installed it through Android's dialog. The
  release build, shrunk by R8 to 4 MB, starts and opens its pages.
- `Helper` as adb would run it (uid 2000), on the same emulator: install, an app in parts, update refused for another
  signature, uninstall. The store is remembered as the installer.
- Live: GitLab. The answer of GitHub for Escale's own releases was read from a saved copy.

## Not checked

- **Shizuku itself.** Its app was not on the emulator, so the permission and the start of the helper are untried. That code
  is Escale's, which works.
- **Google Play, f-droid.org, IzzyOnDroid and Codeberg**: the cloud computer may not reach them. So no app was ever fetched from
  Play, and the size of F-Droid's real index was not tried.
- The real export of Ricardo's Obtainium, and how many of its apps are left out.
- A day in the background: the job, its notification and automatic updates.
- Escale and the store together on one phone: live colours and corners, and the widget. Each side was tried by itself.

## Phone tests

1. Set Escale's roundness to 0, 12 and 24 with the store open behind it. Come back each time: corners and colours follow.
2. First start: turn on IzzyOnDroid and Google Play, import Obtainium's export (its settings, Export), and read what was
   left out. Compare the number of links.
3. Tap Shizuku on that page and allow the store. It is a second question besides Escale's.
4. The first look: how long F-Droid takes, and whether "Installed" names the right source for some apps you know. Apps
   that F-Droid installed should say so by themselves.
5. Install a small app from F-Droid. No dialog of Android may appear.
6. The same from a link, and one from Google Play that comes in parts (most do).
7. Update one app of each source, then "Update all".
8. Open an app that is on the phone from F-Droid and also on Play: Play has to say that it is signed by someone else.
9. Stop Shizuku. The store has to say so, and install only after you chose Android's dialog.
10. A bank app from Play: some refuse to start when Play did not install them. Aurora has the same trouble.
11. Paste `https://github.com/CommanderSouza/escale` into the search, and follow it.
12. Tap a `fdroidrepos://` link in a browser, and share a page from GitHub to the store.
13. Leave it for a day: the notification comes, and on mobile data nothing is fetched.
14. Turn on "Install them by itself", and look the next day.
15. In Escale, add the widget "App updates". A tap on an app opens it in the store.
16. Move on from the old stores only after some days: turn off their own background updates first, or two stores update the
   same app.

# Love Around for Android and Wear OS

Tap a circle on your phone, and someone you're thinking of gets a bare
"someone is thinking of you": no name, no message. When someone thinks of
you, the screen edges glow in your color and hearts float up. You never
learn who it was.

The Android twin of the iPhone app ([lovearound-me/ios](https://github.com/lovearound-me/ios)):
the same screens, the same server ([lovearound-me/server](https://github.com/lovearound-me/server),
`docs/schema.md`), the same texts (`shared/src/main/assets/i18n`, keyed by the
Russian, copied from the iPhone app's `i18n/`).

## The phone app (`app/`)

Kotlin and Jetpack Compose, one activity, package `me.lovearound.android`,
Android 8 and newer.

- **Sign in**: Google through Credential Manager (Google's account chooser
  over the app, its ID token traded for a Firebase session), email and a
  password in the app, and Apple through the site's sign-in page
  (lovearound.me/signin) in a browser tab: the page seals the session to a
  one-time key of the app and hands it back as `lovearound://signin?…`
  (`SiteSignIn.kt`). Firebase Auth is spoken over its REST API, as in the
  Mac and iPhone apps; only the refresh token is kept, in the app's own
  storage, left out of backups.
- **«Проверь почту»** (`ui/Verify.kt`): an account made here with an email and
  a password gets Firebase's email with a link (`accounts:sendOobCode`
  VERIFY_EMAIL, in the app's language) and this screen with «Позже»; «Аккаунт»
  says «Почта не подтверждена» until then. The server's 403
  `email_not_verified` (a check it will switch on later) brings the screen
  without «Позже»: the book, the socket and push wait for the link.
  `AppModel.APP_REQUIRES_VERIFY` (off) would do that for every unconfirmed
  email account at start and sign-in, without the server. «Я подтвердил(а)»
  (and coming back to the app) looks the account up and takes a fresh ID
  token, which then carries `email_verified`.
- **«Сердечки»**: «Кому-нибудь» (once an hour) and the close people in
  circles three to a row, «＋», «Вся книга». A tap sends. «Кому-нибудь» says
  «улетело» only once the server took it, and its hour (`AnyoneWait.kt`,
  shared with the widgets and quick settings) also follows the socket's
  `limits`: one sent from another device dims the circle here at once.
- **«Книга»**: «Рядом» in its order («Порядок»: drag by the handle), the
  others, search; a person's card; adding by a Love ID link.
- **«Устройства»**: the account's devices and their cards. A device that
  says what it is made of (device protocol v1, lovearound.me/docs/devices)
  gets a row per part (light, sound, vibration, motion, a switch, a screen,
  a button) with its settings, «Кто в списке» and «Проверить»
  (`DeviceParts.kt`, `DeviceModel.kt`, `ui/Parts.kt`). «Подключить
  устройство» (`ui/Connect.kt`): nearby over Bluetooth, by six digits, or a
  board of one's own with its token.
- **Setup over Bluetooth** (`BoardLink.kt`): Espressif's Wi-Fi provisioning
  library (BLE, Security 2) with the protocol's two endpoints. The board
  says what it is, joins Wi-Fi with a password that goes straight to it,
  and only then is made on the server and handed its token.
- **Bluetooth-only toys** (`ToyCenter.kt`): the phone bonds with the toy
  and talks to the server for it: its settings, its button, its battery.
  The link comes back by itself while the app's process lives; a heart that
  comes with the app closed wakes it (`Messaging`), and it connects and
  writes the heart in the seconds Android gives a message. Android 12 and
  newer ask for Bluetooth; older ones tie a Bluetooth search to the
  location permission, which the app never reads.
- **«Настройки»**: account, who can reach this phone (anyone, quiet hours),
  the glow's color, the notification's look, receiving here, pause.
- **Hearts in**: the server's WebSocket while the app is in front; Firebase
  Cloud Messaging data messages behind (`Messaging` in `Push.kt`), written
  into a notification by the app, new emoji each time.
- **Outside the app** (`widget/`, as the iPhone's widgets and Control
  Center buttons): home screen widgets «Один человек» (one big bubble, who
  is picked when it is placed) and «Близкие» (four in a row, «›» for the
  next four; pulled taller, the soty with «Кому-нибудь»), and two quick
  settings, «♥ <person>» (picked by a long press) and «Кому-нибудь». A tap
  sends with the app's own session; the app stays closed. They draw from
  `WidgetData` (shared/), a copy of the book the app keeps on the phone.

## The watch app (`wear/`)

See [wear/README.md](wear/README.md).

## Build and check

    python3 scripts/check-i18n.py                 # every tr("…") in every language
    ./gradlew testDebugUnitTest -Proborazzi.test.record=true
    ./gradlew lintDebug assembleRelease

The tests draw every demo screen of both apps on the JVM (Robolectric and
Roborazzi, no emulator) into `app/build/outputs/roborazzi/<lang>/` and
`wear/build/outputs/roborazzi/<lang>/`, and check the sign-in box against
one sealed by the site's own code. The widgets and the watch's tile are
drawn the same way (`widgets/`, `tile/`, and `ru-pixel/` for a 41 mm
Pixel Watch); `scripts/widget-previews.sh` copies the ones the widget
picker and the tile list show into `res/`. `scripts/screenshots.sh` takes
the app's screens from a running emulator or a phone. A debug phone build
offers «Близкие» for the home screen with `--ez pinWidget true`.

`--es demo <name>` opens a screen with made-up people and no network (see
`Demo.kt`, `WatchDemo.kt`); a debug phone build also takes `--es token
<Firebase ID token>` to sign in for an hour (`tools/test-id-token.py anna`
in the lovearound folder).

«Посмотреть на примере» (under the nearby search) opens the whole app on a
made-up account with a made-up board and toy, to walk the «Устройства»
screens without hardware. It is in debug builds and in release builds made
with `SAMPLE=1`, which the `release` workflow sets unless its `sample`
input is switched off: off for a build meant for everyone. The evening
build always has it.

`shared/` holds what both apps compile in: the texts
(`shared/src/main/assets/i18n`, keyed by the Russian, new ones added with
`tools/add-i18n.py`), the colors, the server's shapes.

Release builds are signed with the Google Play upload key, which is never
in this repo: `keystore.properties` on the machine that builds, or the
`UPLOAD_*` environment variables. The `release` workflow builds both
bundles from the repo's secrets (`UPLOAD_KEYSTORE_BASE64`,
`UPLOAD_STORE_PASSWORD`, `UPLOAD_KEY_ALIAS`, `UPLOAD_KEY_PASSWORD`). The
debug key is committed on purpose, so Google sign-in (which checks the key)
works in every debug build.

Google sign-in only works for keys whose SHA-1 is registered on the
Firebase Android app (project `needed-app-2026`): the debug key, the upload
key and every Play app-signing key (Play Console → App integrity → App
signing). A copy installed from Play is signed by Play's key, not the
upload key, so a new or rotated app-signing key goes into Firebase the same
day, or Google sign-in fails for everyone on Play.

## Release

The `release` workflow builds both bundles and keeps them with its run for
30 days. The build number is 1000 + the run's number, so all of it stays in
that one file: in a new one the numbers would start again.

**Every evening** (23:07 in Lisbon) it looks for changes in the apps since the
build that internal testing in Google Play holds. README files, docs, tests, scripts
and CI don't count. If there are any, the phone's and the watch's bundles go to
internal testing in one edit (`scripts/play.py`): both or neither. The same by
hand, changes or not:

    gh workflow run release -R lovearound-me/android --ref main -f play=true

Without `play` it only builds. Closed testing and the release for everyone are
done in Play Console; the script can't write to them.

- What went last is the name of the release in Google Play, "<number>
  <commit>". Nothing else remembers it, so a failed evening is made up for by
  the next one. Don't rename these releases.
- «What's new» is the first lines of the commits that touched the apps, if
  the listing in Google Play has English.
- A red run says why on its page. While Google reviews other changes of the app,
  nothing is sent, so that the review isn't taken back; the next evening tries
  again. A release left unfinished by hand in internal testing stops it
  too.
- There is no Google key here: Google trusts this workflow on `main`
  (`deploy/play.tf` in the server's repo, and "Android's evening version" in
  its README for the setup in Play Console). Renaming the repo, the branch or
  `release.yml` needs a change there.
- GitHub switches the schedule off after 60 days without activity in the repo; the
  Actions page has the button to bring it back.

    python3 -m unittest discover -s scripts -p 'test_*.py'   # the script, against a made-up Google Play

## License

MIT

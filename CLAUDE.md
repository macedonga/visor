# Visor

Android client for Meta's glasses. The phone speaks the glasses' protocol over Bluetooth (LE L2CAP,
RFCOMM) and Wi-Fi Direct. It talks to Meta to log in and take ownership during setup, and to fetch
the frame style and language packs. Works on real glasses as of 2026-10-05.

## Modules

- `core/protocol`: wire format, ciphers, handshake messages, `PhoneOs`. Kotlin Multiplatform: all in `commonMain`, on
  SHA-256, HMAC, AES-CBC and P-256 from JCA (`jvmMain`) or CommonCrypto and Security (`iosMain`).
- `core/transport`: Android's LE L2CAP, RFCOMM and TCP byte pipes, and the wire log file.
- `core/session`: the link: the `Transport` interface, handshake, channel mux, reconnect ladder. Multiplatform.
- `core/identity`: owner key store, svc36 trust, Meta login (`token/`), change owner (`provision/`). Multiplatform:
  bundles, trust, the store, the web login, change owner, the constellation manifest, the look and the language packs in common code; the Bloks
  login and the app catalogue still in `jvmMain`.
- `core/connection`: `GlassesConnection` and `GlassesState`, svc100 canary, svc28 device status. Multiplatform.
- `core/media`: airship (svc20) file receiver, the svc18 capture list, and `GlassesConfig` (MobileConfig flags
  read from a bug report, written back as mctables on airship `mobileconfig`). Multiplatform: what a capture is, the
  import, the file receiver and the ATC messages in common code, over each phone's own network with the glasses and
  its own place to save (`ImportSeams.kt`). The Live's stream (svc51350), its quality ladder and settings, the RTMP
  client and its queue, `GlassesConfig` and the Display's screencast are common too, each phone bringing the Wi-Fi,
  the picture, its recorder, its sockets, its H.264 encoder and its zips (`AndroidLiveStream`, `IosLiveStream`,
  `LiveOutputs`, `RtmpLink`, `AvcTranscoder`, `ConfigFiles`). The Motion Photo, the frame match and the sensor logs
  are common, each phone developing a capture with its own pictures (`Develop.kt`, `StillDevelop.kt`).
- `core/settings`: glasses settings over svc31 and RLDrive (svc33), the catalogue `settings_ui.json`, the copy
  of the phone's contacts (`ContactSync`), from which the glasses call by name on their own. Multiplatform, each phone reading its own address book.
- `core/assistant`: plays Meta's server on svc15 (ev57 in, VARM out) with the user's own model. Multiplatform: the
  assistant, the brain, the diary, the voice notes (svc201) and the MCP servers in common code; Android's speech, voice and Opus in
  `androidMain`. An answer in the phone's or the cloud's voice is said piece by piece (`Sentences.kt`) while it is written (`Writing.kt`).
  Without internet, or picked as the provider, a model on the phone answers (`OnPhone.kt`): Android runs one (`PhoneModels`, `LiteModel`), an iPhone asks Apple's.
  A connected tool slower than the answer goes on by itself (`Errands.kt`). The person's agents (`agents/`) are asked by name or answer everything:
  OpenClaw over its gateway, Hermes, Manus and Chat Completions servers over HTTP, a ChatGPT dot from ChatGPT's own page.
- `core/design`: colours, type and the light, and the reader of the glasses' model, shared by both phones and the
  desktop (Kotlin Multiplatform).
- `core/link`: the link to Visor on a computer: pairing by a code, the phone's door (TLS, port 7334), the
  computer's dialer. Plain JVM. Its wire surface is kept in `core/link/api/link.api`.
- `app`: `GlassesService`, the screens not yet shared (`VisorNav`), the event log, media import, the door for computers
  (`link/`). A shared screen is shown through a model the app's services answer and a wrapper for what only Android asks
  (`HomeRoute`, `OnboardingRoute`, `GalleryRoute`).
- `desktop`: Visor for Windows, macOS and Linux (Compose Multiplatform). A client of the phone, which keeps the glasses.
- `shared`: the screens both phones show, written once in Compose (the stage, the rows, the home, the setup, the
  settings' pages, the gallery, the band, the Live), each over a model interface or, for the settings, a deck the app provides at its root.
  The band's link, pairing, lease and Visor's manifest for the pair are common code too (`band/`), and so is the door for programs on the local network
  with what both phones answer there (`programs/`): Android's `outside/` adds the apps on the phone, the Display's layouts and cards, notifications and raw access. The places the screens lead to (`Places.kt`) are one
  set: Android's back stack holds them as its keys, the iPhone's as a list. On an iPhone it is also the app's framework, `VisorCore`:
  `IosPhone` over the multiplatform modules, the CoreBluetooth links to the glasses and the band, and the pair drawn with Metal. Its words are the Android app's string files.
- `iosApp`: the Swift shell that hosts the shared Compose screens. Its Xcode project is generated from `project.yml`.

## Working on it

- `reference/lensbreak`, a snapshot of the desktop Python client, already does most of what
  this app needs. Look there first; the protocol write-ups are in `../visor-site/src/content/protocol`
  (visor.macedonga.com/protocol), the only copy. The wiki is retired.
- The glasses are the test. Builds get tried on hardware, so there are no test suites.
- Keep it small: short comments, no planning documents.
- No backend, analytics or crash reporting.

## Protocol traps

- EndLinkSetup UUIDs must be RFC 4122 v4: `(b[6] & 0xf0) == 0x40`, `(b[8] & 0xc0) == 0x80`.
  Otherwise the glasses tear the channel down silently.
- Only the opening frame carries service id and message type. Continuations report 0 and are padded.
- The channel registry keys on the originator bit (high bit of the channel id).
- A key hint's salt says its own length: the high nibble of its first byte is the length minus one (3 for four
  bytes). With a random first byte the Display matches no key, and svc151 answers error 2.
- Firmware from 2024 offers AirShield parameters 5 and no version, and says nothing on a link that announced 31. A Neural
  Band that offers 3 hangs up instead. Each bit changes the keys or the frames (`Kdf`), so `openSecureLink` opens the link
  again announcing what the peer offers. A band is opened once (`waitsForOffer`): in pairing mode it does not take a second link.
- Framing is `4 + length`, not `header_len + length`.
- A block-aligned frame gets no pad. A whole block of `0xD0` after it makes a Gen 1 on firmware 109 drop the link.
- Trust is signed with `NONEwithECDSA` over a prehashed digest, coordinates fixed at 32 bytes,
  `s` low-half. Any mistake shows up as `0x1043 INVALID_APP_IDENTITY`.
- Airship: accepting a file (or refusing it) must end with a drop on type 7, or the glasses'
  send queue stalls behind it.
- DataX OK on the wire is status 0. 0x1000 is svc36's own result; sent as OK, it made the Display's
  image loader retry every image.
- Replies on a channel the glasses opened go on `DataXConnection.mirror`. Replies on a channel Visor
  opened keep the originator bit.

Display:

- svc28 device state comes wrapped in HNDeviceState `{1: stateCommon}`. Unwrapped as a plain
  DeviceState, the battery reads 0%.
- svc41108: the Display takes the phone's internet state only on a channel the phone opens. Until
  then its apps stay off the phone's internet.
- svc26 must be opened with an empty type 3 on every connection, or every share fails ("No remote
  channel at identifier: MWA").
- svc70 folder names are lowercase. With "SENT" a sent text reloads as still sending.
- A text notification needs app id `com.android.sms`, provider 3 and the SMS thread id, or the
  Messages app drops it.
- Captions and translation turn on only through a svc29 pack install and FEATURE_CHANGE. The same
  pack on airship `language_resource` turns nothing on.
- Each Meta `/login` exchange ends the older sessions. Keep one token per run.
- With an Android phone the music screen ignores AVRCP cover art. The cover comes only over svc9012.
- The Phone app's recent calls wait on svc70 type 11, once per provider. svc11006 does not fill them.

## Build

JDK from Android Studio, SDK `platforms/android-37.0`. Versions only in `gradle/libs.versions.toml`.

    ./gradlew :app:assembleDebug
    adb install -r app/build/outputs/apk/debug/app-debug.apk

iPhone: the Kotlin compiles on any host (`./gradlew :shared:compileKotlinIosArm64`). The app needs a Mac:

    cd iosApp && xcodegen && open Visor.xcodeproj

Xcode's build runs `:shared:embedAndSignAppleFrameworkForXcode` for `VisorCore`. CI builds it for the simulator, starts it
there on a made-up phone (`-fake home`, `setup`, `nearby`, `owning`, `away`, `settings`, `topic`, `glasses`, `switches`, `advanced`, `log`, `requests`, `about`, `accounts`,
`network`, `join`, `live`, `livesettings`, `mirror`, `wifi`, `access`, `flags`, `backup`, `hearing-topic`, `display`, `prompter`, `captions`, `gestures`, `focus`, `correction`, `hearing`, `language`, `login`, `login-steps`, `update`,
`gallery`, `viewer`, `editor`, `band`, `bandpair`, `bandstep`, `meta-ai`, `memories`,
`live-session`, `assistant`, `integrations`, `integration`, `agents`, `agent`, `on-phone`, `wake-word`, `computers`, `programs`) and keeps pictures as the artifact `iphone-screens-<sha>`.

Desktop: `./gradlew :desktop:run`, with `--args="--fake"` for a phone made of nothing. `:desktop:packageExe`
(`packageDmg`, `packageDeb`, `packageRpm`) builds an unsigned installer on the system it is for. After a change to the link that is
meant, `./gradlew :core:link:linkApiDump` and commit the file; an old method or field stays for released Visors.

Releases: push a tag `vX.Y.Z`. `.github/workflows/release.yml` builds the APK, signs it with the key in the repo
secrets and publishes it, then adds each platform as it is built: the iPhone's IPA (`ios.yml`), Windows
(`windows.yml`), macOS (`macos.yml`) and Linux (`linux.yml`). Run it by hand for a draft. A release key never goes in
the repo. Windows goes through SignPath with the policy `release.yml` names: `none` leaves the MSI unsigned.

The IPA is unsigned: people sign it themselves, with AltStore, SideStore or Sideloadly. The iPhone app reads the release
list for the newest release with an IPA. visor-site writes visor.macedonga.com/altstore.json from these releases when it
deploys, once a day or by hand, so run its Deploy after a release. What AltStore checks an IPA against (versions,
permission texts) comes from the `.ipa.json` the workflow puts next to it. The App Store's build is `appstore.yml`, run
by hand after the release, which takes the version from it.

Emulator: the `medium_phone` AVD. Close it when done. Debug builds write every Bluetooth frame
to `files/wire.log`: `adb exec-out run-as com.macedonga.visor cat files/wire.log` (`adb shell` mangles binary).

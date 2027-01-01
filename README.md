<p align="center">
  <img src="docs/banner.png" alt="Visor: a de-metaified Meta Glasses client" width="100%">
</p>

<p align="center">
  <b>An app for Meta glasses that replaces the Meta AI app, on Android and iPhone.</b><br>
  Your photos stay on your phone, "Hey Meta" answers with the model you choose, and your computer uses the glasses too.
</p>

<p align="center">
  <a href="https://github.com/macedonga/visor/releases/latest"><img src="https://img.shields.io/github/v/release/macedonga/visor?style=for-the-badge&label=Download&color=FFD2A1&labelColor=161617&v=1" alt="Download the latest release"></a>
  <a href="https://github.com/macedonga/visor/discussions"><img src="https://img.shields.io/badge/Discussions-ask%20and%20share-FFD2A1?style=for-the-badge&labelColor=161617" alt="Discussions"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-AGPL--3.0-FFD2A1?style=for-the-badge&labelColor=161617" alt="License: AGPL-3.0"></a>
</p>

<p align="center">
  <a href="https://trendshift.io/repositories/308556?utm_source=repository-badge&amp;utm_medium=badge&amp;utm_campaign=badge-repository-308556" target="_blank" rel="noopener noreferrer">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://trendshift.io/api/badge/repositories/308556?theme=dark"/>
      <img src="https://trendshift.io/api/badge/repositories/308556" alt="macedonga/visor | Trendshift" width="250" height="55"/>
    </picture>
  </a>
</p>

<p align="center">
  <a href="https://visor.macedonga.com">Website</a> ·
  <a href="#what-it-does">Features</a> ·
  <a href="#visor-for-your-computer">Desktop</a> ·
  <a href="#apps-for-your-glasses">Apps</a> ·
  <a href="#install">Install</a> ·
  <a href="#what-it-sends-and-where">Privacy</a> ·
  <a href="#good-to-know">Good to know</a> ·
  <a href="#build-from-source">Build</a> ·
  <a href="#get-involved">Get involved</a>
</p>

Visor works with Ray-Ban Meta, Oakley Meta and the other Meta glasses. It speaks the glasses' own protocol over Bluetooth and Wi-Fi Direct.

> [!NOTE]
> Visor is an independent project. It is not affiliated with, endorsed by or sponsored by Meta Platforms or EssilorLuxottica.

## What it does

| Feature | What it does |
|---|---|
| **Home** | A 3D model of your pair, lit by a light that shows their state: connected, charging, asleep, recording, out of reach. Under it: both batteries, free space, volume, temperature and your latest photos. |
| **Gallery** | Imports photos and videos over Wi-Fi Direct, on its own while the glasses charge or when you ask. Live photos become Motion Photos, or Live Photos on an iPhone. Files go to `Pictures/Visor` and `Movies/Visor`. |
| **Live view** | The glasses' camera on your phone, with recording, an instant replay of the last minutes, snapshots, RTMP broadcast and Live AI. |
| **Assistant** | "Hey Meta" goes to your own model: Claude, ChatGPT, Gemini, Grok, your Muse, or any OpenAI-compatible endpoint. Your own agents answer too, by name or every question: OpenClaw, Hermes, Manus or a ChatGPT dot. Without internet, a model on the phone can answer. The glasses read the answer in their own voice. It calls, texts, opens apps, sets reminders and adds events to your calendar, on Android it also reads your notifications, and you choose what it may use. A diary on the phone keeps every conversation, and you can continue one from the app. |
| **Notifications and calls** | Message notifications go to the glasses, which announce the sender by the name in your contacts. Your contacts go there too, so the glasses call people by name on their own. |
| **Settings** | Every setting the glasses have, the way the Meta app shows them. Advanced holds the rest, assistant language packs and the firmware's feature flags. |
| **Outside the app** | A home screen widget, a Quick Settings tile, launcher shortcuts, and a Live Update notification while the Live view or Live AI runs. |
| **More than one pair** | Keep several pairs on one phone. Home swipes between them, each with its name, batteries and a Connect button, and ends with a page to set up another. |
| **Live captions and translation** | The glasses listen and caption or translate turn by turn, on the phone and, on a Display, on the lens. On glasses with no display each finished translation is said aloud in your language, as the Meta app does, unless you turn that off. |
| **Meta Ray-Ban Display** | A teleprompter, the Neural Band's gestures, the Briefing panel with your apps' own cards, and saved Wi-Fi networks. The glasses' own apps reach the internet through the phone, with Instagram's Reels and messages among them. Web apps get the phone's location, motion sensors and nearby Bluetooth devices, and can give your assistant tools. |
| **Neural Band** | Set up from the Display's settings, with its battery on Home and its wrist in Settings. Share it with the phone, and apps buzz it at once and read its gestures and motion while the Display keeps using it. |

<p align="center">
  <img src="docs/screenshots/phone-home.webp" alt="Home: the pair lit from below, the glasses at 82% and the case at 64%, today's photos, and free space, volume, last capture and temperature" width="24%">
  <img src="docs/screenshots/phone-gallery.webp" alt="Gallery: a sunset photo above the days, Today and Yesterday, four to a row" width="24%">
  <img src="docs/screenshots/phone-live.webp" alt="Live view: a canal at dusk from the glasses' camera, with Broadcast, Listen, replay, record and photo" width="24%">
  <img src="docs/screenshots/phone-assistant.webp" alt="Assistant: today's diary, with a question about a photo of a curry and its answer" width="24%">
</p>

## Visor for your computer

<p align="center">
  <a href="https://visor.macedonga.com/desktop/"><img src="docs/banner-desktop.png" alt="Visor for your computer: its Home, with the glasses ready" width="100%"></a>
</p>

Visor for Windows, macOS and Linux links to Visor on your phone. The phone keeps the glasses, and the computer reaches them through it.

| Feature | What it does |
|---|---|
| **Gallery and import** | Every photo and video on the phone, by day. Import copies them into `Pictures/Visor`, a folder per day, each file once, by hand or as you take them. |
| **Live** | The glasses' camera as a stream any player or recorder opens, up to 1080 × 1920 at 30 fps. On Windows, also a webcam named Visor for video calls. |
| **Settings** | The glasses' settings, laid out as on the phone, with a search over all of them. |
| **Automations** | When a photo arrives, the glasses come off, the battery runs low or it is a time of day: import, run a program, show a notification, send a web request, and more. |
| **Assistant** | "Hey Meta" opens links, apps and files on the computer, plays and pauses, types, shows your photos and locks the screen. Each kind has its own switch. |
| **API** | JSON-RPC, events and MCP on `127.0.0.1`, for your scripts and AI agents. |

<p align="center">
  <img src="docs/screenshots/desktop-automations.png" alt="The Automations page: new photo or video to import, saved on this computer to run a program, battery below 20% to a notification" width="49%">
  <img src="docs/screenshots/desktop-api.png" alt="The API page: the local address, the token, and the MCP configuration for an AI agent" width="49%">
</p>

To link it, open Visor on the computer, then on the phone go to **Settings, Computers, Link a computer** and point the camera at the code. Both must be on the same Wi-Fi.

Download it from the [latest release](https://github.com/macedonga/visor/releases/latest), or [build it from source](#build-from-source). The Windows installer is not signed yet, so Windows warns before opening Visor. More at [visor.macedonga.com/desktop](https://visor.macedonga.com/desktop/).

## Apps for your glasses

<p align="center">
  <a href="https://visor.macedonga.com/developers/"><img src="docs/banner-vdk.png" alt="Visor Development Kit: a Kotlin card for a kitchen timer, and the card on the Display's Briefing" width="100%"></a>
</p>

Visor is also where your apps meet the glasses. Through the [Visor Development Kit](https://visor.macedonga.com/developers/)
(VDK), apps on your phone, programs and AI agents on your computer, and web apps on the Display use the camera and
captures, the Display's layouts and Briefing cards, the Neural Band's gestures and motion, voice, the assistant's
tools and the glasses' settings. No Meta account, no Meta AI app, no developer review.

| To | Do this |
|---|---|
| **Use an app** | It asks for what it needs the first time, on Visor's consent screen. **Settings, Apps** lists every app, program and web app with access, and takes any of it back. |
| **Connect a program or an AI agent** | In **Settings, Apps** (on an iPhone, **Settings, Programs and agents**), turn on **Let programs connect** and add the program, with its own token. Agents get the glasses over MCP. With Visor for your computer, they can use [its API](https://visor.macedonga.com/developers/docs/desktop/) on the computer instead. |
| **Build your own** | For Android, Python, TypeScript, or a web app on the Display: start with the [getting started guide](https://visor.macedonga.com/developers/docs/getting-started/). `visor fake` stands in for the glasses while you build. |
| **Automate** | Automation apps such as Tasker take photos and videos and hear about new captures through [Developer mode](https://visor.macedonga.com/developers/docs/developer-mode/)'s intents. On a computer, Visor's own automations do it. |

## Requirements

- **Glasses:** a pair of Meta glasses, such as Ray-Ban Meta, Oakley Meta or the Meta Ray-Ban Display. Support for the Display and its Neural Band is newer and does not yet cover everything the Meta AI app does.
- **Phone:** Android 12 or later, or an iPhone with iOS 17 or later.
- **Meta account**, for setup. Log in with a password or an email code. Passkeys do not work.
- **For the assistant:** an API key from your model's provider, your ChatGPT plan, or your Muse. A model on the phone needs none of them: on Android, Gemma 4 is a 2.5 GB download for 64-bit phones with 8 GB of memory, and on an iPhone it is Apple Intelligence.
- **For Visor for your computer:** Windows, macOS or Linux, on the same Wi-Fi as the phone.

## Install

### Android

1. Download `visor-<version>.apk` from the [latest release](https://github.com/macedonga/visor/releases/latest).
2. Compare its SHA-256 with the `.sha256` file next to it. To check that this repo's release workflow built it, run `gh attestation verify visor-<version>.apk -R macedonga/visor`.
3. Install the APK. Android asks you to allow installs from your browser or file manager.
4. Open Visor and follow the setup: permissions, Meta login, pairing, then pick your glasses.

### iPhone

Get Visor on the [App Store](https://apps.apple.com/app/id6850585532), then open it and follow the setup: Meta login, then pick your glasses.

Or sign it yourself:

1. With a computer, install AltStore Classic ([Mac](https://faq.altstore.io/altstore-classic/how-to-install-altstore-macos), [Windows](https://faq.altstore.io/altstore-classic/how-to-install-altstore-windows)) or [SideStore](https://docs.sidestore.io/docs/installation/prerequisites).
2. On the iPhone, open [visor.macedonga.com/iphone](https://visor.macedonga.com/iphone/) and tap Add to AltStore or Add to SideStore. Or add the source by hand: `https://visor.macedonga.com/altstore.json`.
3. Install Visor from the source.
4. Open Visor and follow the setup: Meta login, then pick your glasses.

With a free Apple account, the store signs Visor again every 7 days. To sign Visor yourself, download the IPA from the same page.

> [!TIP]
> To put the glasses in pairing mode, fold both arms and hold the capture button for about 5 seconds. The LED inside the frame blinks blue.

<details>
<summary>Release signing certificate</summary>

```
CN=Visor
SHA-256: F6:01:C7:FE:63:EF:04:E0:7F:66:8A:EC:BA:5A:2B:9C:23:90:C4:C0:22:B5:2B:5F:B0:F6:D3:04:22:7C:B9:C7
```

</details>

## What it sends, and where

Visor has no server of its own, no analytics and no crash reporting. It connects only to these:

| To | When | What for |
|---|---|---|
| Meta (`accounts.meta.com`, `api.accounts.meta.com`, `meta.graph.meta.com`, `ar.graph.meta.com`, `graph.facebook-hardware.com`) | During setup | The login, and the ownership receipt that makes Visor the owner app of your glasses |
| Meta (`ar-genai.graph.meta.com`) | When it needs to | Your pair's frame style and lens colour, assistant language packs, and the Display's weather, sports and stocks |
| Meta (`ar.graph.meta.com`, `graph.facebook.com`, `i.instagram.com`) | When you link a Facebook, Instagram or Threads account to the glasses | That account's tokens and ids, which Visor hands to the glasses |
| Your model provider | When you ask the assistant | Your question, with your own API key, ChatGPT plan or Muse |
| OpenAI (`auth.openai.com`) | When you sign in with ChatGPT | The sign-in, and the tokens that let your plan pay for answers |
| Muse (`hatch.metaaivm.com`, `api.meta.ai`, `hatch-api.meta.ai`) | When Muse is your provider | The questions, their photos and audio, what the tools answered, and your Meta login, which opens your Muse |
| Your agents (the servers you name, `api.manus.ai` for Manus, `chatgpt.com` for a ChatGPT dot) | When a question goes to one, and while Visor listens for its messages | Your questions, their photos, and the sign-in you gave it |
| Hugging Face (`huggingface.co`) | When you download the model for answers without internet | The download. Your questions to that model stay on the phone |
| Your RTMP server | When you broadcast from the Live view | The broadcast |
| OpenStreetMap (`nominatim.openstreetmap.org`, `routing.openstreetmap.de`) | When Maps on the Display searches or plans a route | The search with your position, and the route's start and end |
| Open-Meteo (`api.open-meteo.com`, `geocoding-api.open-meteo.com`) | When you ask the assistant about the weather | Your position rounded to about a kilometre, or the town you named |
| GitHub (`api.github.com`) | Twice a day | The latest release, to tell you about a new version. Turn it off in Settings, About. |

Visor for your computer connects only to these:

| To | When | What for |
|---|---|---|
| Your phone (TLS 1.3, port 7334) | While it is linked | Photos, videos, the camera live, the glasses' state and settings, each end pinned to the other's key |
| Your network | When it looks for the phone | A multicast DNS question, and a knock on port 7334 at the addresses next to the computer's and at your phones on a private network it has joined |
| GitHub (`api.github.com`) | Every six hours | The latest release. Turn it off in Preferences. |
| The addresses you choose | When an automation sends a web request | What the automation sends |
| This computer (`127.0.0.1`) | While the API or Live is on | Your scripts, agents and players. Nothing outside the computer reaches it. |

Everything else stays between the phone, the glasses and your computer.

## Good to know

> [!IMPORTANT]
> The glasses accept one session at a time. If the Meta AI app connects to them, Visor's session ends, and the other way round.

- **Your own builds and releases do not mix.** A build you made has a different signing key from a release, so uninstall one before you install the other. Uninstalling removes the login and the glasses' keys from the phone, and you set up again.
- **Messages come without who sent them while Verified sessions is on.** The glasses then wait for the phone to confirm it is unlocked before they name the sender, and Visor does not answer that check yet. Turning it off (Settings, Privacy, Phone) brings the names back, and anyone wearing the glasses hears them.
- **The first "Hey Meta" can go unheard.** For English answers in the glasses' own voice, Visor sometimes turns off a Meta setting and restarts the glasses' assistant when it connects.
- **The assistant is as good as your model.** Visor sends it the question, the recent conversation and, when you ask about what you see, the photo the glasses take. In a partner language, questions about what you see need a model with tool calls and images.
- **The model on the phone is a small one.** It answers general questions, reads what you look at, calls, texts and sets reminders. It cannot search the web, and it does not use your connected services. On an iPhone it only talks.
- **Partner-language camera commands** take a photo, record a video or hyperlapse, and stop recording. Photos need "Voice photos" on.
- **An iPhone lets programs in while Visor is on its screen.** iOS pauses Visor a while after you leave it, and programs connect again when you are back.
- **A computer goes through the phone.** It reaches the glasses only while the phone does, on the same Wi-Fi. To take its access back, unlink it on the phone under Settings, Computers.

## Build from source

You need JDK 21 (the one bundled with Android Studio works) and the Android SDK with platform 37. Clone [visor-kit](https://github.com/macedonga/visor-kit) next to this repo: `main` can use more of it than its last release has.

```
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Visor for your computer builds from the same clone, with the same tools:

```
./gradlew :desktop:run                   # with your phone
./gradlew :desktop:run --args="--fake"   # with a phone made of nothing
./gradlew :desktop:packageExe            # an installer, on Windows
./gradlew :desktop:packageDmg            # on macOS
./gradlew :desktop:packageDeb            # on Linux
./gradlew :desktop:packageRpm            # on Linux, for Fedora and openSUSE
```

The iPhone app builds on a Mac, with Xcode and [XcodeGen](https://github.com/yonaskolb/XcodeGen):

```
cd iosApp && xcodegen && open Visor.xcodeproj
```

In Xcode, pick your team under Signing & Capabilities, change the bundle identifier if your team cannot use `com.macedonga.visor`, and run it on your iPhone. Xcode builds the shared Kotlin through Gradle.

> [!WARNING]
> Setup logs in to Meta with the Meta AI app's own client tokens, and they are not in this repository. Without them Visor builds and runs, but the Meta login and the ownership step of setup fail.

<details>
<summary>Adding the Meta client tokens</summary>

Extract the tokens from the official Meta AI app, where they are the strings that start with `HW|`, `AR|` and `FRL|`. Add them to `local.properties` before you build:

```
VISOR_META_HW_TOKEN=HW|...
VISOR_META_AR_TOKEN=AR|...
VISOR_META_FRL_TOKEN=FRL|...
```

Release builds in CI read them from the repository secrets with the same names.

</details>

<details>
<summary>Debug builds and releases</summary>

Debug builds write every frame to `files/wire.log` on the phone:

```
adb exec-out run-as com.macedonga.visor cat files/wire.log
```

They also have a broadcast receiver that drives the app from adb (`app/src/debug`). Release builds have neither.

A tag like `v1.2.3` builds the signed release APK in CI and publishes it as a GitHub release (`.github/workflows/release.yml`). The same release gets the iPhone app's IPA, unsigned, and Visor for Windows, macOS and Linux.

</details>

<details>
<summary>How the code is laid out</summary>

| Module | What it holds |
|---|---|
| `core/protocol` | Wire format, ciphers, handshake messages. Plain JVM. |
| `core/transport` | The LE L2CAP, RFCOMM and TCP byte pipes, and the wire log. |
| `core/session` | The link: handshake, channel mux, reconnect ladder. |
| `core/identity` | Owner key store, trust, Meta login, change of owner, language packs. |
| `core/connection` | `GlassesConnection` and `GlassesState`, device status. |
| `core/media` | Media import, the Live view, the glasses' MobileConfig. |
| `core/settings` | Glasses settings and contacts. |
| `core/assistant` | Plays Meta's assistant server on the glasses' side, with your model. |
| `core/design` | Colours, type and the light, shared with the desktop. |
| `core/link` | The link between the phone and a computer: pairing by a code, the phone's door, the computer's dialer. Plain JVM. |
| `app` | The service, the screens, setup, the widget and the tile, and the door for computers. |
| `desktop` | Visor for your computer, in Compose Multiplatform. |

[CLAUDE.md](CLAUDE.md) lists the protocol traps that cost the most time to find. The protocol itself, down to the bytes, is documented at
[visor.macedonga.com/protocol](https://visor.macedonga.com/protocol/).

</details>

## Get involved

| You have | Go to |
|---|---|
| A question, an idea, or a report of how Visor works on your pair | [Discussions](https://github.com/macedonga/visor/discussions) |
| A bug | [Issues](https://github.com/macedonga/visor/issues/new/choose), with the event log from Settings, Advanced, Event log. On a computer, Preferences, Report a problem opens the form with the versions filled in. |
| An accessibility problem | The accessibility form in [Issues](https://github.com/macedonga/visor/issues/new/choose). [ACCESSIBILITY.md](ACCESSIBILITY.md) says what works and what does not yet. |
| A security problem | A private report, as [SECURITY.md](SECURITY.md) explains. Never a public issue. |
| Code to contribute | [CONTRIBUTING.md](CONTRIBUTING.md) first. There are no test suites: changes are tried on real glasses, and a pull request says what was tried. |

## License

Visor is free software under the [GNU Affero General Public License v3.0](LICENSE).

Meta, Ray-Ban, Oakley, Ray-Ban Meta and Oakley Meta are trademarks of their owners. Visor uses the names only to say which glasses it works with.

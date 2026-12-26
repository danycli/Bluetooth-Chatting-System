<div align="center">

<img src="docs/images/banner.png" alt="B-Chat: chat without internet. Private messages hop from phone to phone over Bluetooth." width="100%">

<br>

[![Android build](https://github.com/danycli/Bluetooth-Chatting-System/actions/workflows/android.yml/badge.svg)](https://github.com/danycli/Bluetooth-Chatting-System/actions/workflows/android.yml)
![Android 7.0 or newer](docs/images/badge-android.svg)
![Kotlin and Compose](docs/images/badge-kotlin.svg)
[![MIT licence](docs/images/badge-licence.svg)](LICENSE)

**No internet. No SIM. No account. No server. Just the phones around you.**

<a href="https://github.com/danycli/Bluetooth-Chatting-System/releases/download/v2.1.1/B-Chat-2.1.1.apk"><img src="docs/images/download.svg" alt="Download for Android" width="240"></a>

Free and open source · 11 MB · Android 7.0 or newer · [Website](https://danycli.github.io/Bluetooth-Chatting-System/)

[Try it](#-try-it-in-two-minutes) · [Features](#-what-it-can-do) · [How it works](#-how-it-works) · [Security](#-security) · [Contribute](#-contribute)

</div>

---

The network is down. The mountain has no signal. The stadium has 50,000 people on one mast. **Your phone still has Bluetooth**, and that's all B-Chat needs.

Phones running B-Chat find each other by themselves, connect without pairing, and pass encrypted messages along until they arrive, even to people you can't reach directly.

<a href="https://danycli.github.io/Bluetooth-Chatting-System/#film"><img src="docs/images/film.webp" width="100%" alt="Clip from the B-Chat film: a chat on a phone in the mountains, then a message hopping across five phones until it is delivered."></a>

<div align="center"><a href="https://danycli.github.io/Bluetooth-Chatting-System/#film">▶ Watch the whole film with sound (33 seconds)</a></div>

<img src="docs/images/how-it-works.svg" width="100%" alt="Your message goes over Bluetooth to someone in between, then to your friend. If a friend is away, it is carried until they are in reach.">

<div align="center">

| Chats | Nearby | Private chat | Light theme |
| :---: | :---: | :---: | :---: |
| <img src="docs/images/chats.png" width="200" alt="Chat list with people in reach at the top"> | <img src="docs/images/nearby.png" width="200" alt="Radar showing two people nearby, one of them a hop away"> | <img src="docs/images/chat.png" width="200" alt="Private chat with a photo, a file and read ticks"> | <img src="docs/images/chat-light.png" width="200" alt="The same chat in the light theme"> |

</div>

## ✨ What it can do

| Feature | What you get |
| --- | --- |
| 💬 **Private chats** | Delivery and read ticks, editing, delete for everyone, and replies straight from the notification |
| 🕸️ **Mesh** | Phones in between pass messages on, so you can reach people who are out of range |
| 📦 **Carried messages** | If someone is away, their message waits and travels with people until it can be delivered |
| 📷 **Photos, files, voice notes, location** | Interrupted transfers pick up where they stopped, and every file is checked on arrival |
| 🎙️ **Hold to talk** | Live voice to someone in reach, like a walkie-talkie |
| 📣 **Around** | A public room for everyone nearby |
| ✅ **Verified contacts** | Scan each other's QR code to be sure who you're talking to |
| 🧪 **Practice mode** | Two made-up people run the real mesh inside the app. **One phone is enough to try it** |

## 🚀 Try it in two minutes

**Download:** [get the APK](https://github.com/danycli/Bluetooth-Chatting-System/releases/download/v2.1.1/B-Chat-2.1.1.apk) on your phone, open it, and allow installing from your browser if Android asks. All versions are under [Releases](https://github.com/danycli/Bluetooth-Chatting-System/releases).

> [!IMPORTANT]
> Version 2.1 has a new, permanent app ID, so it installs next to older versions as a new app and starts without their chats. Remove the old app when you no longer need them: only one should use Bluetooth. 2.1 can talk to 2.0, but not to 1.0.

**Or build it yourself** with [Android Studio](https://developer.android.com/studio):

```bash
git clone https://github.com/danycli/Bluetooth-Chatting-System.git
cd Bluetooth-Chatting-System
./gradlew installDebug
```

On Windows, use `.\gradlew installDebug`.

Then:

- **One phone:** open **You**, turn on **Practice mode**, and write to Zara or Omar.
- **Two phones:** install it on both, turn on Bluetooth, and open **Nearby**.

## 🧭 How it works

1. **Find.** Every phone advertises and scans at the same time over Bluetooth Low Energy.
2. **Connect.** Two phones agree on fresh keys. There's nothing to pair or tap.
3. **Pass on.** Messages are sealed for the recipient, so phones in between can carry them but not read them.
4. **Confirm.** Your ticks change only when the other phone has really stored the message.

Bluetooth is always enough. Everything else is optional:

| Path | When it's used | What it does |
| --- | --- | --- |
| Bluetooth mesh | Always | Direct links between phones |
| Wi-Fi Direct | Large files only | A faster link between the two phones, falling back to Bluetooth |
| Internet bridge | Off by default | Encrypted messages through a public MQTT relay, optionally over Tor |

## 🔒 Security

- **No accounts.** Each phone creates its own keys, and your address comes from your public key.
- **End-to-end encryption.** Links use the Noise `XX` handshake, and messages are sealed with Noise `X`.
- **Signed announcements** with Ed25519, and a separate key for every file.
- **Erase everything** removes your chats and your identity.

> [!WARNING]
> The protocol follows published designs but **hasn't been reviewed by a security expert**. Don't rely on it where lives depend on it. Reviews are very welcome.

## 🛠️ Under the hood

Kotlin, Jetpack Compose with Material 3, Room, Coroutines, WorkManager, Bouncy Castle, Eclipse Paho, ZXing and Arti.

```
app/src/main/java/com/example/bluetoothchattingsystem/
├── mesh/     The protocol: encryption, routing, store-and-forward. No Android code.
├── ble/      Advertising, scanning, connecting
├── media/    File transfer, voice notes, live talk, Wi-Fi Direct
├── bridge/   Optional internet relay and Tor
├── data/     Database, settings, keys, notifications
├── demo/     Practice mode
└── ui/       Compose screens and theme
```

The whole mesh runs in ordinary unit tests, with simulated phones that lose packets, drop links and restart:

```bash
./gradlew testDebugUnitTest
```

## ❓ Questions

<details>
<summary><b>How far does it reach?</b></summary>

One hop is normal Bluetooth range, which depends on the phones and the walls between them. Every phone in between extends it.
</details>

<details>
<summary><b>Does it work with the app closed?</b></summary>

Yes, if <b>Stay reachable in the background</b> is on. It also comes back after the phone restarts. Some phones stop background apps to save battery; the app tells you when that may happen. Infinix, Tecno, Xiaomi and some others also need <b>autostart</b> to be allowed for B-Chat in the phone's settings; otherwise, open the app once after a restart.
</details>

<details>
<summary><b>Does it work with iPhones?</b></summary>

No. It's Android only for now.
</details>

<details>
<summary><b>How is it different from bitchat?</b></summary>

<a href="https://github.com/permissionlesstech/bitchat-android">bitchat</a> is the best-known app of this kind, and it also works with iPhones. If you need that, use it. B-Chat is built to feel like the messenger you already use, and its practice mode lets you try the mesh with a single phone. The two can't talk to each other, because B-Chat has its own protocol.
</details>

## 🤝 Contribute

- **Tried it on your phone?** [Tell us the model and how it went](https://github.com/danycli/Bluetooth-Chatting-System/discussions). This helps most.
- **Found a bug or have an idea?** [Open an issue](https://github.com/danycli/Bluetooth-Chatting-System/issues/new/choose).
- **Want to code?** Pick a [good first issue](https://github.com/danycli/Bluetooth-Chatting-System/labels/good%20first%20issue) and read [CONTRIBUTING.md](CONTRIBUTING.md).

**If you like the idea of phones that don't need a network, give it a ⭐. It helps other people find it.**

## 🏆 Where it started

B-Chat began at the **BUILD WITH AI** hackathon at COMSATS University Islamabad, Abbottabad Campus, built with Google's Antigravity and Gemini. It has since been rewritten; the [changelog](CHANGELOG.md) tells the story.

## 📄 Licence

[MIT](LICENSE). The app collects nothing: see the [privacy policy](https://danycli.github.io/Bluetooth-Chatting-System/privacy.html). Bundled code from other projects is listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

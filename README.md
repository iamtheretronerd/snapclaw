# SnapClaw

[![Android](https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![API](https://img.shields.io/badge/API-31+-3DDC84)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

AI assistant for Meta Ray-Ban glasses. Voice + vision powered by Gemini Live.

---

## Demo

*Your glasses, but smarter.*

Talk to Gemini hands-free. It sees through your camera, responds in real-time, and can execute tasks via OpenClaw.

---

## Install

```bash
git clone https://github.com/iamtheretronerd/snapclaw.git
cd snapclaw
```

Add to `local.properties`:
```properties
github_token=ghp_xxxxxxxxxxxxxxxxxxxx
gemini_api_key=your_key_here
```

```bash
./gradlew installDebug
```

---

## Usage

| Mode | Command |
|------|---------|
| Phone | Tap "Start on Phone" |
| Glasses | Enable Developer Mode in Meta View → tap "Start with Glasses" |

---

## Features

**🎥 Vision** — Streams camera at ~1fps to Gemini
**🎙️ Voice** — Bidirectional audio conversation (not STT)
**🔧 Tools** — 56+ actions via OpenClaw integration
**🔋 Background** — Keeps running with screen off
**⚙️ Config** — In-app settings for keys, prompts, endpoints

---

## Architecture

```
┌─────────────┐     ┌─────────────┐     ┌─────────────┐
│   Glasses   │────▶│  SnapClaw   │────▶│Gemini Live  │
│   / Phone   │◄────│   (Android) │◄────│    API      │
└─────────────┘     └──────┬──────┘     └─────────────┘
                           │
                    ┌──────┴──────┐
                    │  OpenClaw   │
                    │  (optional) │
                    └─────────────┘
```

---

## OpenClaw Setup (Optional)

Enable the gateway in `~/.openclaw/openclaw.json`:

```json
{
  "gateway": {
    "port": 18789,
    "bind": "lan",
    "auth": { "mode": "token", "token": "secret" }
  }
}
```

Start it:
```bash
openclaw gateway restart
```

Then enter host:port:token in SnapClaw Settings.

---

## Stack

- **UI**: Jetpack Compose + Material 3
- **AI**: Gemini Live API (WebSocket)
- **Camera**: CameraX / Meta DAT SDK
- **Audio**: AudioRecord + AudioTrack
- **Network**: OkHttp

---

## License

MIT — see [LICENSE](LICENSE)

# Binocucom

**Your phone as a remote for your dev PC.** Send notes, voice memos, photos and files straight into a
project's inbox folder, install the latest APK builds with one tap, and drive the PC's mouse and keyboard
from a trackpad screen. Everything goes over your own private Tailscale network, so nothing is
exposed to the internet.

Built for people who make games and apps with AI coding agents: drop an idea from your phone and it is
waiting in the project's `inbox/` folder the next time an agent opens the project.

## What it does

- **Drops**: text notes, photos, files and voice memos land in a project's inbox folder on the PC.
  Share-sheet support, an offline outbox that retries until the PC is reachable, and tags for each note.
- **Voice transcription**: voice memos are turned into text on the PC with
  [faster-whisper](https://github.com/SYSTRAN/faster-whisper) (GPU if you have one). Optional.
- **Builds**: lists each project's APKs (newest first) and installs one on the phone with a tap.
- **Trackpad and keyboard**: moves the PC's mouse, clicks, scrolls and types (voice typing works too).
  There's a kill switch on the PC, and it closes by itself after 2 hours idle.
- **Security**: one bearer token, paired by QR code and kept encrypted in the Android Keystore. The app
  locks with your fingerprint, face or PIN. The server only listens on `127.0.0.1` and Tailscale
  publishes it to your tailnet.

## What you need

| Side | Requirement |
|---|---|
| PC | Windows 10 or 11, [Python 3.14](https://www.python.org/downloads/), [Tailscale](https://tailscale.com/download) |
| Phone | Android 8.0+ (app lock needs Android 11+), Tailscale on the same tailnet |
| Optional | NVIDIA GPU for fast voice transcription (CPU works, slower) |

The trackpad uses Windows input APIs, so it's Windows only. Drops and builds are plain Python.

## Set up the PC server

1. Put this repo at `C:\Binocucom`. The scripts assume that path; if you keep it elsewhere, change it in
   `server/scripts/run_server.ps1`.
2. Create the server's Python environment (it lives in `%LOCALAPPDATA%\BinocucomBuild`, outside the repo):
   ```powershell
   powershell -ExecutionPolicy Bypass -File C:\Binocucom\server\scripts\setup_venv.ps1
   ```
3. Copy `server/projects.example.json` to `server/projects.json` and fill it in:
   - `public_url` is your PC's Tailscale HTTPS name. Find it with `tailscale status` or in the Tailscale
     admin console; it looks like `https://your-pc.your-tailnet.ts.net`.
   - For each project, set `root` to the project folder, `inbox` to where drops should land and,
     optionally, `builds` to the folder holding its APKs.
4. Publish the server on your tailnet. You only do this once; it survives reboots:
   ```powershell
   tailscale serve --bg 4545
   ```
5. Start the server at every logon:
   ```powershell
   powershell -ExecutionPolicy Bypass -File C:\Binocucom\server\scripts\install_task.ps1
   ```
6. Optional voice transcription. This downloads about 2.7 GB:
   ```powershell
   powershell -ExecutionPolicy Bypass -File C:\Binocucom\server\scripts\setup_voice.ps1
   ```

## Pair the phone

1. Install the APK from the [Releases](../../releases) page, or build it yourself (see below).
2. On the PC, show the pairing QR. It opens in your browser and deletes itself after 2 minutes:
   ```powershell
   %LOCALAPPDATA%\BinocucomBuild\venv\Scripts\python.exe -m binocucom.token_cli pair
   ```
   Run it from `C:\Binocucom\server`. `server/scripts/make_pair_shortcut.ps1` makes a desktop shortcut for it.
3. In the app: **Settings > Pair with PC**, then scan.

A paired phone can pair another phone with **Settings > Show pairing QR**.

### Useful server commands

Run these from `C:\Binocucom\server` with the venv's python, as `python -m binocucom.token_cli <command>`:

| Command | What it does |
|---|---|
| `remote-off` / `remote-on` | Kill switch for the phone trackpad and keyboard |
| `rotate` | New token; every phone has to pair again |
| `qr` | Pairing QR in the terminal instead of the browser |

## Build the app

You need Android Studio, or JDK 17 plus the Android SDK. Opening `app/` in Android Studio sets up the SDK
path for you. From the command line, point `ANDROID_HOME` at the SDK first:

```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
cd app
.\gradlew assembleDebug
```

Build output is kept outside the repo, in `%LOCALAPPDATA%\BinocucomBuild\build` (`~/BinocucomBuild/build`
on Linux and macOS). The APK lands in `BinocucomBuild\build\app\outputs\apk\debug\`.

## Tests

```powershell
cd server
%LOCALAPPDATA%\BinocucomBuild\venv\Scripts\python.exe -m pytest
cd ..\app
.\gradlew testDebugUnitTest
```

## Docs

- `server/API.md`: every endpoint, error code and WebSocket close code.
- `art/ART.md`: where the icon and background art come from.

## License

MIT. See [LICENSE](LICENSE). The app icon art is covered separately in `art/ART.md`.

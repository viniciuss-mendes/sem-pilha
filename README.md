# Sem Pilha

A TV remote for Android phones, over Wi-Fi. The name is Portuguese for "no batteries": it was born when a remote ran out of them.

[Português](README.pt-BR.md)

<p>
  <img src="docs/controle.png" alt="The remote: power, volume, channel, a round directional pad with OK, and app shortcuts" width="270">
  <img src="docs/conectar.png" alt="The connection screen asking for the code shown on the TV" width="270">
</p>

- Finds the TV on the network and connects by itself; the first time, you type the code the TV shows.
- Power, volume, channels, directional pad, back, home, options and playback controls.
- Shortcuts to Netflix, YouTube, Prime Video, Disney+, Globoplay and Spotify.
- No account, no ads and no server: the phone talks straight to the TV.
- Plain Java, no external libraries. The only permission is internet access.

The interface is in Portuguese.

## Install

Requires Android 8.0 or newer. Download `sem-pilha.apk` from the [latest release](https://github.com/viniciuss-mendes/sem-pilha/releases/latest) and follow the [step by step](docs/INSTALAR.md) (in Portuguese).

## Supported TVs

| TV | Protocol | Status |
| --- | --- | --- |
| Philips with Google TV | Android TV Remote v2 (ports 6466 and 6467) | tested on a 65" TV |
| Other brands with Google TV or Android TV | Android TV Remote v2 | should work, not tested |
| Philips Android TV from 2016 on | JointSpace v6 (port 1926, with PIN) | tested only with a simulator |
| Philips before 2015 | JointSpace v1 (port 1925) | tested only with a simulator |

The protocol is detected automatically.

## Limits

- The phone and the TV must be on the same network.
- Turning the TV on depends on it staying on Wi-Fi while in standby. For models that switch the network off, enter the MAC address in the settings and enable wake on network on the TV.
- A shortcut only opens an app that is installed on the TV.

## Build

No Gradle. With JDK 17 in `JAVA_HOME` and the Android SDK (platform 34 and build-tools 36.0.0) in `ANDROID_HOME`:

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1
```

The APK is written to `build/sem-pilha.apk`. The first run creates a signing key in `%USERPROFILE%\.sempilha`; keep it, because updates must be signed with the same key.

## Code

| File | Role |
| --- | --- |
| `src/app/sempilha/MainActivity.java` | screens, network search and pairing |
| `src/app/sempilha/DpadView.java` | round directional pad |
| `src/app/sempilha/TvClient.java` | detection and commands, including JointSpace v1 and v6 |
| `src/app/sempilha/AtvRemote.java` | Android TV Remote v2 |

## Privacy

Nothing leaves your network. The app keeps the TV address and the pairing key on the phone.

## License

[MIT](LICENSE)

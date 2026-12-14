# SyncMusic

Listen to the same song together on up to **15 phones** — completely offline.
One person is the **Host** and picks the song; everyone else joins as a
**Listener**. The song is copied to every phone over the local network, then
all phones start playing at the same moment and stay in sync.

No internet, no accounts, no servers. Works with a phone hotspot or home Wi-Fi.

## How to use

1. **Host:** open SyncMusic → **Create Party** → turn on your phone hotspot
   (there is a button that opens the hotspot settings) → **Pick a song**.
2. **Listeners:** connect to the Host's hotspot like normal Wi-Fi, open
   SyncMusic → **Join Party** → tap the party when it appears.
   - The party is found automatically over Wi-Fi (mDNS) and Bluetooth LE.
   - Or scan the QR code on the Host's screen with the phone camera.
   - Or type the Host IP + party code shown on the Host's screen.
3. The song downloads to each Listener (watch the slots on the Host screen:
   Connected → Downloading → green **Ready**).
4. Host presses **Play** — every phone starts together. Host controls
   Pause and seek for everyone; each person controls their own volume and a
   fine-tune sync offset slider.
5. The Host can send lyric/note cards that pop up on every screen at a
   chosen second of the song.

### Good to know

- Bluetooth only helps phones *find* the party. The music travels over the
  hotspot/Wi-Fi, because Bluetooth is far too slow to send a song to 15 phones.
- Many phone hotspots allow only 8–10 connected people. For a full 15, use
  home Wi-Fi or a small travel router.
- A song a Listener already downloaded is reused instantly next time.
- Someone who joins late starts at the current position of the song.

## How it works (technical)

- Host runs a TCP server (port 47821) for control messages and file transfer,
  and a UDP responder (port 47822) for clock synchronisation.
- Discovery: mDNS/NSD (`_syncmusic._tcp`, party code in a TXT record) and
  Bluetooth LE advertising/scanning (party IP/port/code in the advertisement).
- The audio file is transferred once, verified with SHA-256, and cached.
  Playback is scheduled at a shared host-clock timestamp; listeners estimate
  the clock offset from UDP ping/pong (median of low-RTT samples) and correct
  drift by nudging playback speed (0.99×/1.01×) or seeking if far off.
- Plain Android Views UI with custom animated views (radar, equalizer),
  MediaPlayer playback, foreground service so music continues with screen off.
- English UI, dark theme, minSdk 26, targetSdk 35.

## Build

This project currently builds without Gradle, using a small Python script
(aapt2 → kotlinc → d8 → zipalign → apksigner):

```bash
python3 build.py        # run unit tests, then build the APK
python3 build.py test   # unit tests only
python3 build.py apk    # APK only
```

Requirements: JDK 21, Android SDK build-tools 35, Kotlin compiler, and a
signing keystore. Paths at the top of `build.py` point at the maintainer's
local toolchain — adjust them for your machine. The keystore and its password
are **not** in this repository.

> Note: a Gradle/Android Studio project and an AAB (Android App Bundle) build
> are planned before Play Store release; the current script produces a signed
> APK for direct installation/testing.

## Privacy

SyncMusic collects no data and talks to no internet servers. See
[PRIVACY.md](PRIVACY.md).

## License

MIT — see [LICENSE](LICENSE). *(Draft choice by the maintainer's assistant;
confirm before publishing.)*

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
- English UI, light neumorphism (soft UI) design: off-white background, soft-shadow
  rounded cards, colourful gradient tiles with soft coloured glows, bottom
  navigation bar (Home / Party / Player / Lyrics) with swipe/slide pages —
  no long scrolling. minSdk 26, targetSdk 35.
- Version 0.3.0: page-based UI redesign with bottom navigation.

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

## Version 0.4.0
- Stutter fix: song fully downloads + loads on every phone before Play
  (host waits for everyone Ready, or forces play), gentle inaudible drift
  correction, seek-complete start, 2.5s scheduled pre-roll so all phones
  start the same second. "In sync ✓" status on the Player page.
- Amplifier (Sound Amplifier style, per phone): sound boost up to +15 dB,
  bass/treble fine-tuning, surround, presets Normal/Concert/Conversation/
  Bass/Clear/Party Loud.
- Max performance: low-latency Wi-Fi lock, 5 GHz hotspot tip, BLE high
  TX power + low-latency scan/advertise on all PHYs, large socket buffers.
- Media notification (song, Play/Pause for host, Leave), true background
  playback (foreground mediaPlayback service), home-screen widget.

## Version 0.4.1
- Timing Balance (early/late fix): each phone automatically measures its
  own audio output delay (speaker/wired/Bluetooth route + hardware buffer,
  refined from the player render timestamp while playing) and runs ahead by
  that amount, so the *heard* sound lines up on every phone — not just the
  player position. Re-measured on join, periodically, and when the output
  route changes (headphones/Bluetooth connected mid-song auto-rebalances).
- Player page "Timing Balance" card (host and listener): Auto balance
  toggle (ON by default), live readout (route delay, manual value, total
  shift, clock-sync ±ms), manual slider -500..+500 ms with
  "Sounds early / Sounds late" ±10 ms buttons and Reset, persisted.
- Stronger clock sync: 40 samples, outlier rejection, 1s continuous
  refinement during playback; listeners report timing health, host slots
  show ±ms jitter and the host can tap a friend's slot to nudge their
  balance ±10 ms remotely.

## Version 0.4.2
- Fullscreen/insets fix: targetSdk 35 forces edge-to-edge drawing, so the
  header was sliding under the status bar (battery/charging icons over the
  app) and the bottom navigation under the system navigation bar. The root
  view now pads itself by the status-bar / navigation-bar / display-cutout
  insets (and lifts above the keyboard) on every page and in the QR scanner,
  API 26+ through current Android, gesture or 3-button navigation. Bar
  colours match the app background; no content hides under the system bars.

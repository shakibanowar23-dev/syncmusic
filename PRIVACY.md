# SyncMusic Privacy Policy

*Draft — last updated 14 December 2026. Host this page at a public URL and
link it from the Play Store listing before publishing.*

SyncMusic is an offline app for listening to the same song together on
nearby phones. It is designed to collect nothing.

## Data we collect

**None.** SyncMusic has no accounts, no analytics, no advertising, and no
internet servers. The app never sends your data to us or to any third party.

## What happens on your local network

- When you create a party, your phone shares the song you picked, your party
  code, and playback commands (play/pause/seek, lyric cards) with the phones
  that join your party over your hotspot or Wi-Fi.
- When you join a party, your phone sends the display name you typed (by
  default your phone model) to the Host so it can show who joined, and
  downloads the song from the Host. Downloaded songs are cached in the app's
  private storage on your phone so they do not need to download again.
- To help nearby phones find a party, the app advertises and scans for the
  party's local IP address, port, and party code using Wi-Fi (mDNS) and
  Bluetooth LE. This stays within radio range of your phone.
- Anyone who is on the same hotspot/Wi-Fi and has the party code (or scans
  the QR code, or taps the discovered party) can join and receive the song.
  Protect your hotspot with a password if you do not want strangers to join.

## Permissions and why they are needed

- **Nearby Wi-Fi devices / Wi-Fi state / multicast** — find the Host party on
  the local network.
- **Bluetooth scan/advertise/connect** — find or announce a nearby party.
  Music itself is transferred over Wi-Fi, not Bluetooth.
- **Notifications** — show that a party session is running.
- **Foreground service / wake lock** — keep the music playing in sync with
  the screen off.
- **Location (Android 11 and older only)** — required by old Android versions
  for Bluetooth scanning; SyncMusic does not use your location.

## Children

SyncMusic does not collect data from anyone, including children.

## Contact

Questions: *(add a contact email before publishing)*.

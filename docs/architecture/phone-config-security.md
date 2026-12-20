# Configure from phone: design and threat model

Typing on a TV is slow, so Fetch serves small web pages from the TV that a phone opens by
scanning a QR code. This note covers what those pages can do and how they are protected.

## Pages

**Settings → Configure from phone** shows one QR code for the phone hub
(`core/server/PhoneHubServer.kt`, owned by `PhoneHubController`). Its landing page links to:

- **Remote and keyboard**: D-pad, OK, Back, play/pause, rewind and fast-forward. Text typed on
  the phone goes into the focused text field on the TV, and "Search on TV" opens search with
  the query. Commands go through `RemoteCommandBus` to `MainActivity`, which turns them into
  key events in Fetch's own window. Nothing is injected into other apps, and no accessibility
  or system permission is used.
- **Accounts**: the MDBList API key, Trakt and Simkl sign-in (the phone shows the device code; the TV finishes
  signing in) and Jellyfin/Emby sign-in.
- **Stream ranking**: the `StreamRankingRules` used by Best match.
- **Stream badges and custom posters**: the existing pages, served under `/badges/` and
  `/posters/`.
- **Move a profile**: saves a profile as a JSON file (name and avatar, synced settings, library,
  watched items and progress) and adds such a file from another TV as a new profile
  (`core/profile/ProfileTransfer.kt`). Credentials, PINs and parental limits are never in the
  file, and device-only settings stay behind.

Addons, catalog order, collections and plugin repositories keep their own QR code on their TV
screen. Those changes decide what the TV loads, so each one is confirmed on the TV before it
is applied.

**Configure** on an addon card (or installing an addon whose manifest says
`configurationRequired`) shows two QR codes: the addon's own `/configure` page, and a
one-page "Send to TV" server (`core/server/AddonConfigureServer.kt`, same pairing and LAN
rules) where the phone pastes the configured install link. The link is shown on the TV and
installed only after it is confirmed there; it replaces the addon being configured in place.

**Apple TV.** Settings › Configure from phone on the Apple TV (#1631) serves one smaller page
from `tvos/Fetch/PhoneSetupServer.swift` (Network.framework, ports 8095 to 8104) while that
screen is open: the open profile's addons (each one sent from the phone is installed only once
it is accepted on the Apple TV; removing one is done at once) and a whole-device backup and
restore. Its access rules are this page's: local network only, and the QR code's one-time token
buys the first phone a session cookie (`PhoneSetupGuard`, a port of `PairingGuard`). Changes are
refused while the open profile has parental limits. The backup is the TV's `fetch-backup` file
(`shared/.../data/backup/TvBackupFormat.kt` writes and reads it for the Apple TV), so one made on
either restores on the other; like the TV's, it carries no sign-ins, API keys or PINs, leaves a
profile with a PIN out unless its PIN (or the main profile's) is given, and carries addon links
only when asked.

## Threat model

**Protected against**

- *Other devices on the same network* (housemates, guests, a compromised smart plug) reading
  or changing settings. Every server needs pairing: the QR code carries a random 128-bit
  one-time token (`?pair=…`). The first phone that opens it gets a random session cookie
  (`HttpOnly`, `SameSite=Strict`) and the token is spent. Requests without that cookie are
  refused. Scanning a spent code shows an error; reopening the screen on the TV makes a new
  server with a new code (`PairingGuard`).
- *Requests from outside the local network*, for example through a port forward or UPnP
  mapping. Servers only answer clients with loopback, link-local, private (RFC 1918), IPv6
  unique-local or carrier-grade NAT (100.64.0.0/10) addresses.
- *A web page in the phone's browser making requests to the TV* (cross-site request forgery
  and DNS rebinding). The session cookie is `SameSite=Strict` and never leaves the TV's
  origin, so other sites can't send it.
- *Long-lived exposure.* Servers run only while their TV screen is open. The hub keeps
  running after its screen closes only when a phone has paired, so the remote keeps working,
  and it stops after 10 minutes without requests.
- *Secrets leaking back out.* Account status only reports whether a key or sign-in exists;
  saved keys, tokens and passwords are never returned to the phone. A profile file leaves out
  the same keys the settings sync leaves out, and a profile with a PIN can't be saved from the
  phone until its PIN is removed on the TV.
- *Children changing restricted profiles.* On a profile with parental limits, the hub screen
  needs the parent PIN, and account, ranking and profile file changes from the phone are refused
  unless the TV was unlocked in the last few minutes.

**Not protected against**

- *Someone who can watch the network traffic.* The pages use plain HTTP on the LAN, because a
  TV can't get a certificate a phone would trust. Wi-Fi encryption is the protection here. Keys
  typed on the phone travel to the TV unencrypted inside the local network.
- *Someone who can see the TV screen while the code is unused.* Anyone who scans the QR code
  first pairs. The TV shows how many phones are connected; close the screen to end access.
- *A compromised phone that has already paired.* It has the same access as the owner until the
  server stops.

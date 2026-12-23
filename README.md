# Parking Messenger

When you park the shared car, your Android phone notices the car's Bluetooth turning off, saves the spot,
waits a few minutes (in case it was just a short stop), then a WhatsApp goes to Dad **from your own number**:
a Hebrew line with the street and time, followed by a location pin.

Same design language as the AC Notification app (obsidian glass, floating nav), with an emerald accent.

## How it works

```
Car Bluetooth off ──► Android app (saves spot, notification: "Send now / Don't send")
                         │  after the wait (default 3 min; cancelled if the car reconnects)
                         ▼
                      https://<your-parking-domain>  (its own ngrok, second free account)
                         ▼
                      PC service (server/) ── WhatsApp linked device ──► Dad
```

- `android/`: native Kotlin shell + HTML/Tailwind UI in a WebView (`app/src/main/assets/index.html`), like the AC app.
  - Main page: map with each car's last spot, status per car, parking history, a reserved card for Dad's parkings.
  - Settings: auto-send pause switch, cars (Bluetooth + who gets told), people (from contacts), wait time,
    message template, PC server + WhatsApp link, test message, permissions, phone colors.
- `server/`: Node service using Baileys (WhatsApp Web protocol). Runs hidden at Windows login, starts its own ngrok
  with its own account and config. It never touches the AC server or its tunnel.

## One-time setup

### 1. PC service
1. Sign up for a **second free ngrok account** (another email). Since your free account allows one tunnel at a time
   and the AC server uses yours, this one needs its own. In its dashboard:
   - copy the **authtoken** (Getting Started → Your Authtoken)
   - claim the **free static domain** (Domains)
2. In `server/`, run `npm install` once, then `npm start` once. This creates `config.json`; stop it with Ctrl-C.
3. Put the authtoken and domain into `server/config.json` → `ngrok.authtoken` / `ngrok.domain`.
4. Make it start with Windows (and start it now). From an **admin** PowerShell (Windows only lets admins
   create scheduled tasks):
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\server\install-startup.ps1
   ```
   This adds a scheduled task that starts the server at login and checks every 3 minutes, bringing it back if it
   crashed or never started. (A plain startup entry isn't enough: Windows sometimes skips those at login.)
5. `npm run info` (in `server/`) prints the **server address** and **secret key** for the app.

Logs: `server/logs/server.log`. To stop and remove it from startup: `server\uninstall-startup.ps1` (also from an admin PowerShell, since the
task's processes run with admin rights).

### 2. Phone app
1. Build: `cd android` then `.\gradlew.bat assembleDebug` → `android/app/build/outputs/apk/debug/app-debug.apk`; install it.
2. Settings → **Permissions**: allow all five (location "Allow all the time" matters: parking happens with the app closed).
3. Settings → **PC server**: paste address + secret key → Save & test → **Link** WhatsApp → type the code in
   WhatsApp → Linked devices → Link with phone number instead.
4. Settings → **People** → From contacts → pick Dad.
5. Settings → **Car** → name it (the name goes into the message), pick the car's Bluetooth, tick Dad.
6. Settings → **Send test message** to check the whole chain.

## Updates

The app checks this repo's latest GitHub release when it opens (at most once an hour). If it's newer than
the installed version, a banner offers **Update** (downloads the APK in the browser) or **Later**.

To ship a new version:
1. Raise `versionName` (and `versionCode`) in `android/app/build.gradle.kts`.
2. Build: `cd android` then `.\gradlew.bat assembleDebug`.
3. Copy `android/app/build/outputs/apk/debug/app-debug.apk` to `parking-messenger.apk`, then
   `gh release create v<version> parking-messenger.apk`.

Build on the same PC each time: Android only installs an update signed with the same key as the installed app.

## Message template

Default: `🚗 חניתי את {car} ב{address}\n🕒 {time}`. Placeholders: `{car}` `{address}` `{time}` `{date}`.

**What gets sent** (Settings → Sending):
- **Text + pin** (default): the text, then a location pin labelled with the car's name.
- **Pin only**: just the pin, labelled with the car's name and the street.
- **One message**: a single pin with the text written on it (the street is added under it if the text doesn't
  already have `{address}`).

If the phone couldn't get a location, the text is sent on its own whatever the choice.

## Notes and limits

- WhatsApp linked-device libraries are unofficial. At this volume (a few messages a day) the risk is small,
  but WhatsApp could flag the link. Unlinking from the phone's Linked devices page stops it at once.
- The PC has to be on for messages to go out. If it's off, the card shows "PC offline · retrying" and the phone
  keeps retrying (1, 2, 3… min apart) for 2 hours, so the message goes out by itself once the PC is back. After
  that it marks the parking "Not sent"; "Retry" is on the notification.
- The wait runs on Android's WorkManager. On aggressive battery savers a message can come a bit late; "Unrestricted
  battery" helps.

## Later: Dad's parkings (iPhone)

Plan: an iOS Shortcuts automation on his iPhone ("When disconnected from the car's Bluetooth/CarPlay → get
location → post to this server"), set to run without asking, so he never has to touch it. The server then
WhatsApps you, and the app's "Dad's parkings" card fills in. Not built yet.

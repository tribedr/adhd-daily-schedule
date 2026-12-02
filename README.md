# Daily Living — ADHD Interactive Schedule App

A mobile-first ADHD daily living schedule built for home life and personal care — available as a **native Android `.apk`**, an **installable iPhone Home Screen app (PWA)**, a **Capacitor iOS Xcode project**, and a **Portainer Docker container**.

## Install on Android (`.apk` with Native Lock-Screen Notifications)

1. Download **`DailyLiving-Android.apk`** from the [Latest Release](https://github.com/tribedr/adhd-daily-schedule/releases/tag/app-latest).
2. Tap the downloaded `.apk` on your Android phone (allow *"Install unknown apps"* if prompted).
3. Open **Daily Living**, tap the **Alerts** tab, and tap **Enable Live Browser / Phone Notifications** — tasks, 5-minute heads-ups, and timers will now notify you even when your phone is locked.

## Install on iPhone (iOS)

### Option A: Instant Home Screen App (Free, No Mac Required)
1. Open **https://tribedr.github.io/adhd-daily-schedule/** in **Safari** on your iPhone.
2. Tap **Share** (square with up arrow) → **Add to Home Screen** → **Add**.
3. Open **Daily Living** from your Home Screen. Use **Phone Calendar (.ics)** inside the Alerts tab for guaranteed lock-screen reminders.

### Option B: Build Native iOS App with Xcode (Mac)
```bash
npm install
npx cap sync ios
npx cap open ios
```
Then press **Run** in Xcode to install onto your iPhone with native `LocalNotifications`.

## Self-Host in Portainer

1. Open **Portainer** → **Stacks** → **Add stack** → **Repository**.
2. Paste `https://github.com/tribedr/adhd-daily-schedule` (Compose path: `docker-compose.yml`).
3. Click **Deploy the stack** and open `http://<your-server-ip>:8085`.

# Agnigarh Auto-Login (Android)

Keeps you logged in to the IIT Guwahati Agnigarh captive portal
(`https://agnigarh.iitg.ac.in:1442`). Android 7.0 and newer.

Developed by **Himangshu Kalita**, Department of Mechanical Engineering, IIT Guwahati.

## Features
- Saves username/password (encrypted with the Android Keystore)
- Logs in automatically and refreshes the session before the 1200 s timeout
- Live countdown on screen **and** in the notification
- Re-logs in when the session drops or Wi-Fi reconnects
- Always sends portal traffic over Wi-Fi, even if Android switched to mobile data
- Refresh now / Logout–Login / Settings / About / Exit
- Optional start when the phone starts

## Add the IITG logo (optional)
Put the logo PNG at `app/src/main/assets/iitg_logo.png` before building.
Without it the app works, just with no logo.

## Build the APK

### Option A – Android Studio (on your PC)
1. Install Android Studio and open this `AgnigarhAndroid` folder (File → Open).
2. Let it finish "Gradle sync" (first time downloads a few hundred MB).
   If it offers to upgrade the Android Gradle Plugin, accept.
3. Menu **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
4. Click **locate** in the popup: `app/build/outputs/apk/debug/app-debug.apk`.

### Option B – GitHub (no Android Studio needed)
1. Create a new GitHub repository and upload everything in this folder
   (including the hidden `.github` folder).
2. Open the **Actions** tab → *Build APK* runs automatically (or click *Run workflow*).
3. When it's green, open the run and download **AgnigarhLogin-apk** (a zip with the APK).

## Install on the phone
Copy the APK to the phone, open it, and allow "Install unknown apps" when asked.

## First run
1. Enter username + password → **Save & start**.
2. Allow notifications, and choose **Allow** when asked to ignore battery
   optimisation (otherwise Android may stop the timer in the background).
3. On Xiaomi/Realme/Oppo/Vivo/Samsung also set the app's battery mode to
   *No restrictions* / enable *Autostart* in phone settings.

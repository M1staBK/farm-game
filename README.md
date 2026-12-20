# Alien Farm Pals

A tiny single-file Android game: plant alien crops, wait, harvest, level up and unlock new crops.
No libraries, no image or sound assets.

## Get the APK (no Android Studio needed)
1. Create a new GitHub repo and push this folder to it.
2. Open the **Actions** tab, then the latest **Build APK** run.
3. Download the **AlienFarmPals-debug-apk** artifact, unzip it, and copy `app-debug.apk` to your phone.
4. Open it on the phone (allow "install from unknown sources" if asked).

## Build locally
Needs JDK 17, the Android SDK and Gradle 8.7:

    gradle assembleDebug

The APK lands in `app/build/outputs/apk/debug/`.

## Tweak the game
Crop stats (cost, sell price, XP, grow time, unlock level) are in the `CROPS` list at the top of
`app/src/main/kotlin/com/alienfarm/MainActivity.kt`.

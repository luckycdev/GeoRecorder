# GeoRecorder

An Android app that records an MP4 video and a synchronized CSV log of GPS position, altitude, compass heading, yaw, pitch, roll and light level.

Needs Android 8.0+.

## Where recordings are saved

`Documents/GeoRecorder/Recordings/Recording_<date>_<time>/` containing `video.mp4`, `telemetry.csv` and `metadata.json`. "Save to Downloads" copies zips and files to `Downloads/GeoRecorder/`.

## Build

Needs JDK 17 and the Android SDK (platform 35).

```bash
./gradlew :app:assembleDebug
```

For a signed release, create a key and a `keystore.properties` file in the project root (both are git-ignored):

```bash
keytool -genkeypair -keystore georecorder-release.jks -alias georecorder -keyalg RSA -keysize 2048 -validity 10000
```

```properties
storeFile=../georecorder-release.jks
storePassword=YOUR_PASSWORD
keyAlias=georecorder
keyPassword=YOUR_PASSWORD
```

```bash
./gradlew :app:assembleRelease
```

The APK is in `app/build/outputs/apk/<debug|release>/`. Keep a backup of the key: updates only install over an existing version if they use the same key.

## Renaming

The app name, version and GitHub link are set at the top of `app/build.gradle.kts`:

```kotlin
val appName = "GeoRecorder"
val appVersion = "1.0"
val githubUrl = "https://github.com/luckycdev/GeoRecorder"
```

Bump `versionCode` in the same file for each release.

## Updates

The app checks the GitHub releases of `githubUrl`. To publish an update, build a signed release and attach the `.apk` to a release tagged `v<version>` (for example `v1.2` or `v1.3-beta1`). Beta tags are only offered to people already on a beta.

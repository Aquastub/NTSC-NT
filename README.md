# NTSC-NT 2.0.0

NTSC-NT is a standalone Android VHS camera application built from the NTSC and NTSCRT processing engines.

## Project

The Android application source lives directly in this repository. Open the repository root in Android Studio.

- Application ID: `com.aquastub.ntscnt`
- Version: `2.0.0` (version code 13)
- Android minimum SDK: 29
- Target / compile SDK: 34
- Native ABI: ARM64

## Build

The GitHub Actions workflow builds the bundled NTSC engine and the NTSCRT 0.30.3 JNI bridge, then assembles the APK from this project root.

The NTSCRT engine source and its pinned shader dependencies are fetched at build time. The Android JNI bridge and all NTSC-NT application code are stored in this repository.

The only published build artifact is `NTSC-NT-2.0.0.apk`.

The GitHub Actions build is triggered by changes to the app, native engine, Gradle configuration, or this README.

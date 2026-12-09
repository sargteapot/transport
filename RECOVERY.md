# FW Driver — development recovery
Recovered 2026-12-09 from main at b8c19e3352371496f988edb3519e73107939a8ae.

## Baseline
- Android Kotlin / Jetpack Compose; application ID nz.co.fordwalls.transportercam.
- Current published APK v1.4.6, versionCode 10; release/fw-driver-update.json is the live update manifest.
- Gradle wrapper 9.4.1, Java daemon 21, compile SDK 36.1, target 36, min 26.
- Firebase Auth, Firestore, Functions and Storage; Room, WorkManager, CameraX, ML Kit.
- Preserve tenant isolation, durable pending jobs and evidence, pre-start requirements and existing app data.
- Portal: https://portal.fordwalls.co.nz
- Portal archive and roadmap: https://drive.google.com/drive/folders/1VJgK0R0C6bT2mJrT5KvS_3UG35cEZftl

## Recovery gates
1. Build and run the existing unit tests on the isolated recovery branch. Debug output is for testing only, not an update to the current app.
2. Investigate the reported crash following the Android OS update using a reproducible launch and logcat trace. Cause not yet established.
3. Owner authorized a fresh release identity. New PKCS12 key generated and verified in a private Drive vault. Exact location is in the private handover, never in this public repository. Fresh install required after exporting/syncing local data. Certificate SHA-256: 79:7D:1B:09:B3:7D:1E:8A:8B:40:57:5B:9D:06:94:FB:92:79:23:69:1C:AF:BF:6A:67:8E:07:44:C4:24:0D:81.
4. Test existing data migration, login/company switching, pre-start, offline pickup/delivery, checklist, signature/photo upload and reconnect without loss or cross-tenant exposure. Verify portal evidence.
5. Publish only after the build, signing and device checks; update APK, checksum and manifest together. Do not change the current published manifest during recovery.

## Backlog
- Last successful sync timestamp and consistent item states.
- Safe cache resync that cannot discard pending work.
- Conflict resolution protecting newer dispatcher changes.
- Android startup compatibility investigation.

## Security candidate (1.4.7, not released)
- Explicitly disallow cleartext network traffic, disable Android backup/transfer of private app data, limit update manifest size and reject manifest redirects and malformed HTTPS URLs, restrict verbose diagnostic logs to debug builds.
- Configure signing using environment variables FW_DRIVER_KEYSTORE (absolute path), FW_DRIVER_KEYSTORE_PASSWORD, optional FW_DRIVER_KEY_ALIAS (defaults to fw-driver-release). Never commit credentials or expose them in logs. An unsigned release is not publishable; verify the certificate and APK with apksigner before updating the live manifest. GitHub Actions secrets are not configured yet.
- Audit Firebase server-side rules, auth and rate limiting against the deployed environment separately. Key rotation is not a Firebase credential rotation.

## Branding update
- Added the approved red/black FW Driver product artwork from the brand library. Square centre crop, resized to 512 px without changing artwork. Launcher adaptive layers and login screen use it. Custom themed monochrome icon not supplied; check launcher masks on device before release.
- Previous security build passed automated debug compilation and unit tests. Owner reports the earlier OS-related crash is no longer occurring; retain launch smoke test as a release gate.

## Pre-login updates
- Company selection and driver sign-in now expose a persistent app update footer with installed version, update availability and the existing verified download/install flow. It uses the same updater as Settings, without requiring company selection, credentials or pre-start completion. Driver authentication and data access remain unchanged. Login content scrolls on small screens. Device smoke test: cold launch signed out; check, download and install a newer same-key APK; confirm no driver information is exposed, and sign in normally afterwards.

## Production workflow
- Latest pre-login update/branding/security debug build and unit tests passed (run 48193668330).
- Manual production workflow .github/workflows/production.yml builds the release APK, verifies the expected certificate and version, publishes the APK and updates the live manifest. Requires repository Actions secrets FW_DRIVER_KEYSTORE_B64 and FW_DRIVER_KEYSTORE_PASSWORD, configured by the owner; never place either in source. The release is not published until this workflow succeeds.

- Replacement release key generated before first publication because the earlier password attachment became unavailable. Previous unpublished key is superseded. Use only the new certificate; owner must replace both Actions secrets if previously populated.

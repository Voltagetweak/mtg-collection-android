# MTG Collection Manager 0.2 — Android alpha 1

A separate native Android client for the existing personal MTG Collection Manager. The working 0.1 website is not changed. No database migrations, schema changes, administrative keys or additional accounts are required. Uses the same RLS-protected `mtg_decks` table and `mtg_patch` RPC, and the existing verified TOTP account.

## Status

Source candidate only. Java syntax, XML and YAML parsing were checked; the actual Android Gradle build, JUnit tests, lint, release signing and device tests have not run yet. Do not treat this as a verified installable APK. The app is intentionally an alpha. Back up the existing web collection before testing writes.

## Features in the source

- Native Android UI, deck selector, owned/missing filters and search.
- Existing email/password + verified authenticator login; no signup or new TOTP enrollment in the Android alpha.
- Cloud reads and individual ownership, purchase price and printing updates via the existing RPC. Polls when the app is in the foreground, and can refresh manually.
- Exact Scryfall printings, artwork, EU market estimates and EUR/NOK conversion; unavailable prices remain unpriced. Commander color identity determines the online theme.
- Import exact Forge `.dck` files and compatible full-deck JSON backups; export a full-deck JSON backup.
- On-device ML Kit OCR, launched through Android's system camera. Card-name matches are suggestions only; the user must confirm the card and choose the exact printing manually. Photos are placed in a private temporary cache and removed after recognition or next app launch. No photo-upload code is included.
- Optional encrypted, timestamped offline snapshot, read-only, without artwork/prices. Unlocking or saving requires a strong Android biometric. Offline access locks when backgrounded. Online authentication still requires the existing password and authenticator; login tokens live in process memory, not files. Fingerprint-based persistent online login is not implemented.

## Build and signing

Minimum Android 11 (API 30). Android SDK 35, JDK 17, Gradle 8.9, AGP 8.7.3. The project intentionally contains no personal deck data, login details, authenticator secrets, secret/service-role keys or signing keystores. The existing Supabase project URL is public client configuration. Set only the `MTG_PUBLIC_KEY` repository variable (the `sb_publishable_...` key) for the GitHub Actions build. This key is not a database password; database RLS is still the access control. Never supply a Supabase secret key or a service-role key.

Create a separate repository named `mtg-collection-android`, and upload the files from this source ZIP (including `.github/workflows/android.yml`). Do not upload the ZIP to the existing 0.1 website repository. For a public repository, standard GitHub-hosted Actions runners are normally free; artifact storage/retention is subject to GitHub limits. Confirm billing before using any nonstandard runners.

The workflow builds and uploads an **unsigned** release APK only if unit tests and Android lint pass. It does not install or publish the app. Locally, after installing Android Studio/SDK and Gradle 8.9, the equivalent command is `gradle --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleRelease` with `MTG_PUBLIC_KEY` defined in the environment. The user must create and retain their own signing key and sign the release with Android build-tools `apksigner` (align the unsigned APK first with `zipalign` and verify the result with `apksigner verify --verbose --print-certs`). Keep the keystore and its passwords off GitHub and out of chat. A stable key is essential for future direct APK updates. Never install an unsigned APK or disable Play Protect. Follow Android's current developer-verification and sideload requirements for your device/region.

## Security and limitations

- HTTPS only. Supabase bearer tokens are sent only to the configured Supabase hostname. No service-role key, no RLS changes and no stored login credentials. Existing database MFA and ownership restrictions continue to apply.
- Android application backup is disabled. Offline snapshot uses AES-GCM and a biometric-gated key in Android Keystore. An offline snapshot is deliberately a point-in-time copy and cannot be revoked remotely; delete it from the login screen when no longer needed. Biometric changes can invalidate the encryption key. Backups exported by the user are ordinary JSON and should be kept private.
- App-defined permissions: internet, use biometrics. Camera capture is delegated to the system camera; no location, contacts or microphone permission is requested by app source. Inspect the merged release manifest and dependencies before installing. ML Kit may have its own diagnostics behavior; no application analytics SDK was added.
- The online app may remain logged in while its process is running; sign out before handing an unlocked phone to anyone. No persistent online biometric unlock or offline edits yet. Android process death may require signing in again.
- This first native UI uses a compact card list, not the full web gallery. It does not yet include all web controls (e.g. separate owned valuation, sorting, shopping-list export, bulk progress restore). The existing web app remains the full-featured fallback.
- Network errors may require repeating a change; the interface reports a failed save and does not optimistically mark it as synced. Two devices editing the exact same field still have last-write-wins semantics. Test this with noncritical changes before relying on it.

## Acceptance checklist before real use

1. Gradle build, tests and lint pass; inspect merged manifest and release dependencies.
2. Sign release APK locally, verify certificate fingerprint, install only the signed APK. Retain Play Protect and disable temporary installer permission after installation.
3. Verify login with the current account and its authenticator. Confirm failed passwords/MFA cannot open decks; no private data is accessible without AAL2.
4. Verify existing deck count and card printings without reimporting; export a backup first.
5. Change a noncritical card ownership field, verify web app updates; reverse the change on the web app and verify native app refreshes. Test two distinct field updates across devices.
6. Check price coverage, art, currency, deck-switch themes, import/export using a disposable deck.
7. Scan multiple real cards; confirm wrong/ambiguous OCR never changes the collection automatically. Verify temporary photo cleanup.
8. Save encrypted offline copy; enable airplane mode, reopen app, authenticate with fingerprint, inspect read-only snapshot, background and reopen to verify lock, and delete snapshot. Test error recovery and update installation with same signature.

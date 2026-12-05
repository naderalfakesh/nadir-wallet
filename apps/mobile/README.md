# Nadir Wallet mobile app

The React Native client of the Nadir Wallet monorepo: Expo SDK 58, React
Native 0.88, expo-router, TypeScript. The project pitch, security model, and
architecture live in the [root README](../../README.md) and [`docs/`](../../docs).

## Running it

Install from the repo root, start the API, then start Metro here:

```sh
pnpm install
pnpm dev:api
pnpm --filter @nadir-wallet/mobile start
```

The app talks to the API at `EXPO_PUBLIC_API_URL` (defaults to
`http://localhost:8787`). On a physical device set it to your machine's LAN
address in `apps/mobile/.env`. If the API is unreachable the app falls back to
bundled demo data.

## Native builds

The face-liveness check and the QR scanner run Google ML Kit through two
VisionCamera 5 frame-processor plugins (Nitro Modules), so they need a
development build rather than Expo Go:

```sh
pnpm --filter @nadir-wallet/mobile ios       # simulator
pnpm --filter @nadir-wallet/mobile ios -- --device
pnpm --filter @nadir-wallet/mobile android
```

Camera features need a real camera, so the simulator is only useful for the
rest of the app.

### Simulator builds on Apple Silicon

Google ships ML Kit without an arm64 simulator slice and pins
`EXCLUDED_ARCHS = arm64` for the simulator, which leaves Xcode 26 and later (no
Rosetta simulators) with no usable destination. `plugins/withMlkitSimulatorFix.js`,
a config plugin registered in `app.json`, injects two Podfile hooks:
`post_integrate` strips that override from the generated xcconfigs (it has to
run after CocoaPods writes the app's aggregate xcconfigs), and `post_install`
rewrites the Mach-O load commands of the affected ML Kit frameworks so the same
binaries link for both device and simulator. They run on every `pod install`;
nothing else is needed. With Xcode 27, `pnpm --filter @nadir-wallet/mobile ios`
builds for the simulator and opens it in Device Hub.

Set `APPLE_TEAM_ID` in `.env` for device signing; `app.config.js` picks it up.

### R8 keep rules

Android release builds run R8 (`enableMinifyInReleaseBuilds` in the
`expo-build-properties` entry of `app.json`). Two things in the camera plugins
are only reached by name, so R8 can't see that they are used:

- Nitro's C++ `OnLoad` creates `HybridCodeScanner` and `HybridFaceLiveness`
  through JNI. Both classes carry `@Keep` and `@DoNotStrip`, and each package
  ships a `consumer-rules.pro` that keeps them for any app that installs it.
- ML Kit reads each `ComponentRegistrar` class name from the manifest and calls
  its no-argument constructor. The rule in the `firebase-components` version ML
  Kit pulls in keeps those classes but not their constructors.

The registrar rules are in both consumer files and also in `app.json`
(`android.extraProguardRules`, which survives `expo prebuild --clean`):

```
-keep class * implements com.google.firebase.components.ComponentRegistrar { void <init>(); }
-keep,allowshrinking interface com.google.firebase.components.ComponentRegistrar
```

`firebase-components` 19 ships these same two lines, so they can go once ML Kit
depends on it.

## Layout

```
src/
  app/          expo-router routes (thin)
  features/     screen logic by domain: onboarding, lock, home, send, token,
                activity, security, settings, sheets, auth, wallet, liveness, scan
  components/   themed primitives (text, buttons, cards, bottom sheet); `icons/` holds one
                glyph per file, registered in `icons/index.ts` and drawn by `Icon`
  providers/    App, Theme, DemoState, WalletData, Sheet contexts
  services/     api client, storage (SecureStore + AsyncStorage), device helpers
  theme/        design tokens, dark and light palettes
  i18n/         English locale files by domain
plugins/        Expo config plugins (ML Kit simulator fix)
```

Each feature folder follows one shape: the screen (`HomeScreen.tsx`) at the
root composes one-component-per-file pieces from `components/`, with pure
logic beside it in `.utils.ts`, `.types.ts`, `.constants.ts` and `use*` hooks.
Styles sit at the bottom of the file that uses them, as a `createStyles(theme)`
factory read through `useThemedStyles`. Translation keys are type-checked, and
ESLint keeps the shared layers (`components`, `services`, `theme`, `utils`,
`i18n`) from importing features or providers. Pure logic in `features/` has
Vitest coverage from the repo root (`pnpm test`).

## Demo controls

Settings has a "Demo controls" card that flips the backend, price, simulation,
and send-outcome states so every UI state can be shown without a real chain.
Choosing "Sample data" as the data source switches the whole app to bundled data.

## End-to-end tests

The Android e2e suite ([`tests/wallet.e2e.ts`](../../tests/wallet.e2e.ts)) covers
passcode unlock after restart, Send review with a backend fee, and switching to
demo data and changing the Receive QR network. It uses the separate **Nadir
Wallet QA** app and clears its data between tests.

The e2e suite requires Node 22.22.3+ on the 22.x line or Node 24.8+. Build the
QA variant from the repository root.

```sh
NADIR_E2E=1 pnpm --filter @nadir-wallet/mobile exec expo prebuild --platform android --no-install
NADIR_E2E=1 apps/mobile/android/gradlew -p apps/mobile/android assembleRelease -PreactNativeArchitectures=arm64-v8a
```

Run `pnpm dev:api` in a separate terminal. With the Pixel connected, set
`ANDROID_SERIAL` to its ADB transport, install the QA build, and forward the
app's default API port to the Mac.

```sh
adb -s "$ANDROID_SERIAL" reverse tcp:8787 tcp:8787
agent-device install apps/mobile/android/app/build/outputs/apk/release/app-release.apk --serial "$ANDROID_SERIAL"
agent-device close
pnpm test:e2e
```

Use `agent-device reinstall com.nadiralfakesh.nadirwallet.qa <apk>` for
later builds. Set `NADIR_E2E_DEVICE` to select another Android device by name.
For an emulator, build with its ABI and configure the app's API URL.

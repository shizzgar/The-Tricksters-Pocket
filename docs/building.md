# Build from source

[Overview](../README.en.md) · [Documentation](README.md) · [Contributing](../CONTRIBUTING.md)

These instructions follow the checked-in [runtime workflow](../.github/workflows/compaction-debug.yml). CI runs on Ubuntu 24.04. Use the Gradle wrapper rather than a separately installed Gradle version.

## Toolchain

| Component | Project configuration |
|---|---|
| JDK | 21 |
| Android SDK | Compile/target API 37; SDK package `platforms;android-37.0` |
| Build tools | `37.0.0` |
| CMake | `3.22.1` |
| Web bundle | Bun and pnpm 10 on `PATH` |
| Native sources | Recursive Git submodules |
| Python | Python 3 for Termux runtime tests |
| Device support | Minimum API 26; `arm64-v8a` and `x86_64` |

Dependency versions are pinned in [libs.versions.toml](../gradle/libs.versions.toml) and the [Gradle wrapper](../gradle/wrapper/gradle-wrapper.properties). Gradle installs the web dependencies with Bun and builds the web bundle with pnpm. The `web-ui/bun.lock` generated from the tracked `web-ui/pnpm-lock.yaml` is not committed.

## Clone and build

```sh
git clone --recurse-submodules https://github.com/shizzgar/The-Tricksters-Pocket.git
cd The-Tricksters-Pocket
git submodule update --init --recursive
```

Point `ANDROID_HOME` at your SDK, or set `sdk.dir` in your local, untracked `local.properties`. Install the project's SDK packages:

```sh
sdkmanager 'platforms;android-37.0' 'build-tools;37.0.0' 'cmake;3.22.1'
bash ./gradlew --no-daemon --max-workers=2 :app:assembleDebug
```

APKs are generated under `app/build/outputs/apk/debug/`. For an ARM64 phone, choose the APK whose name contains `arm64-v8a`. The debug application ID is `excp.rikkahub.debug`.

```sh
adb install -r app/build/outputs/apk/debug/*arm64-v8a*.apk
```

An update requires the same application ID and signing certificate. A local debug key can differ from the key used by CI. Preserve an app backup before any installation migration; do not delete another app instance to resolve a signing mismatch.

Release signing is configured separately through the `REBRO_*` environment variables documented in [release signing](termux-workspaces-and-release.md#release-identity-and-signing) or `local.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Keep the keystore and credentials out of Git. The runtime workflow publishes debug APKs; the Pocket release workflow tests, builds, signs and verifies optimized ARM64 APKs using the permanent ReBro key in GitHub Actions secrets.

## Tests

Run the tests relevant to your change. The full app test selection is maintained in the workflow; CI runs all common/AI module unit tests and the explicitly selected app suites, rather than every app test.

```sh
# HTTP and provider behavior
bash ./gradlew --no-daemon --max-workers=2 \
  :common:testDebugUnitTest :ai:testDebugUnitTest :search:testDebugUnitTest

# Example: ReBro preset, migration and prompt contracts
bash ./gradlew --no-daemon --max-workers=2 :app:testDebugUnitTest \
  --tests 'me.rerere.rikkahub.data.datastore.RebroAssistantTest'

# Durable jobs and full skill-package transfer
python3 -m unittest discover -s tests -p 'test_termux_*runtime.py' -v

# NetBro package integrity, offline result parsing and environment helpers
python3 -B scripts/update_netbro_catalog.py --check
python3 -B -m unittest discover -s tests -p 'test_netbro_skills.py' -v

# English instructions, adapted manifests and original provenance
python3 -B scripts/update_rebro_catalog.py --check
python3 -B -m unittest discover -s tests -p 'test_bro_skill_packages.py' -v
python3 -B app/src/main/assets/default-skills/rebro-frida/assets/rebro-frida-pack/tools/verify.py
```

After intentionally editing bundled Bro packages, regenerate the corresponding manifest with `scripts/update_rebro_catalog.py` or `scripts/update_netbro_catalog.py` without `--check`. The ReBro generator also updates the nested Frida Pack checksum file; original source ZIP hashes remain in provenance.

UI checks use an Android API 35 x86_64 emulator. The workflow runs phone tests, changes the display to 1920×1200 at density 160 for the wide-layout test, captures the configured UI screens, then verifies the ARM64 APK signature. See the workflow for the exact instrumentation class list and emulator commands.

## CI artifacts

| Artifact | Contents |
|---|---|
| `tricksters-pocket-arm64-debug` | `tricksters-pocket-arm64-debug.apk`, `COMMIT.txt`, `SHA256SUMS` |
| `compaction-test-results` | JVM test result files |
| `trajectory-visual-checks` | Android instrumentation output, screenshots, emulator log |

Artifacts are retained for 14 days. Documentation screenshots are copied into the repository so they remain available after CI artifact expiry. Their [provenance manifest](media/screenshots/provenance.json) records the original build and file hashes.

The workflow runs on `master` and the existing runtime feature branches, and supports manual dispatch. Changes limited to the root READMEs, changelog, contributing guide, `docs/` and issue/PR templates do not rebuild the APK. Bundled skill Markdown is runtime data and still triggers CI, as do workflow changes.

## What CI does not establish

JVM and Python tests exercise runtime contracts; emulator tests exercise Android integration and UI. They do not verify the user's physical Termux installation, live Frida setup, inference server or OEM background-process behavior. Reports of those checks should identify the device, configuration and tested commit separately.


## The Trickster's Pocket release

The current source version is `2.5.1-pocket.8` (version code `197`). The package remains `excp.rikkahub.rebro`. The signing script checks the original certificate SHA-256 (`0fac079e040d97cce1786ceb21dc0855c0d09b2df3222a43e71c46dd2c517805`), so the signed APK can update an existing Pocket/ReBro installation without deleting app data.

Pull requests to `master` and code changes on `master` run the runtime workflow, including provider, compaction, settings and Android UI tests. The optimized build runs in parallel; the final release artifact is published only after both build/signature checks and runtime validation succeed. PR builds do not receive signing secrets.

Configure these repository **Actions secrets** once: `REBRO_KEYSTORE_BASE64` (base64 of the original `.p12`), `REBRO_KEY_ALIAS`, `REBRO_STORE_PASSWORD`, and `REBRO_KEY_PASSWORD`. Never commit the backup archive, credentials or keystore. See [GitHub secret setup](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets).

To build an installable release, open **Actions → Tricksters Pocket release APK → Run workflow**, select the reviewed branch/ref and leave **draft_release** disabled. Download **pocket-arm64-release-signed** from the successful run. It contains the signed APK, `SHA256SUMS`, `COMMIT.txt`, `APK-BADGING.txt`, `SIGNATURE.txt` and `provenance.json`. Artifacts and reports are retained for 30 days. The one-day `pocket-arm64-release-candidate` artifact is intermediate and has not passed the full validation gate. Missing signing secrets fail the job; an unsigned APK is never labelled as a release.

For a GitHub Release, create and push a tag matching the version in `app/build.gradle.kts`, for example `v2.5.1-pocket.8`. This runs validation and creates a **draft** with the verified artifacts. Review it in Releases before publishing. To build a draft manually, select that existing tag and enable **draft_release**. Tags must match the APK version; existing releases are not overwritten. The CLI uses [`--verify-tag --draft`](https://cli.github.com/manual/gh_release_create).

Local signing uses the same script after `:app:assembleRelease`:

```bash
# Set REBRO_KEY_ALIAS, REBRO_STORE_PASSWORD and REBRO_KEY_PASSWORD securely first.
python3 scripts/package_pocket_release.py \
  --apk app/build/outputs/apk/release/app-arm64-v8a-release-unsigned.apk \
  --out build/pocket-release --sdk "$ANDROID_HOME" --keystore /private/path/rebro-release.p12
```

Use the actual ARM64 filename produced by Gradle and an empty output directory. The keystore is read only during signing and is not included in artifacts.

## Compaction generation settings

In **Settings → Models → Context compaction runtime**, configure the output token budget (default `32768`), retry output budget (default `65536`) and compaction reasoning level (default **Off**). These apply to both automatic and manual compaction, independently of normal chat reasoning and custom model body overrides. They are saved in preferences and included in settings backups; older backups acquire the defaults.

The summary target remains a separate setting. Each request reserves the larger retry allowance before partitioning its input, including the compression prompt overhead. Both allowances are bounded to half the declared compression context, and the retry budget cannot be lower than the first. On an output-limit stop, one retry requests a shorter complete handoff. A second truncated or empty answer never replaces the original context. The app cannot exceed the provider's own maximum output or force unsupported reasoning levels; configure smaller budgets for such providers.

Version `2.5.1-pocket.7` was signed externally with the same original key; its [historical provenance](releases/2.5.1-pocket.7.json) remains available.

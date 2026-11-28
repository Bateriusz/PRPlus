# PRP-8: private Android tester preparation

This is a candidate for a named, authorized tester, not a public release. Do
not attach it to a public PR, GitHub Actions artifact, tag, release, store or
public link. Existing CI continues to publish its normal development/debug
test evidence and does not package or upload the tester variant.

## Build, verify and hand off

Use a clean clone detached at the **reviewed full commit ID**; verify that
required Actions ran on that commit or its exact recorded tree, before sharing
anything. Use Linux, Python 3.11+, JDK, Android platform 36 and Build Tools
35.0.0. Use the [Android setup instructions](ANDROID_SETUP.md) and the pinned
[CI toolchain](../ci/android-toolchain.sh). Verify the Gradle wrapper checksum
as documented before executing it. `ANDROID_HOME` and `JAVA_HOME` must refer
to the intended SDK and JDK.

The version is recorded in [prplus-tester.properties](../gradle/prplus-tester.properties).
Keep its version code increasing for a later compatible tester update. The
separate `candidate` build type uses the real release source, not the debug
fixture; it is non-debuggable, has no package-sharing with the development
app and uses the Android SDK's ordinary **existing non-production developer
certificate** under the standard Gradle debug signing configuration. Use an
already trusted development certificate and keep its material on the build
computer. The default directory is `$HOME/.android`; set
`ANDROID_USER_HOME` if the existing SDK debug key is stored elsewhere. The
tool requires the existing standard debug key and verifies the resulting
APK fingerprint against the independently known expected value. **Do not use production signing credentials.**
No production keys, signing service, store publication or automatic upload are
configured by this workflow.

```bash
# After checking out the reviewed commit, set the exact values from your
# review record and the pre-existing development certificate fingerprint.
commit='<reviewed full SHA>'
certificate='<development certificate SHA-256>'
out='/absolute/path/to/owner-only/PRPlus-candidate'   # must not already exist
python3 -B ci/prepare_tester.py prepare --commit "$commit" \
  --certificate-sha256 "$certificate" --bundle "$out"
python3 -B ci/prepare_tester.py verify --commit "$commit" \
  --certificate-sha256 "$certificate" --bundle "$out"
(cd "$out" && sha256sum --check --strict SHA256SUMS)
```

Run `python3 -B -m unittest discover -s ci -p 'test_*.py'` for the
validation script's regression tests. Add `--offline` to prepare when the pinned toolchain and required dependency versions
are already in the local cache (including the Gradle wrapper distribution). The build uses the real Gradle wrapper,
disables the build cache and reruns its tasks. It also checks the SDK
actually selected by Android Gradle Plugin and the daemon's JDK against
`ANDROID_HOME` / `JAVA_HOME` (so e.g. a conflicting Studio `local.properties`
SDK or Gradle JVM override cannot be misreported). The script refuses dirty
worktrees, wrong commits, wrong signers, unsafe APK manifests, debug fixtures
and an existing output. It checks the application ID, launcher, version,
Android APIs, permission set, private app storage/backup posture and the
packaged binaries. The source tree, key toolchain hashes, signer fingerprint
and exact built APK digest are separate entries in the receipt. The signed
APK itself also includes the checked-out revision in AGP's source metadata. Full Linux
verification expects the same pinned toolchain; it compares the receipt with
the actual verifier SDK platform, wrapper and JDK. Its self-described build
record is not a cryptographic attestation. The package's
checksums detect transfer damage, not identity by themselves: the person
delivering the candidate must privately supply the independently known whole
APK digest and signer fingerprint for the tester to compare. No private
key is part of the bundle.

Rebuild in a second clean clone with the same commit, tools and
non-production signing identity, then compare the complete APK bytes
(`cmp first.apk second.apk`). The candidate (only) opts out of the Android
Gradle Plugin's [encrypted Play dependency block](https://developer.android.com/build/dependencies#dependency-info),
which otherwise varies between identical no-cache builds. The dependency
versions, v2 APK signature and default debug/release variant policies are
unchanged. A different debug/owner certificate
changes APK bytes and is not update-compatible. A checksum is for the
specific candidate you actually install, not a guarantee that arbitrary
SDK/JDK/host combinations or another user's debug key emit identical bytes.
Send the bundle only through an owner-approved private channel, alongside
the exact useful CI evidence links and a statement of gates still pending.
It contains only APK, checksums, provenance, [tester notes](TESTER_RELEASE_NOTES.md)
and the [physical acceptance checklist](TESTER_DEVICE_ACCEPTANCE.md).

## Evidence and coverage

| Gate | Preparation evidence / actual remaining check |
| --- | --- |
| Automated Android and JVM | Previous release-source tree was reviewed and passed [PRP-11 Android CI](https://github.com/Bateriusz/PRPlus/actions/runs/46174138142) on the pinned API 36 x86-64 AOSP emulator, with synthetic catalogue/loopback media only. This is not acceptance of the current candidate. Record links, build/instrumentation results, any reruns and artifact IDs for the new exact reviewed tree before delivery. Candidate build/manifest validation is separate from normal debug instrumentation. |
| Android matrix | Declared API 26–36+ (min 26, target 36). The recorded previous API 36 emulator evidence does not establish sound quality or physical support across that range. Real manufacturer/model, API, Bluetooth, network, long playback, screen lock and measured battery behavior remain to be recorded by the owner. |
| Wiernik | The [PRP-4 evidence](ARCHIVE_PUBLIC.md) shows 312 published rows across 32 pages. A subsequent bounded metadata-only parser verification across all 32 pages observed 312 distinct article IDs and 312 distinct public MP3 locators on 161 dates (147 dates with two rows, 12 with one, two with three). This dated result is not an entitlement, count invariant, guarantee of availability, or proof of playback. Trójka's directory and the first-party search missed this series. Test exact programme 9101 with explicit link import and both `wg` and `według` in global search. |
| Strefa Dread and wider archive | The primary reference is Trójka 11445, historically 91 declared rows over ten pages. The distinct Czwórka archive 3960 and unrelated Czwórka 10542 are not substitutes. Two Trójka articles even share an MP3 locator; do not count a filename as an episode ID. Seven sampled station directories published 499 programme rows; an unrelated Trójka/Dwójka programme parsed independently. The sampled directory counts, MP3 response headers and tiny-range source checks did not establish a trustworthy whole-site enumeration or end-to-end audio success. |
| Production source and device | No new live probes are part of this preparation. Use the separately authorized bounded manual samples in the checklist. Record actual import results, per-episode playback/seek, unusable locators, rate limits and coverage discrepancies. Scoped complete enumeration can coexist with a partial whole index. Public markup/offset pagination changes without notice and a gap must not turn into a success claim. |
| Authorization and distribution | [The prior research](research/polish-radio-archive.md#what-would-change-this-decision) records the service's stated personal-use and copying/distribution conditions. Neither a visible page, an MP3 response, passed synthetic checks nor an owner-only candidate establishes authorization for third-party programme listings/recordings in a distributed independent app. Do not infer a grant. The person responsible for release must record permitted metadata use, direct streaming and territory/content scope, name/affiliation, legal/attribution and privacy review, and explicitly authorize any later public distribution. No public release while this is unresolved. |

## Privacy, source attribution and stopping conditions

The UI and tester notes identify PRPlus as unofficial. App-owned vector
covers are original and independent of Polish Radio. The Apache licence
covers the project code, not programme titles, descriptions, recordings or
broadcaster branding. Source station and credits are shown only from known
metadata, not invented. The source can see ordinary HTTPS request/network
details for user-confirmed indexing and playback; PRPlus does not add an
account, telemetry, hosted service, proxy or custom tracking.

Metadata, bookmarks/favourites, listening history and resume position stay
in the local app sandbox; supported backup policies exclude the databases.
The tester variant has a separate package and data directory. No
persistent audio copy is made; ordinary playback buffers are transient.
Report identifiers and behaviors privately, not URLs with tracking tokens,
personal listening lists, device serial numbers, or recordings.

Release preparation may be reviewed without closing #8. Keep the issue open
for any unresolved physical check, real source/listening or scope blocker, or
release/authorization decision. Never substitute an emulator test for a
device result, turn a partial catalogue into a completeness claim, or
treat a successful APK build as a decision to publish.

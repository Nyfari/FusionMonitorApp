# Release compliance review — 2026-12-02

Status: preliminary technical review, not a certification. No existing release
or tag was changed.

## Findings

- High: The published Alpha tag points to
  `dc6756d72ed02d896c2ba3ef4a1fcd7433603467`. Its tree does not contain LICENSE.
  The current main contains LICENSE. Preserve the existing tag; the maintainer
  must explicitly confirm the intended grant for that earlier revision,
  provide the corresponding source/license for the existing release, and
  record the relationship between the APK and its actual build revision.
- High: The published asset is named
  `FusionMonitor-v0.12.0-Alpha-unsigned.apk`. Verify its actual signature;
  unsigned APKs are not installable as ordinary Android applications.
  Do not ship a debug-signed APK as a production release. Use a controlled
  release signing key outside the repository and verify upgrade compatibility.
- High: Verify the release source, including build instructions, resolved
  dependencies and notices. GPLv3 section 6 requires corresponding source
  availability when distributing object code over a network.
- Medium: The preliminary THIRD_PARTY.md lists direct dependencies; complete
  the transitive inventory from releaseRuntimeClasspath and include applicable
  license and notice texts in the actual APK/distribution.
- Medium: The existing tag is generic (Alpha). Use a new immutable versioned
  tag such as v0.12.1-alpha for future releases; never move a published tag.
- Keep Android API 17 compatibility; test dependency upgrades and security
  fixes on supported devices. Do not blindly merge Dependabot updates.

## Manual release verification

After merging the workflow, open Actions > Release verification > Run workflow
and select the reviewed revision. It compiles the unsigned release variant,
prints dependency information and calculates SHA-256 in the job summary. It
does not use signing secrets, upload artifacts, create tags or publish releases.
Build/sign the final APK locally, then recalculate its checksum. The CI
checksum is not a substitute for the checksum of the final signed APK.

Before publishing, confirm corresponding source and notices, signing,
physical-device installation/update and telemetry interoperability, and the
release tag and final SHA-256. Release preparation is not release approval.

Reference: https://www.gnu.org/licenses/gpl-3.0.en.html (especially sections 4–6).

## Public launch policy

Promote the repository as an open-source alpha for source review and community
feedback, not as a production-ready or independently audited release. Do not
advertise binary downloads as install-ready until source/license, final checksum,
signature and platform checks have been completed. Keep LAN-only connections on
trusted networks. See README and SECURITY.md for contribution and reporting paths.

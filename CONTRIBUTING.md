# Contributing to NyFusion Mobile

Thank you for helping improve NyFusion. Contributions, bug reports and documentation in English or Brazilian Portuguese are welcome. This repository is in alpha; compatibility and reproducibility matter more than feature volume.

## Getting started

1. Search open issues and discuss major changes before implementation.
2. Fork the repository and create a focused branch from `main`, for example `fix/pairing-timeout` or `docs/build-guide`.
3. Follow the [README](README.md) and existing architectural conventions. Keep unrelated refactors out of the same pull request.
4. Run `bash ./gradlew assembleDebug testDebugUnitTest lintDebug` with the Android SDK 36.1 and a JDK compatible with the checked-in Gradle wrapper. Test UI/network changes on physical devices when possible; preserve Android API 17 compatibility.
5. Open a pull request against `main` with the provided template, linking the issue and any companion-project change.
6. Address review feedback. Maintainers decide when changes are ready to merge.

## Commits

Follow [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/):

```text
feat(protocol): add negotiated capability
fix(discovery): handle unavailable metrics
docs: clarify local build steps
```

Use `type(scope): summary` or `type: summary`; the scope is optional. Types: feat, fix, docs, style, refactor, perf, test, build, ci, chore and revert. Use an imperative summary; explain motivation in the body when needed. For breaking changes add `!` and a `BREAKING CHANGE:` footer with migration details. PR titles should follow the same convention.

To activate the repository's optional commit template in your local clone:

```bash
git config --local commit.template .gitmessage
```

This setting is local to your clone; GitHub does not automatically apply it to commits.

## Architecture and compatibility

Keep the minimum Android API level (17), preserve the existing native UI and dependency constraints, and avoid introducing APIs unavailable on supported legacy devices without guards. See [the protocol specification](docs/protocolo-mobile-v1.md). Coordinate changes to the shared LAN protocol with the [companion repository](https://github.com/marcos-henrique-tech/fusion-monitor-cpp); test old/new client-server combinations when changing the protocol. Never replace unavailable sensor values with misleading zeros. Provide relevant regression evidence; CI cannot validate physical hardware or every supported device.

## License and conduct

By submitting a contribution, you confirm that you have the right to provide it under the existing license of this repository. See [LICENSE](LICENSE). Preserve copyright and license notices, document new third-party dependencies and confirm compatibility before including or distributing them. No copyright assignment is required by this guide.

Follow the [Code of Conduct](CODE_OF_CONDUCT.md). Report vulnerabilities according to [SECURITY.md](SECURITY.md), not in public issues or pull requests.

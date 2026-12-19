# Contributing to Prism

Start with the [README](README.md), [community guidelines](CODE_OF_CONDUCT.md) and [build notes](BUILDING.md). Documentation improvements, small fixes and reproducible test cases are welcome.

## Report a problem

Describe the expected behavior, the smallest steps that reproduce the problem and what happened. Include the Prism version, Android version, storage type and relevant permission state. Use synthetic examples. Remove personal file names, device identifiers, paths and account details. Follow [private reporting](SECURITY.md) for a suspected vulnerability.

## Propose a change

1. Discuss major design or dependency changes first. Explain how the change affects offline use, permissions, accessibility, resource use and older devices.
2. Make one focused change on a topic branch. Match the existing Kotlin and Compose style. Preserve the ability to manage local files offline without ads or developer analytics.
3. Use an isolated development environment. Provide a focused regression test when practical. Check relevant host tests and lint. For UI changes include screenshots with synthetic data and check light and dark themes. For storage changes use disposable files and verify recovered content by comparing hashes.
4. In the pull request describe the behavior, list checks you ran and identify anything still untested. Never infer a device pass from a host test. Keep private keys, local configuration, generated APKs, logs, user data and private history out of commits. Check author metadata before pushing.
5. Submit only work you have the right to contribute under the [MIT license](LICENSE) for original Prism code and artwork. Identify the origin and license of third-party material separately. For new dependencies include the reason, version, notices, security review and any privacy or redistribution requirements.

The maintainer reviews releases separately. Contributions never require access to production signing credentials.

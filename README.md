<img src="branding/GlassBloom-512.png" width="100" alt="Prism Glass Bloom">

# Prism

Browse photos, manage files, play media and read PDFs on Android 10 and later. Prism works with local storage, needs no account and has no ads or subscription.

**Prism 1.1.0 - Official Release · Android version code 22**

Download the official signed APK from [GitHub Releases](https://github.com/iAbhay-Stack/Prism/releases/tag/v1.1.0).

This source tree builds an unsigned release. Only install an official signed package from a trusted source. Read the [installation guide](INSTALL.txt) before updating. GitHub source archives contain code.

[Build notes](BUILDING.md) · [Contributing](CONTRIBUTING.md) · [Privacy](PRIVACY.md) · [Security](SECURITY.md) · [Changes](CHANGELOG.md)

Prism's original source and artwork are [MIT licensed](LICENSE). See the [third-party notices](distribution/NOTICES.md) for library and data licenses.

## Installation limits

The planned installer uses direct GitHub distribution. No Android developer verification is claimed. Android may restrict installing or updating it, even if the download and signature are valid. The September 2026 verification rule for participating stores does not cover direct sideloads. Google plans to expand enforcement worldwide in stages starting in January 2027. An India-specific date for direct downloads was not identified as of 19 December 2026.

If Android blocks installation, stop and keep your current app and data. Leave Play Protect enabled. Check [Android's installation guidance](https://support.google.com/android/answer/17065026?hl=en) and [rollout announcement](https://developer.android.com/blog/posts/android-developer-verification-2027) for changes.

## Working with files

<img src="docs/screenshots/Library.png" width="215" alt="Photo library"> <img src="docs/screenshots/Albums.png" width="215" alt="Album picker"> <img src="docs/screenshots/Recent.png" width="215" alt="Recent files and categories">

<img src="docs/screenshots/Folder.png" width="215" alt="Files in a folder"> <img src="docs/screenshots/Collections.png" width="215" alt="Photo collections"> <img src="docs/screenshots/Bin.png" width="215" alt="Recycle Bin">

These Code 18 host-rendered previews use synthetic files. See also the [Setup screen](docs/screenshots/SetupDark.png).

- Browse photos and videos, select a range, play media and view PDFs. Photos remembers your last collection. Use the circle at a date heading to select or clear that group, including offscreen items.
- Scroll a long collection to reveal the right-edge handle, then drag it to jump. The label follows the current sort. An outlined card identifies recognized SD volumes.
- Open Files → See all for date groups and folder filters. Recent follows additions and changes. Opening an older file leaves its rank alone.
- Discovery respects media suppression markers while keeping eligible documents available. Manual folder browsing remains available within Android permissions.
- Use Search or Files → File options → Search all files to find accessible documents, folders, media and archives by filename, fragment or extension. Searching from a folder in the All view includes its subfolders.
- Enable Show hidden files in Settings → Files to include eligible hidden folders in browsing, search and Move or Copy destinations.
- Undo recoverable deletion or restore from the Recycle Bin where supported. Verify important copies before removing originals. Keep backups independent of your phone.
- Grant access only to the photos, audio or folders you need. Optional All Files Access enables broader file management on supported devices. SD and USB access depends on Android, the provider and the hardware.

## Privacy

Prism works offline, has no ads or analytics and does not request Internet permission. Other apps and system document providers you choose can use their own connections. See [how Prism handles your data](PRIVACY.md).

Vault protection does not extend to ordinary notes, exported files or recovery copies. Back up important data before changing phones. Resetting or uninstalling the app can permanently remove access to private data.

## Source and support

See the [license index](distribution/NOTICES.md), [editable Public Suffix List data](distribution/PUBLIC_SUFFIX_LIST.dat), [runtime inventory](docs/release.cdx.json) and [source and build notes](BUILDING.md).

Start with the [contribution guide](CONTRIBUTING.md) and [release changes](CHANGELOG.md). Use [private security reporting](SECURITY.md) for sensitive issues. Use synthetic examples in public discussions and follow the [community guidelines](CODE_OF_CONDUCT.md).

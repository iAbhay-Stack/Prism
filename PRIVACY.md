# Privacy in Prism 1.1.0 for Android

Version code 22 · Official Release

Prism works offline without an account. It does not request Android's Internet permission, display ads, include analytics or send your activity to the developer. Your files, searches, notes and playback history stay local unless you use an external provider, share or export data.

The offline statement applies to Prism itself. Android, cloud-backed document providers, other applications and GitHub operate independently. Their network use is outside Prism's control.

## What happens on your device

- **Library and Files.** Prism reads the media, volumes and folders you authorize. It uses names, dates, locations, sizes and thumbnails to organize and preview content. File operations write to the destinations you choose. Duplicate checks read eligible local files to compare content. An image you import into Space creates a visible copy after confirmation. Shared image imports require an external content URI and read grant.
- **Search and organization.** Settings, folder shortcuts, favorites, albums, notes, recent searches and thumbnail caches can remain in local app storage. The reader remembers page positions for up to 80 documents using hashed document identifiers. This ordinary app data is separate from the encrypted vault.
- **Updates.** Legacy text saved by previous versions can remain in existing local memo records. This version preserves the database during an update. It does not create, display or search that legacy field. Ordinary notes remain accessible outside Vault.
- **Playback.** Tapping audio or video can produce sound immediately. Audio may continue after leaving the player. Android can show the title, filename, artist, art and controls on the lock screen, connected devices and media surfaces. Use Stop to end the session. The service and wake lock support screen-off playback.
- **Vault and deletion.** The vault uses device authentication and Android Keystore-backed encryption. Android handles authentication. Prism does not receive fingerprint templates or the device credential. Imported originals can remain outside the vault. Exported copies are unencrypted. The Recycle Bin is separate from the vault. Android controls system trash retention. Prism's private recovery copies stay until restored, purged or app data is removed.

Prism retains virtual album names in local preferences. During a transfer it records the current operation and file paths in app-private storage for interruption warnings. Selecting a provider can give that provider access to files written there.

Recycled folders can reside in app-specific storage on the originating drive. If Android refuses the rename, Prism can save a verified unencrypted copy in app-private, backup-excluded storage before removing the source. They require the same drive for recovery. Sharing a folder creates an unencrypted ZIP in Prism’s private cache and gives the chosen recipient a read grant. Android can evict cached files. Prism removes shared archives older than a day on the next folder share. Clearing cache removes local cached archives. It cannot recall copies saved by other apps.

## Permissions and sharing

Android 10–12 use shared storage read permission. Later versions use optional photo, video and audio permissions with selected-media access where supported. You can authorize individual document trees in the system picker. Optional All Files Access on Android 11+ allows broader file management on shared volumes. It cannot unlock other apps' private data. Biometric, media playback service and wake lock permissions support authentication and playback. A dependency declares network state access, which can report connectivity but cannot grant Internet access.

Recent ranks accessible files using modification and addition dates. Opening or previewing an item does not promote it. Closed Vault records, trash and temporary files stay out of discovery. Discovery uses Android media publication and accessible .nomedia markers to filter media. It never reads a messaging app’s private settings or chat database. Show hidden files does not override media suppression. Browsing an authorized directory directly may reveal files omitted from categories.

The last Photos collection ID is saved in local preferences. A selected album can include a volume identifier and normalized album name or a custom album name. Older selections with a folder path migrate locally. Choosing All replaces the saved ID. With full photo and all-files access, Photos can use the shared on-device file inventory to find eligible photos and videos awaiting indexing. To distinguish removable storage, Prism checks Android volume metadata and whether USB mass storage is attached. It does not request access to USB device contents for this check.

Choosing Prism in Android’s Open with menu gives a separate viewer temporary access to that file. Its PDF position or playback state may remain locally. This does not import the file to Vault or Photos.

Sharing, Open with, document pickers and exports can send information to other apps or providers you choose. Their privacy policies apply. A provider can synchronize data independently. Android and your device vendor may collect their own system diagnostics according to your settings.

## Your controls

Revoke permissions in Android settings. Removing access does not necessarily erase previously stored metadata. Use Prism settings to clear recent searches and thumbnail caches. Manage notes and files in the app. Back up necessary files, export vault contents securely and restore recovery copies **before clearing app storage or uninstalling**. Either action can permanently destroy access to encrypted files and un-restored copies. Prism disables app backup and excludes app data from Android's configured backup and transfer rules. No developer-held recovery key exists.

For privacy questions, correction or deletion requests, use the maintainer email in Settings → About Prism. Before installation, use the [maintainer contact](CONTACT.txt) or see [private reporting](SECURITY.md). The maintainer cannot remotely erase data stored on your phone. Avoid posting private files, screenshots, identifiers or keys in public reports. This policy will be updated if data practices change.

## GitHub

GitHub hosts the project and its downloads. GitHub processes download requests, account activity and issue submissions under its own [privacy policy](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement). Public issue reports can be read by other people. Use synthetic data when submitting a screenshot or reproduction.

## Before contacting the maintainer

You decide whether to contact the maintainer. If you do, your email address or GitHub account, your message and any attachments you send may be used to respond, investigate the problem and coordinate a fix. Keep sensitive information out of public issues. You may request deletion of correspondence held by the maintainer. Other services and public copies are subject to their own policies.

# Prism 1.1.0 Code 21 · Camera investigation

## What the four rows establish

Code 20 displayed 1,049, 29, 42 and 32 entries in four internal Camera variants. That makes 1,152 entries before checking for overlap. The native gallery showed 2,301, a difference of 1,149. These numbers are observations from the owner’s phone. They do not establish an expected count, prove that the native gallery contains only local internal media, or identify any individual missing file.

Code 20 queried the external MediaStore image and video collections. Each row supplied a URI, bucket display name, volume, relative directory and display name. Photos keyed an album by the volume and full, case-sensitive parent path. Cleaning up the menu removed path suffixes while leaving those keys intact. For example, DCIM and Pictures could contain separately indexed Camera folders, each with its own row. The menu could also distinguish camera from Camera. Source inspection explains how the fragmentation occurred. We have no phone inventory to identify the actual parents of the four rows.

MediaStore bucket IDs describe provider buckets and can differ between parent paths. They are neither unique media identities nor cross-folder grouping keys. Prism does not depend on their numeric values. A reliable final directory name takes priority over the potentially stale bucket display name. Where a relative path is missing, Prism uses the available bucket title and known volume, falls back to the record URI for file identity and avoids inventing a writable directory. This is a conservative fallback. Different provider URIs without a common physical key can remain separate.

## Why the native count can differ

- Code 20 Photos queried MediaStore separately from the supplemental Files inventory. A visible new file could appear in Files before the gallery index caught up. Unpublished, pending, trashed, protected, hidden and app-managed files are subject to different policies. Limited photo access or independent video permissions can also change coverage.
- Code 20 concatenated the relative directory and name directly. A provider omitting the trailing separator could create a wrong parent or prevent a match with a direct file. Code 21 joins them with a separator when the directory is known and normalizes primary-volume aliases.
- Android and vendor galleries can differ on which folders, storage devices, cloud items, videos, edited versions, bursts or motion photos constitute the Camera view. Timing and stale index records can affect either count. These are hypotheses to check on the device. A grouping change alone cannot account for the observed numerical difference.

## What Code 21 counts

Photos uses one time-ordered membership list for each case-insensitive album name on each normalized volume. Internal, card and other drives retain distinct keys. A name match cannot select a write target. User-created virtual albums remain separate. Multiple external drives with matching album names receive simple numbered hints. Only the existing mounted-card detector controls the outlined badge.

The published media query keeps its URI and capture time when a direct record points to the same file. Duplicate URI or exact normalized storage location is counted once. Relative file paths remain case-sensitive. Separate files with matching names, sizes, dates or contents survive. The count is the size of the same list used by the grid, including videos. A file can also legitimately appear in All, Favorites or another built-in filter.

When full photo and all-files permissions are both present, Photos reuses cached direct-volume inventories and MediaStore Files evidence. It does not enumerate unrelated document-provider trees. The supplemental pass admits eligible missing files only from completed successful volume scans with a completed Files query. Existing discovery checks apply, including negative publication evidence and accessible .nomedia markers. There is no content hashing or per-row filesystem lookup during grouping. Media changes, transfer edits, resume and mount events update the view. Provider indexing lag can delay a final count.

Old selected-folder preferences migrate locally to the combined name on the same volume. Missing storage retains selection. A complete scan of the selected drive can confirm that the final matching directory is gone. Move and Copy retain the exact physical directory key for each card. Matching names show parent information and require explicit confirmation. The ordinary conflict, grant and progress flows follow. Grouping itself performs no file operation.

## Code 22 · Move and Copy

Code 21 used a logical collection for reading Photos but displayed a separate transfer card for every physical directory. For example, DCIM › Camera and Pictures › camera produced two cards even on one drive. This happens with unique files alone. The picker also combines the gallery, the open folder and the selection. Repeating an exact normalized path already counted once. A repeated URI with inconsistent Camera paths could contribute a stale entry. Only the owner’s device could establish whether that occurred.

Code 22 combines physical Camera destinations using the same volume and case-insensitive leaf as Photos. Within that volume it also ignores repeated Camera URIs. Separate paths with separate URIs still count even when filenames match. The cover is the newest member. Other folder titles and virtual albums keep their original destination behavior.

A tile with multiple folders requires choosing an exact parent and folder before Move or Copy is enabled. The transfer checks the resolved directory or provider grant against that physical key. The existing transfer flow updates affected inventories, requests media indexing and refreshes Photos after success. Grouping adds no storage traversal and makes no filesystem changes. Hardware-specific permission prompts, removal and refresh latency still require phone testing.

## How to verify on the phone

Use DEVICE_TEST_CHECKLIST.md with the signed in-place update. Compare source coverage, permissions, videos and eligible local items separately from cloud and removable items. Check counts after indexing settles. The synthetic host tests cannot establish the phone’s final Camera count or a device refresh rate.

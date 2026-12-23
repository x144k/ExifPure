# EXIF Pure

> **Your photos. Your privacy.**

A local-only, zero-permission-excess photo organizer for Android. Browse your gallery, inspect EXIF metadata, and export clean copies with all identifying data stripped; without ever sending a single byte to the cloud.

![Splash Screen](docs/splash_still.png)

---

## Privacy Manifesto

- **No accounts.** No email, no phone number, no signup.
- **No network calls.** The app never connects to the internet. It does not request the `INTERNET` permission, so Android would block it from doing so; you can check this in any release APK.
- **No ads or trackers.** No Firebase, no analytics, no crash reporters.
- **Local-only processing.** All EXIF stripping happens on your device.
- **Originals untouched.** Export creates a new file; your source image is never modified.

---

## Features

| Feature | Description |
|---------|-------------|
| **Gallery Browser** | Browse all device photos and albums via MediaStore. Sort by date, name, or size. |
| **Photo Detail View** | Full-screen preview with a complete EXIF metadata table, strip mode selection, one-tap export, and a post-export metadata comparison card. |
| **EXIF Inspector** | View camera make/model, lens, exposure, ISO, focal length, GPS coordinates (decimal, with altitude), and orientation. On Android 10+, location is shown only after you allow location access; until then the inspector says it is hidden instead of implying there is none. |
| **Lossless Metadata Stripper** | JPEG and PNG are rewritten segment-by-segment with zero re-compression. Other formats are re-encoded (see [What gets removed](#what-gets-removed)). |
| **Strip Modes** | `All Metadata` keeps only colour information and orientation. `GPS Only` keeps camera EXIF and removes GPS plus the blocks that commonly repeat location (XMP, IPTC, maker notes). |
| **Verified Exports** | Every clean copy is re-read with an independent parser before it is saved. If GPS, XMP, maker notes, or (in `All Metadata` mode) any EXIF other than orientation remains, the export fails instead of reporting success. |
| **Batch Export** | Select multiple photos and share clean copies in one action. |
| **Share Intent Processing** | Share images from any app directly to EXIF Pure. Metadata is automatically stripped and a clean copy is saved. |
| **Silent Share Mode** | Share a single image to EXIF Pure and have it processed instantly without opening the app UI. The system share chooser launches with the clean copy ready to send. |
| **Favorites** | Star photos and filter your gallery to show only favorites. |
| **Biometric Lock** | Require fingerprint or face unlock to open the app. Re-locks automatically when backgrounded. Needs Android 10+ and a Class 3 (strong) biometric. |
| **Export History** | Review a log of every clean copy exported, with timestamp and strip mode. |

---

## What gets removed

EXIF Pure keeps only what a viewer needs to display the image correctly. Everything else is removed, including metadata types it does not recognise.

| Kept | `All Metadata` | `GPS Only` |
|------|----------------|------------|
| Pixels (JPEG, PNG) | Unchanged, no re-compression | Unchanged, no re-compression |
| Colour profile (ICC), JFIF density, Adobe colour transform, PNG rendering chunks | Kept | Kept |
| EXIF orientation (JPEG, PNG), so rotated photos display upright | Kept alone, in a new EXIF block | Kept |
| EXIF camera info (make, model, lens, exposure, dates) | Removed | Kept |
| EXIF text fields (description, user comment) and time zone offset | Removed | Kept |
| EXIF GPS | Removed | Every GPS entry and value overwritten with zeros |
| XMP, IPTC, Photoshop data, maker notes, JPEG comments, PNG text chunks | Removed | Removed, also from inside EXIF (they can repeat the location) |
| C2PA content credentials, MPF, vendor blocks, data after the image end | Removed | Removed |

**Fail closed.** If `GPS Only` cannot prove that it reached every GPS value (for example, a malformed EXIF block), the export fails and asks you to use `All Metadata`. It never saves a copy that might still contain your location.

**Re-encoded formats.** HEIC, HEIF, AVIF and other formats that cannot be stripped losslessly are decoded and encoded again, which writes no metadata in either mode:

- HEIC, HEIF, AVIF and unknown formats become JPEG at the quality set in Settings. JPEG cannot store transparency, so it is lost; transparent areas turn white for AVIF on Android 14 and later and for HEIC on Android 16 and later (older versions read HEIC as fully opaque).
- GIF and BMP become PNG, so transparency is kept.
- WebP stays WebP; lossless WebP stays lossless on Android 10+ (rare files with very large embedded metadata are saved lossy).
- Images larger than 4096 px on a side are downscaled to fit, animations keep only their first frame, and HDR gain maps are dropped. The photo detail screen tells you when it re-encoded or resized a copy.

The clean copy is saved with the file extension and type of the data it contains. On Android 7 to 9 the system chooses the name and folder instead: copies go straight into `Pictures` and end in `.jpg`, whatever the format.

---

## Permissions

| Permission | Usage |
|------------|-------|
| `READ_MEDIA_IMAGES` (Android 13+) | Read photos from device storage |
| `READ_MEDIA_VISUAL_USER_SELECTED` (Android 14+) | Partial photo access support |
| `READ_EXTERNAL_STORAGE` (Android 12 and below) | Legacy storage read access |
| `WRITE_EXTERNAL_STORAGE` (Android 9 and below) | Saving clean copies and deleting photos on older Android |
| `ACCESS_MEDIA_LOCATION` (Android 10+) | Optional. Requested only when you tap **Allow** in the inspector's GPS row or turn on the **Has GPS** filter. Lets the inspector read location that Android otherwise hides. On Android 12+ exports still read a copy with location hidden where Android allows it. |
| `USE_BIOMETRIC`, `USE_FINGERPRINT` | Optional; used only if app lock is enabled in Settings (added by the AndroidX Biometric library) |

The APK also declares `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`, an AndroidX-internal permission that only this app holds. It requests nothing else; in particular, it has no `INTERNET` permission.

---

## Installation

Requires Android 7.0 or later.

### Manual APK

Download the latest APK from the [Releases](https://github.com/x144k/ExifPure/releases) page.

**Verify the APK:**
```bash
sha256sum app-release.apk
```
Compare the output against the SHA-256 listed in the release notes.

**Verify the signing certificate** (for example with [AppVerifier](https://github.com/soupslurpr/AppVerifier) or `apksigner verify --print-certs`). Release APKs are signed with this certificate:

```
com.pureframe.exif
86:D8:F0:14:36:C1:D1:1F:B5:D5:54:37:06:58:AA:A8:EB:E2:DF:F7:C1:50:E2:F0:4A:F5:4C:93:15:9B:D3:2C
```

**Install via ADB:**
```bash
adb install app-release.apk
```

### Obtainium

Add EXIF Pure to [Obtainium](https://github.com/ImranR98/Obtainium) for automatic updates directly from GitHub releases.

1. Install Obtainium from its [releases page](https://github.com/ImranR98/Obtainium/releases).
2. Open Obtainium; tap **Add App**.
3. Paste the repository URL: `https://github.com/x144k/ExifPure`
4. Obtainium will auto-detect GitHub releases and pull the latest APK; tap **Add** to track it.
5. Future updates appear in Obtainium as soon as a new release is published.

If auto-detection fails, use the fallback URL: `https://github.com/x144k/ExifPure/releases`

---

## Building from Source

```bash
git clone https://github.com/x144k/ExifPure.git
cd ExifPure
./gradlew :app:assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

For a signed release build:
```bash
./gradlew :app:assembleRelease
```

---

## Inspiration

Some features in this roadmap were inspired by [Imagepipe](https://codeberg.org/Starfish/Imagepipe), a lightweight Android utility for resizing and stripping metadata from shared images. While Imagepipe focuses on aggressive re-encoding for data savings, EXIF Pure prioritizes lossless metadata removal and preserving original image quality wherever possible.

## Upcoming Features

- **IzzyOnDroid and F-Droid** - Install and update EXIF Pure from privacy-friendly app stores, with builds you can check against the source code.
- **Privacy Check** - See in plain words what a photo gives away before you share it: where it was taken, the phone or camera that took it (by its real name, not a model code), serial numbers, owner names, editing apps, and hidden previews that can show the uncropped original.
- **Lossless Proof** - After an export, see confirmation that the picture itself is identical to your original, byte for byte; only the metadata changed.
- **Inspect Without Cleaning** - Open any image from a file manager or chat to check its metadata without saving anything.
- **Share Without Keeping a Copy** - Share a clean copy without adding a duplicate to your gallery.
- **Private Filenames** - Choose random names (the default), your original filename, or a simple counter. The app warns you when a filename would reveal when a photo was taken.
- **Keep-List and Profiles** - Choose exactly which details to keep, such as date taken, camera model, or copyright, and save the choice as a profile like *Social Post* or *Archive*.
- **Redact Before Sharing** - Crop, black out, or blur faces, addresses, screens, and license plates on the clean copy.
- **Smaller Copies for Sharing** - Optionally shrink or convert clean copies for chat apps. Off by default, so exports stay lossless.
- **Use Without Gallery Access** - Pick photos with Android's photo picker or the share sheet, without granting storage access.
- **Lossless HEIC/HEIF/AVIF Stripping** - Clean modern phone photos without converting them to JPEG or lowering their resolution. Experimental.
- **Keep HDR Photos HDR** - Clean copies of Ultra HDR photos keep their extra brightness information. Experimental.

---

## Contributing

This project is maintained by a single developer. If you have a bug report or a small fix, open an issue or pull request directly. For significant changes, please open an issue first to discuss the approach.

---

## License

MIT License; see [LICENSE](LICENSE) for details.

---

*EXIF Pure is not affiliated with Google, Samsung, or any camera manufacturer. All trademarks belong to their respective owners.*

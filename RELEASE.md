# EXIF Pure v1.4.4

## What's New

### Privacy Fix: Cleaned Copies Could Keep Location
Testing with specially prepared photos showed that cleaned copies kept more than they should. "Remove GPS Only" could leave the coordinates in place and kept location copied into camera maker notes, both modes kept location stored in XMP and IPTC, and "Remove All Metadata" also kept content credentials and some vendor blocks. Exports now keep only an allowed list of data, "Remove GPS Only" refuses to save a photo it can't fully clean, and every copy is checked again before it is saved. If you shared copies made with v1.4.3 or earlier, they may still contain location data.

### See Where a Photo Was Taken
On Android 10 and later, Android hides photo location from apps unless they ask. The inspector, the "Has GPS" filter and the GPS badge now show real location after you tap **Allow** in the GPS row or turn on the filter. This uses a new optional permission (photo location), requested only at that moment. On Android 12 and later, exports still read a copy with location hidden where Android allows it.

### Lock and Settings
"Disable Lock" now asks for your screen lock instead of turning the lock off with no check, and app data is kept out of device-to-device transfers. If saved settings can't be read, they reset instead of crashing the app on every launch, and a brief system error no longer wipes them.

### Smaller Fixes
Sharing from a slow app no longer hangs or freezes the screen. The photo screen uses your default strip mode and no longer crashes when a photo disappears. Converted photos such as HEIC are saved with the right file extension, lossless WebP stays lossless, and large WebP files no longer fail to export. Settings rejects invalid folder names, leftover temporary copies are cleaned up at start-up, and a tap skips the splash screen.

## SHA-256 Checksums

```
cc986f1ca07de85ee1e8802c04ca0d7edc7d89ffd8820bc57f3b2adc8e026b5d  app-release.apk
```

## Installation

Download `app-release.apk` below, verify the SHA-256, then install:

```bash
adb install app-release.apk
```

Or add `https://github.com/x144k/ExifPure` to [Obtainium](https://github.com/ImranR98/Obtainium) for automatic update tracking.

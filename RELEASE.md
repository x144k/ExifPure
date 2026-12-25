# EXIF Pure v1.4.5

**Requires Android 7.0 or later.** Android 6 is no longer supported; v1.4.4 is the last version that runs on it.

## What's New

### Crash Fixes
A photo with damaged EXIF data could crash the app when you opened it, exported it or turned on the "With EXIF" or "Has GPS" filter. The photo screen now tells you the data couldn't be read. Tapping the star or Export no longer crashes when a saved setting can't be read, and a quick double tap on Back no longer leaves a blank screen.

### Better Copies
"Remove All Metadata" now keeps the orientation of JPEG and PNG photos, so copies no longer come out sideways. Large photos that have to be converted, such as HEIC, are usually scaled to fit 4096 pixels instead of being cut to half size. Transparent areas turn white instead of black when AVIF becomes JPEG on Android 14 and later, and when HEIC does on Android 16 and later. "Remove GPS Only" also refuses a few more unusual photos whose location data it can't fully check.

### App Lock
Closing the share sheet, a permission prompt or the delete prompt no longer locks the app again.

### Gallery and Viewer
The open album, search and filters come back after Android closes the app in the background, and your selection is restored reliably. Search now works inside an album. On Android 10, deleting several protected photos asks about each one and tells you how many were deleted. The viewer shows when a photo is loading or can't be opened, and a zoomed photo stays on screen.

### Accessibility
With TalkBack you can select and zoom photos from the actions menu, and hear the result of a share. In Settings, tapping anywhere on a row now works its switch or option. Dates and times follow your phone's format.

## SHA-256 Checksums

```
9fbad307d9c8eb2c700c3f5a17209a5662abd0308144dc124dd2ca60e5ff6155  app-release.apk
```

## Installation

Download `app-release.apk` below, verify the SHA-256, then install:

```bash
adb install app-release.apk
```

Or add `https://github.com/x144k/ExifPure` to [Obtainium](https://github.com/ImranR98/Obtainium) for automatic update tracking.

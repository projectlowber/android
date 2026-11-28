# 3P Compressor — Sleek Android Mobile App (v2)

## Architecture & UX Highlights
- **Top Header Space-Saved Counter:** Displays persistent cumulative storage saved (`Saved: X.X MB` + total compressed file count) directly in the top bar instead of settings/info/search clutter.
- **Tab 1 — Compress (In-Place File Browser):**
  - Browse device folders with multi-select checkboxes.
  - Compressed `.3p` files keep their original media thumbnail/icon with a crisp red **`P` badge** on the top-left corner.
  - Context-aware action button switches automatically between **Compress / Decompress** (original files) and **Extract** (`.3p` files).
  - Replaces files in place only after 100% bit-exact CRC-32 verification succeeds.
- **Tab 2 — Player (Zero-Extraction Media Player):**
  - Custom Android `MediaDataSource` (`ThreePMediaDataSource`) backed by native C++17 `open_3p_stream` / `read_3p_stream` JNI calls.
  - Plays `.3p` audio, video, and photos directly from compressed segments in RAM (`0` bytes written to temporary storage).
- **Tab 3 — 3P Camera:**
  - Captures photos and immediately compresses them into `.3p` format, automatically deleting the uncompressed temporary capture and updating the top **Space Saved** counter.
- **Tab 4 — Library (Indexed `.3p` Fingerprints):**
  - Stores lightweight fingerprints of `.3p` audio, video, and photo files across device storage and launches any item straight into the Zero-Extraction Media Player with one tap.

## Build APK via GitHub Actions
1. Push this directory to GitHub (`main` or `master`).
2. Download **`3P-Compressor-Android-v2-APK`** (`app-release.apk`) from the **Actions** tab.
3. Install on your Android phone:
   ```bash
   adb install -r app-release.apk
   ```

# Varak

A simple, clean e-book reader for Android, by **Hare Labs**. *Varak* means "leaf / page of a book" in Ottoman Turkish, Arabic and Persian.

## Features
- **My books:** Add PDF, EPUB and TXT files from your phone (one by one or by scanning a folder). Covers are extracted automatically; progress and last position are saved.
- **Discover:** Search, download and read free public-domain books from Internet Archive and Project Gutenberg, in any language. Save books without downloading them.
- **Notes & footnotes:** Select text and tap the star to add it to the book's notes; footnotes like (1) open in place as a popup.
- **PDF reader:** Horizontal paging or vertical scrolling, pinch / double-tap zoom, night mode, go to page, tap edges to turn pages.
- **EPUB / TXT reader:** Continuous reading, font size, Light / Sepia / Dark themes, table of contents, remembers your place.
- Share books, "Open with → Varak" from file managers, 13 interface languages.

## Download
Latest APK (always the newest build):
https://github.com/evrek4/Kitupp/releases/latest/download/Varak.apk

## Build
Every push to `main` builds with GitHub Actions and publishes a release containing:
- `Varak.apk` – install directly on a phone
- `Varak.aab` – upload to Google Play Console

Signing: if the repository secrets `KS_B64` (base64 keystore) and `KS_PASS` exist they are used; otherwise `app/kitupp.jks` from the repo is used.

## Privacy
See [PRIVACY.md](PRIVACY.md).



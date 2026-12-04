# WalkTag

Aplikasi Android untuk melengkapi metadata lagu di Sony Walkman NW-A100 series (NW-A105, Android 9).

## Fitur
- Pilih folder musik (memori internal atau microSD). Setiap kali aplikasi dibuka, folder dipindai:
  lagu yang judul/artis/album/cover/liriknya kosong ditandai, file baru diberi label **BARU**.
- Editor tag: judul, artis, album, artis album, tahun, no. trek, genre.
- Cover: dari galeri atau dari iTunes (diubah ke JPEG baseline ≤600 px agar tampil di Walkman).
- Lirik dari LRCLIB (bertimestamp bila ada), disimpan sebagai `NamaLagu.lrc` di folder yang sama
  (format yang dibaca aplikasi Music player Walkman) dan disematkan di tag.
- Lengkapi otomatis: isi yang kosong saja, hanya bila hasil online cocok (judul, artis, durasi).
- Lagu dobel: judul+artis sama dan durasi hampir sama; versi kualitas tertinggi disimpan
  (lossless > bit depth > sample rate > bitrate), sisanya dihapus setelah konfirmasi.

Format: MP3, FLAC, M4A (AAC/ALAC), OGG, WAV, AIFF, DSF (lewat jaudiotagger).

## Build
```
# butuh JDK 17+ dan Android SDK (platform 35)
./gradlew :core:test                 # uji logika + tulis/baca tag pada file audio nyata (butuh ffmpeg)
./gradlew :app:testDebugUnitTest     # jalankan aplikasi di Robolectric + screenshot
./gradlew :app:assembleRelease       # APK di app/build/outputs/apk/release/
```
Keystore rilis: `walktag.keystore` (tidak di-commit). Buat dengan
`keytool -genkeypair -keystore walktag.keystore -alias walktag -keyalg RSA -validity 10000`
dan set `WALKTAG_KS_PASS`. Pemasangan berikutnya harus pakai keystore yang sama agar bisa update.

## Struktur
- `core/` – Kotlin/JVM murni: baca/tulis tag, LRC, duplikat, iTunes/LRCLIB, pemindaian. Teruji di JVM.
- `app/` – UI Jetpack Compose, akses penyimpanan (langsung atau SAF untuk microSD), media scan.

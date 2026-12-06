# WalkTag

Aplikasi Android untuk melengkapi metadata lagu di Sony Walkman NW-A100 series (NW-A105, Android 9).

## Fitur
- Pilih folder musik (memori internal atau microSD). Folder dipindai otomatis sesuai jadwal di Settings
  (bawaan: seminggu sekali; bisa tiap dibuka, harian, bulanan, atau manual lewat ⟳). Lagu yang
  judul/artis/album/cover/liriknya kosong ditandai, file baru diberi label **NEW**. Tampilan aplikasi berbahasa Inggris.
- Setelah setiap perubahan, database pemutar musik langsung di-update: media library Android
  (Sony Music player dan kebanyakan pemutar) dan, bila dipilih di Settings, Poweramp diminta memindai ulang.
- Editor tag: judul, artis, album, artis album, tahun, no. trek, genre.
- Cover: dari galeri atau dari iTunes (diubah ke JPEG baseline ≤600 px agar tampil di Walkman).
- Lirik dari LRCLIB (bertimestamp bila ada), disimpan sebagai `NamaLagu.lrc` di folder yang sama
  (format yang dibaca aplikasi Music player Walkman) dan disematkan di tag.
- Lengkapi otomatis: isi yang kosong saja, hanya bila hasil online cocok (judul, artis, durasi).
  Lagu yang sudah pernah dicari dicatat; folder yang sudah selesai dicek dilewati pada percobaan berikutnya.
  Hanya lagu baru atau yang berubah yang dicari lagi (gangguan koneksi tidak dihitung). Riwayat bisa dihapus
  di Pengaturan, atau centang "Cek ulang yang sudah pernah dicari".
- Cover & lirik dicari dulu di folder lagu (cover.jpg/front.jpg, .txt/.lrc bernama sama), baru ditawarkan dari internet.
  Lagu tanpa cover memakai cover lagu lain dari album yang sama (Poweramp menampilkan album tanpa cover
  bila sebagian lagunya tidak bercover), juga setelah pencarian online hanya cocok untuk sebagian lagu album.
- Cover untuk semua pemutar: setiap selesai pindai, cover yang tidak tampil di sebagian pemutar diperbaiki otomatis
  (PNG/gambar terlalu besar, JPEG progresif, gambar bertanda "Other" bukan "Front cover") menjadi JPEG baseline 600 px
  bertanda Front cover; album CUE tanpa gambar di foldernya diberi `cover.jpg`. Data audio FLAC dicek tidak berubah.
  Poweramp diminta full rescan supaya cover baru tampil. Bisa dimatikan di Settings, atau dijalankan dari menu.
- Terapkan album hasil online ke semua lagu di folder yang sama; genre ikut diisi.
- Rapikan genre: ejaan/bahasa berbeda untuk genre yang sama disatukan (opsional: subgenre ke induknya).
- File rusak: file yang tidak bisa dibuka, plus penanda **May not play** (durasi 0, terpotong, data kosong).
  Bisa hapus file rusak saja, atau seluruh folder yang berisi file rusak (konfirmasi menyebut lagu bagus yang ikut terhapus).
- Organize folders: susun ulang jadi `Artist/Album/lagu` (album artist dulu, "Various Artists" untuk kompilasi,
  subfolder CD1/Disc 2 dipertahankan, lirik & cover ikut). Selalu tampil pratinjau dulu; file tidak pernah ditimpa.
- Import downloads: lagu dan zip baru tanpa DRM (mis. pembelian Bandcamp/Qobuz) di folder Download internal
  dan microSD disalin ke `Artist/Album/lagu`. Tag yang kosong dicari online, lalu cover & lirik dilengkapi. File rusak,
  yang masih diunduh, video .mp4, dan lagu yang sudah ada dilewati. Selalu tampil pratinjau dulu. Salinan di Download internal bisa
  dihapus otomatis (Android 9 tidak mengizinkan WalkTag menghapus file di Download microSD).
- Folder kosong (tanpa file apa pun) di folder musik dihapus otomatis setiap selesai pindai, juga setelah
  menghapus lagu dobel/file rusak. Folder tersembunyi dan folder bawaan Android tidak disentuh; bisa dimatikan di Settings.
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

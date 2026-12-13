# Zafiro5 | Virtual display tanpa permintaan aksesibilitas berulang

Rancangan implementasi, 13 Desember 2026. Acuan kode Zafiro5 `main` pada `c1e1f7e2` dan [Mika pada `feb46dc5`](https://github.com/wangzan101/Mika/tree/feb46dc5bd7ee859dddcf0407b52b987f51d71e8).

## Pengalaman yang dituju

Setelah Shizuku siap, pengguna bisa membuka aplikasi di layar virtual, menutup pratinjau, lalu membukanya lagi dari `/vd` tanpa masuk ke Setelan Aksesibilitas. Jika agen perlu membaca tombol atau mengisi kolom, Zafiro memakai layanan aksesibilitas yang sudah terhubung. Saat Android sedang menyambungkannya kembali, agen menunggu sebentar dan pratinjau tetap bisa dipakai.

Target rilis pertama adalah **nol permintaan aksesibilitas saat membuka atau memakai layar secara manual** dan **nol permintaan ulang selama akses agen masih berlaku**. Jika pengguna mematikan layanan di Android, kendali agen yang membutuhkannya berhenti. Pengguna tetap menentukan kapan ingin mengaktifkannya kembali.

## Temuan dari Mika

| Bukti pada revisi yang ditinjau | Implikasi untuk Zafiro |
| --- | --- |
| [Panduan penyiapan](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/docs/setup-guide.en.md#L93-L108) menyebut opsi untuk mengaktifkan aksesibilitas secara otomatis setelah pemasangan helper. Opsi ini aktif secara bawaan. [Shizuku juga didukung](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/docs/setup-guide.en.md#L259-L265). | Hal ini menjelaskan mengapa pengguna Mika bisa jarang melihat permintaan ulang. Zafiro sudah memiliki Shizuku untuk menjalankan layar virtual. |
| [RunPhoneStage](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/app/src/main/java/com/wangzan101/mika/task/RunPhoneStage.kt#L131-L160) menunggu helper dan layanan aksesibilitas sebelum menyiapkan layar untuk agen. [ScreenCapture](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/app/src/main/java/com/wangzan101/mika/cap/phone/a11y/ScreenCapture.kt#L37-L55) membaca jendela sesuai `displayId`. | Agen Mika tetap memerlukan aksesibilitas untuk mengenali elemen antarmuka. |
| [BuiltinShellRecovery](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/app/src/main/java/com/wangzan101/mika/cap/phone/setup/BuiltinShellRecovery.kt#L125-L184) mengamati status sistem dan sambungan secara terpisah. [AccessibilityRepair](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/core/src/main/kotlin/com/wangzan101/mika/core/device/shell/AccessibilityRepair.kt#L84-L171) memberi jeda 3 detik dan membatasi percobaan pemulihan. | Gunakan satu sumber status dan batas waktu bersama. Untuk Zafiro, tunggu sambungan yang dikelola Android dan hormati pencabutan izin. |
| [ScreenAccessibility](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/app/src/main/java/com/wangzan101/mika/cap/phone/a11y/ScreenAccessibility.kt#L32-L66) membersihkan referensi hanya jika instans masih aktif. [AgentDisplay](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/app/src/main/java/com/wangzan101/mika/cap/phone/display/AgentDisplay.kt#L22-L77) memiliki `ImageReader` sendiri untuk [tangkapan layar](https://github.com/wangzan101/Mika/blob/feb46dc5bd7ee859dddcf0407b52b987f51d71e8/app/src/main/java/com/wangzan101/mika/cap/phone/a11y/ScreenCapture.kt#L119-L131). | Pisahkan umur layar virtual dari umur layanan. Gunakan gambar dari layar virtual itu sendiri. |

## Mengapa permintaan bisa muncul di Zafiro

Ada beberapa tampilan yang mudah tertukar. Penyebab pada perangkat pengguna masih perlu dibuktikan dengan reproduksi. Dari kode, saat persetujuan sudah tercatat dan layanan terhubung, `prepare()` langsung berhasil. Saat izin aktif tetapi layanan belum terhubung, `ensureOne()` melewati permintaan aksesibilitas. Setelah memeriksa izin yang diperlukan, `waitForDriverConnected()` menunggu hingga sekitar 3 detik.

| Yang terlihat | Alur yang ditemukan |
| --- | --- |
| Dialog kendali layar di Zafiro | [PhoneScreenAccess](../app/src/main/java/com/niki914/zafiro/app/screen/PhoneScreenAccess.kt#L40-L83) membaca `phoneUseConsentGranted` sebelum memeriksa koneksi. [XRepo](../app/src/main/java/com/niki914/zafiro/repo/XRepo.kt#L573-L584) menyimpannya. [MainActivity](../app/src/main/java/com/niki914/zafiro/app/MainActivity.kt#L55-L64) memuat ulang nilainya. Proses yang menerima tugas sebelum Activity dibuka bisa membaca nilai awal `false`. Ini hipotesis untuk uji awal proses. |
| Setelan Aksesibilitas Android | [AppScreens.open](../app/src/main/java/com/niki914/zafiro/app/screen/AppScreens.kt#L110-L128) memakai kembali layar percakapan jika ada. Untuk layar baru, `Need.VirtualDisplay` memeriksa aksesibilitas dan overlay sebelum Shizuku. Jika izin belum diberikan, [alur izin](../business/permission/src/main/kotlin/com/niki914/zafiro/business/permission/PermissionManager.kt#L90-L95) dapat berakhir di Setelan. [VirtualDisplayScreen](../app/src/main/java/com/niki914/zafiro/app/screen/VirtualDisplayScreen.kt#L86-L116) memeriksa lagi saat `snapshot`, `image` dan `act`. |
| Permintaan Shizuku atau izin jendela mengambang | [VirtualDisplayController.prepare](../libs/shizuku/src/main/java/com/niki914/shizuku/display/VirtualDisplayController.kt#L58-L81) bisa meminta otorisasi Shizuku. [reopenOverlay](../app/src/main/java/com/niki914/zafiro/app/screen/AppScreens.kt#L200-L220) memeriksa overlay saat pratinjau dibuka. Keduanya punya status sendiri. |
| Pesan singkat untuk memeriksa izin | [VirtualDisplayPageRoute](../app/src/main/java/com/niki914/zafiro/app/ui/route/VirtualDisplayPageRoute.kt#L45-L54) membuang detail `Failed.code`. Kegagalan membuat layar, layanan Shizuku terputus, dan penolakan izin berakhir dengan pesan yang sama. |

Untuk mereproduksi keluhan, bedakan dua tindakan di [HomeChatViewModel](../app/src/main/java/com/niki914/zafiro/app/ui/model/home/HomeChatViewModel.kt#L328-L350). Menutup kartu lalu menjalankan `/vd` membuka pratinjau dari sesi yang masih hidup. Memilih **Akhiri** lalu menjalankan `/vd` dan memilih aplikasi membuat sesi baru. Jika permintaan hanya muncul pada alur kedua, periksa `Need.VirtualDisplay`. Jika muncul pada alur pertama, cek izin overlay dan operasi agen yang berjalan bersamaan.

Rekam di log debug jenis pemicu, operasi, status persetujuan, `enabled`, `connected`, status Shizuku, status overlay, durasi tunggu, jenis permintaan yang benar-benar dibuka dan kode hasil. Bedakan pemeriksaan `status()` dari dialog atau perpindahan ke Setelan. Jangan catat isi layar, teks percakapan atau gambar.

## Rancangan akses per operasi

| Operasi | Yang harus siap | Jika belum siap |
| --- | --- | --- |
| Membuat layar dan menjalankan aplikasi pilihan pengguna | Percakapan pemilik dan Shizuku yang sudah diizinkan | Tampilkan masalah Shizuku atau peluncuran aplikasi yang spesifik. |
| Membuka kembali kartu pratinjau | Layar yang masih valid dan izin overlay | Tawarkan izin overlay saat pengguna membuka kartu. Layar tetap tersimpan jika ditolak. |
| Sentuhan manual dan tombol Kembali pada kartu | Layar milik percakapan aktif dan koneksi pengendali yang valid | Hentikan input jika layar hilang. Jangan kirim ke layar utama. |
| Agen membuka aplikasi atau meminta gambar layar virtual | Persetujuan Phone Use, layar yang valid dan Shizuku. Gambar juga memerlukan frame yang sesuai. | Beri kode masalah yang sesuai. Pengambilan gambar tidak membuka Setelan. |
| Agen membaca elemen, mencari, mengetik atau melakukan `screen_operation` | Persetujuan Phone Use dan layanan aksesibilitas aktif serta terhubung ke jendela tujuan | Tunggu sambungan jika sudah diaktifkan. Jika dimatikan, tampilkan satu pilihan penyiapan. |
| Kendali layar utama `phone` | Kebijakan `PhoneDisplayScreen` yang berlaku | Tetap terpisah dari layar virtual. Kegagalan layar virtual tidak memindahkan tugas ke layar utama. |

## Penyiapan pertama dan pemulihan

1. **Penggunaan manual.** Saat pengguna memilih aplikasi dari `/vd`, periksa Shizuku. Jika akses belum diberikan, tawarkan penyiapan Shizuku sekali dari tindakan itu. Periksa overlay saat pengguna membuka pratinjau. Menutup kartu atau mengakhiri layar tidak menghapus pilihan pengguna.
2. **Tugas agen pertama.** Pakai persetujuan Phone Use yang tersimpan jika ada. Untuk pembacaan elemen pertama, periksa apakah layanan sudah aktif. Saat perlu penyiapan, tunjukkan satu tindakan di percakapan yang meminta akses. Pengguna bisa mengaktifkannya melalui Setelan. Selaraskan [onboarding](../app/src/main/java/com/niki914/zafiro/app/ui/model/OnboardingPreferencesViewModel.kt#L93-L131) supaya kesiapan membaca elemen dan menampilkan kartu dilaporkan terpisah. Overlay yang belum aktif tidak menghalangi pembacaan elemen di layar virtual.
3. **Kembali dari Setelan.** Gunakan hasil pemeriksaan ulang dari [JumpSettingsHandler](../business/permission/src/main/kotlin/com/niki914/zafiro/business/permission/UiHandlers.kt#L131-L164) lalu tunggu koneksi. Jika tugas masih aktif dan layar masih milik percakapan yang sama, lanjutkan operasi yang belum dikirim. Jika pengguna menolak atau menutup penyiapan, akhiri penantian dan simpan status perlu tindakan. Hanya pilihan pengguna atau perubahan status sistem yang membuka kesempatan penyiapan berikutnya.
4. **Layanan terputus.** Mika dapat mengaktifkan kembali layanan lewat helper. Rancangan Zafiro mengandalkan penyambungan kembali oleh Android selama izin masih aktif. Jika Android tidak menyambungkan layanan, tombol coba lagi memeriksa status tanpa meluncurkan Setelan. Tawarkan akses ke Setelan sebagai tindakan terpisah. Pratinjau manual tetap tersedia selama Shizuku dan overlay siap.

## Urutan implementasi

### 1. Pisahkan pembukaan layar dari kendali agen

- Di `PhoneScreenAccess`, pisahkan pemeriksaan persetujuan dari pemeriksaan kesiapan aksesibilitas. Pertahankan `Control` dan `Capture` untuk layar utama. Buat jalur khusus untuk membuka layar virtual, mengambil gambar virtual dan menjalankan operasi agen pada layar virtual. Pemeriksaan rutin hanya membaca status. Permintaan izin dilakukan dari tindakan penyiapan pengguna.
- Di [VirtualDisplayViewModel](../app/src/main/java/com/niki914/zafiro/app/ui/model/VirtualDisplayViewModel.kt#L80-L110), pisahkan pemilihan aplikasi manual dari persetujuan global Phone Use. Sediakan jalur internal `openFromPicker` untuk tindakan manual. Gunakan jalur ini juga untuk mengganti aplikasi dari kartu. Kedua jalur sekarang memanggil `screen.show()` yang memeriksa persetujuan agen. Bagikan fungsi peluncuran setelah pemeriksaan masing-masing agar pergantian aplikasi tidak memicu dialog agen.
- Jalur publik `Screens.open`, `show`, `image`, `snapshot` dan `act` milik agen tetap memeriksa persetujuan, termasuk ketika layar manual sudah ada. Sumber permintaan ditentukan oleh pemanggil aplikasi dan tidak dapat dipilih melalui argumen model.
- Pertahankan persetujuan lama yang sah. Gunakan satu penulis untuk keputusan `ScreenControlConsent` dari agen. [HomeChatViewModel](../app/src/main/java/com/niki914/zafiro/app/ui/model/home/HomeChatViewModel.kt#L180-L187) cukup meneruskan keputusan ke peminta. Pada permintaan pertama per proses, pastikan nilai tersimpan telah dibaca sebelum memutuskan perlu dialog. Jika pembacaan gagal, laporkan kegagalan memuat pengaturan. Gabungkan permintaan bersamaan dan hentikan percobaan otomatis setelah penolakan sampai pengguna memilih mencoba lagi.
- Pisahkan pemeriksaan pasif Shizuku dari permintaan otorisasi interaktif di `VirtualDisplayController.prepare`. Gunakan kembali `PermissionManager` untuk penyiapan di depan pengguna. Bedakan layanan mati, otorisasi ditolak dan kegagalan koneksi. Di `AppScreens`, lakukan penantian di luar `gate`, lalu periksa ulang kepemilikan dan keberadaan layar di dalam `gate`. Pertahankan satu layar per percakapan dan satu pengendali bersama.

### 2. Pertahankan pratinjau dan navigasi manual

- [VirtualDisplayCard](../app/src/main/java/com/niki914/zafiro/app/screen/VirtualDisplayCard.kt#L147-L180) memakai konteks aplikasi dan `TYPE_APPLICATION_OVERLAY`. Pindahkan tanggung jawab menampilkan dan menyembunyikan kartu ke `AppScreens`. Putusnya [ZafiroAccessibilityService](../app/src/main/java/com/niki914/zafiro/mod/feat/ZafiroAccessibilityService.kt#L13-L54) cukup melepas penunjuk layar utama dan koneksi aksesibilitas. Periksa izin overlay sebelum memasang kembali kartu secara pasif. Tandai kartu tampil hanya setelah `bind()` berhasil. Jika gagal, jeda pratinjau dan pertahankan sesi.
- Sentuhan manual sudah melalui `controller.injectTouch`. Tombol Kembali masih memanggil [screen.act](../app/src/main/java/com/niki914/zafiro/app/screen/AppScreens.kt#L310-L330), yang menghasilkan snapshot setelah aksi. Beri `VirtualDisplayController` dan layanan AIDL operasi Kembali khusus untuk layar virtual miliknya. Validasi `displayId` dan pemilik, kembalikan status, pertahankan larangan tombol global. Tombol Home pada kartu tetap membuka pemilih aplikasi.
- Jika koneksi pengendali Shizuku mati, batalkan operasi tertunda dan lepaskan layar yang sudah tidak valid, termasuk frame dan pemetaan percakapan. Jangan mengembalikan `Opened` dari entri lama. Jika hanya aksesibilitas yang putus, pertahankan layar Shizuku beserta aplikasinya.

### 3. Tunggu sambungan aksesibilitas tanpa meminta izin berulang

Tambahkan `AccessibilityReadiness` di `app/screen`, satu instans untuk proses utama. `enabled` berasal dari `PermissionManager.status(ACCESSIBILITY)` untuk komponen Zafiro. [SystemAccessibilityDriver](../accessibility/src/main/java/com/niki914/zafiro/accessibility/driver/AccessibilityDriver.kt#L95-L113) saat ini hanya mengecek apakah referensi layanan terisi. Tambahkan `StateFlow` untuk memublikasikan `connected` saat instans berubah. Amati perubahan izin melalui `business/permission` dan segarkan saat kembali dari Setelan. [Android mengelola siklus hidup layanan](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#lifecycle). Jangan menyimpan status koneksi ke disk.

| Status | Keputusan untuk operasi yang membutuhkan aksesibilitas |
| --- | --- |
| Aktif dan terhubung | Lanjutkan segera. Jika jendela virtual belum tersedia, laporkan masalah jendela. |
| Aktif dan belum terhubung | Semua pemanggil berbagi satu penantian berbasis peristiwa. Usulan awal 3 detik. Jika izin masih aktif, tampilkan status menunggu dan lanjutkan sampai total 8 detik. Hentikan saat tersambung, semua pemanggil membatalkan, atau izin berubah. |
| Batas waktu tercapai | Kembalikan `SERVICE_NOT_CONNECTED`. Tawarkan pemeriksaan ulang. Panggilan agen berikutnya tidak memulai siklus tunggu baru sampai status berubah atau pengguna mencoba lagi. |
| Belum aktif atau dicabut | Kembalikan `ACCESSIBILITY_UNAVAILABLE`. Sediakan satu tindakan di aplikasi untuk membuka Setelan jika pengguna menginginkannya. Hormati penolakan dan hentikan operasi agen terkait. |
| Status tidak diketahui | Segarkan sekali, kemudian laporkan status yang belum dapat dipastikan tanpa meminta izin. |

Tangani `onServiceConnected`, `onUnbind` dan `onDestroy`. Lepas hanya instans yang masih terdaftar agar callback lama tidak memutus koneksi baru. Saat koneksi berganti, bersihkan `DisplayNodeTable`, cache node mentah dan YAML di `A11yDisplayPort`. Minta snapshot baru sebelum menggunakan token elemen. Jika koneksi hilang setelah aksi dikirim, laporkan bahwa hasil belum terverifikasi. Jangan mengulangi tap atau input secara otomatis.

### 4. Pisahkan gambar layar virtual dari pembacaan elemen

[VirtualDisplayFrames](../app/src/main/java/com/niki914/zafiro/app/screen/VirtualDisplayFrames.kt#L22-L46) sudah menerima gambar lewat `ImageReader`. Saat ini pratinjau berhenti ketika kartu ditutup dan ukuran kecilnya bisa hanya 360 piksel. `VirtualDisplayScreen.image()` masih memakai `driver.takeScreenshot` melalui `A11yDisplayPort`.

Tambahkan pengambilan satu frame resolusi penuh pada thread pembaca yang sama. Saat kartu tersembunyi, layani permintaan sekali lalu kembali ke mode jeda. Potong padding baris, salin piksel sebelum buffer dipakai ulang, dan buat `ImageFrame` berisi PNG sesuai `displayId` dan dimensi asli. Tolak frame dari aplikasi sebelumnya setelah pergantian aplikasi. Batalkan permintaan saat layar dilepas. Jika frame baru tidak tersedia atau konten dilindungi, kembalikan kesalahan tanpa mengambil gambar layar utama.

Operasi agen berbasis koordinat tetap memerlukan aksesibilitas pada rilis pertama. [A11yDisplayScreen](../accessibility/src/main/java/com/niki914/zafiro/accessibility/port/A11yDisplayScreen.kt#L127-L135) membuat snapshot setelah setiap aksi berhasil, dan [ActResult.Done](../business/screen/src/main/java/com/niki914/zafiro/api/screen/ScreenActions.kt#L36-L40) mewajibkan snapshot. Mengubah kontrak ini perlu rancangan terpisah untuk hasil aksi tanpa pohon elemen.

### 5. Sampaikan alasan yang tepat kepada pengguna dan agen

- Gunakan `VirtualDisplayEffect.Failed.code` untuk memilih pesan spesifik. Bedakan `SHIZUKU_UNAVAILABLE`, `SHIZUKU_DENIED`, `SHIZUKU_BIND_FAILED`, `DISPLAY_FAILED` dan `OVERLAY_REQUIRED`. Pertahankan `IN_USE_ON_MAIN`. Simpan status koneksi di State ViewModel dan gunakan Effect untuk navigasi satu kali. Perbarui resource di semua bahasa aplikasi dan jelaskan kebutuhan izin terpisah saat onboarding.
- [ScreenOperationBuiltin](../agent-runtime/src/main/java/com/niki914/zafiro/chat/agentic/buildin/impl/ScreenOperationBuiltin.kt#L116-L149) menyatukan semua kegagalan pembacaan menjadi `CAPTURE_FAILED`. Tambahkan kode opsional pada `ScreenTreeUnavailable` dengan nilai bawaan yang kompatibel. Teruskan kode spesifik melalui `read`, `search` dan hasil aksi. `ScreenshotBuiltin` sudah meneruskan kode `ScreenImageUnavailable`.
- Sesuaikan [panduan phone-use](../app/src/main/assets/skills/phone-use/SKILL.md#L18-L32) agar agen berhenti pada masalah izin, membedakan pohon kosong dari layanan terputus, dan meminta pilihan pengguna sebelum memakai layar utama. Uji pembaruan skill bawaan tanpa menimpa versi yang disunting pengguna.

## Verifikasi sebelum rilis

| Skenario | Hasil yang diharapkan |
| --- | --- |
| Shizuku dan overlay siap, aksesibilitas mati. Buka aplikasi, sentuh, tekan Kembali, sembunyikan kartu lalu buka lagi lewat `/vd` 10 kali. | Tidak ada permintaan aksesibilitas atau perpindahan ke Setelan. Sesi, aplikasi dan ID layar tetap sama. |
| Dengan kondisi izin yang sama, pilih **Akhiri**, buka `/vd` lalu pilih aplikasi lagi. Ulangi 10 kali di percakapan yang sama. | Sesi lama dilepas dan layar dibuat ulang setiap kali. Jumlah permintaan aksesibilitas dan pembukaan Setelan tetap nol. Buktikan pembuatan ulang lewat kejadian `release` dan `create` karena Android dapat memakai ulang ID. |
| Layar dibuka manual, kemudian agen pertama kali meminta kendali | Persetujuan agen tetap diperlukan. Setelah penyiapan berhasil, buka layar di percakapan baru dan jalankan `read`, `search` dan `set_text` berulang kali tanpa permintaan ulang. |
| Izin aktif, tetapi layanan tidak tersambung sampai batas waktu | Satu hasil `SERVICE_NOT_CONNECTED` tanpa membuka Setelan. Jika Android menyambung kemudian, pembacaan berikutnya berhasil tanpa menutup layar. |
| Overlay ditolak, lalu kartu diminta lagi | Layar tetap hidup. Hanya pilihan penyiapan overlay yang relevan. Tidak ada kartu yang dilaporkan aktif jika pemasangan gagal. |
| Persetujuan sudah tersimpan, tugas dimulai sebelum `MainActivity` | Nilai tersimpan terbaca dan dialog persetujuan tidak muncul lagi. |
| Agen meminta pembacaan saat aksesibilitas mati. Pengguna kembali dari Setelan tanpa mengaktifkannya, lalu agen mencoba lagi. | Setelan hanya terbuka sekali atas tindakan pengguna. Agen berikutnya menerima status perlu tindakan tanpa dialog tambahan. Setelah pengguna mengaktifkannya, tugas yang masih berlaku bisa membaca layar. |
| Dua percakapan meminta kendali bersamaan saat layanan terputus lalu tersambung | Satu penantian bersama, dua layar terisolasi. Pembatalan satu tugas tidak membatalkan tugas lain. Token lama ditolak. |
| Pengguna mencabut akses saat agen bekerja atau menolak penyiapan | Tidak ada permintaan ulang otomatis, aksi ganda, aktivasi kembali, atau peralihan ke `phone`. |
| Shizuku mati lalu aktif lagi | Pesan menyebut Shizuku. ID lama tidak dipakai lagi. Pembukaan berikutnya membuat sesi yang valid. |
| Kartu tersembunyi, aplikasi berubah, gambar diminta, lalu sesi ditutup | Frame berasal dari aplikasi dan layar yang benar atau gagal secara eksplisit. Pembaca kembali jeda dan dilepas saat sesi berakhir. |
| Komponen debug dan rilis, Android sebelum API 30 dan API 30 ke atas | Periksa komponen aplikasi yang tepat. Jika API pembacaan jendela per layar tidak tersedia, laporkan keterbatasan tersebut tanpa meminta izin berulang. |

Perbarui `PhoneScreenAccessTest.virtualDisplayRequestsConsentAndPermissionsOnApproval`, yang saat ini mengharuskan permintaan aksesibilitas dan overlay saat membuka layar. Pertahankan pengujian persetujuan layar utama. Cakup pergantian instans layanan, waktu tunggu, pembatalan, penolakan dan pemetaan kode pada `A11yDisplayScreenTest`, `ScreenToolsTest` serta pengujian koordinator. Jalankan juga `PermissionEntryGuardTest`.

Tambahkan pengujian terarah ke [Build APK](../.github/workflows/build.yml#L42-L51) di GitHub Actions. Langkah uji saat ini hanya memilih `ProviderSpecTest`. Verifikasi perilaku dialog dan koneksi pada perangkat Android standar serta perangkat dengan ROM yang digunakan pelapor. Ukur jumlah pembukaan Setelan, jumlah dialog per jenis dan waktu pulih. Semua angka di bagian verifikasi adalah target pengujian, belum berupa hasil pengukuran perangkat.

# Zafiro5 2.2.0 dengan Shizuku dan pemulihan Accessibility

Rancangan 13 Desember 2026. Dokumen ini menggantikan [rancangan VD sebelumnya](https://github.com/zuher5/zafiro5/blob/4d5d12ef442c6b7968c7f4e4160c076c5ee05d25/docs/VIRTUAL_DISPLAY_ACCESS.md) untuk integrasi 2.2.0. Angka waktu dan hasil uji di bawah adalah target implementasi.

## Pengalaman pengguna

Pengguna menjalankan Shizuku, memberi Zafiro akses sekali, lalu memilih **Aktifkan dan pulihkan Aksesibilitas otomatis** bila ingin memakai kendali agen. Zafiro mencoba mengaktifkan layanannya melalui Shizuku saat Android mengizinkan. Begitu layanan tersambung, agen dapat membaca antarmuka. Saat koneksi putus, Zafiro mencoba memulihkannya dan menampilkan kemajuan di tempat pengguna memulai tugas.

Pengguna yang hanya ingin memakai `/vd` bisa langsung memilih aplikasi dan orientasi. Menyentuh layar, menekan Kembali, mengganti aplikasi dan membuka ulang kartu tidak meminta Aksesibilitas. Izin tampil di atas aplikasi lain hanya diperlukan untuk kartu mengambang dan penunjuk di layar utama.

Shizuku menjadi satu-satunya jalur kendali VD. Sui tetap kompatibel karena menyediakan antarmuka Shizuku yang sama. Zafiro tidak mengelola Wireless Debugging, port, kode pairing atau koneksi ADB. Cara menjalankan Shizuku di perangkat tetap menjadi pilihan pengguna.

## Dasar integrasi upstream

| Sumber | Peran |
| --- | --- |
| [Zafiro5 `main` 2.1.1](https://github.com/zuher5/zafiro5/commit/c1e1f7e2cbaeb9c404027b8f96c6e7194c3adfd1) | Dasar cabang baru `feat/upstream-2.2-shizuku`. `versionCode` saat ini 33. |
| [Upstream 2.2.0](https://github.com/niki914/zafiro/releases/tag/v22-2.2.0) | Tag `v22-2.2.0` di `257f8ea0` memuat 96 commit sejak acuan bersama `bd3767ef`. [Dua commit berikutnya](https://github.com/niki914/zafiro/compare/257f8ea0...a73cb772) hanya mengubah README. Target merge `upstream/main` yang diperiksa adalah `a73cb772`. |
| [Eksperimen VD Zafiro5](https://github.com/zuher5/zafiro5/commit/4d5d12ef442c6b7968c7f4e4160c076c5ee05d25) | Ambil bagian kendali manual, pengambilan gambar, persetujuan, pengamatan koneksi dan pengujiannya secara selektif setelah merge. |

Simulasi `git merge-tree` menemukan 10 file berkonflik dari `main` dan 23 dari `feat/virtual-display-access`. Memulai dari `main` menghindari 13 konflik tambahan dan menjaga implementasi ADB di cabang eksperimen. Angka ini hanya mencakup konflik teks. Perubahan kontrak Kotlin dan perilaku izin tetap perlu diperiksa setelah merge.

### Keputusan saat menggabungkan kode

| Area | Keputusan |
| --- | --- |
| Aplikasi dan rilis | Pertahankan `com.niki914.zafiro`, akhiran debug `.debug`, ikon merah, workflow fork dan skrip rilis yang mengarah ke `origin`. Usulan versi berikutnya `2.2.0` dengan `versionCode` 34. Pertahankan `TELEMETRY_BASE_URL` kosong secara bawaan, termasuk untuk telemetri v3. |
| Provider dan percakapan | Gabungkan header LLM dan pembersihan konfigurasi upstream di `ConfigureState` dan `SavedConfigDetailContent`. Pertahankan KiloCode Free sebagai default, OpenCode PI, aturan API key kosong melalui `ProviderSpec`, hapus konfigurasi aktif, geser kanan untuk mengganti nama dan kiri untuk menghapus. Periksa `ConversationEntities`, `MainActivity` dan pemulihan riwayat lama. |
| Fitur upstream | Ikutkan CodeMode, LaTeX, Dynamic Hooks beserta persetujuan tersendiri, Breeno hingga 13.5.2, alat tulis dan sunting file, Python lewat MCP, perbaikan SSH serta opsi optimasi baterai. Pilihan Shizuku khusus untuk VD dan pemulihan Aksesibilitas. |
| Virtual Display | Terima dukungan Sui, orientasi, pemetaan sentuhan dan transfer sesi saat fork, regenerate dan rewind. Satukan dengan kendali manual, Kembali per layar, pratinjau dan screenshot `ImageReader` dari cabang eksperimen. |
| Pengujian | Pertahankan cakupan kedua sisi di `ConversationRepoTest`, `BackupApplyTest` dan `AgentImplTest`. Sesuaikan pengujian VD dengan kontrak upstream dan pemeriksaan izin baru. |

Bagian eksperimen yang dilewati mencakup `WirelessDebugging`, `WirelessDisplayMain`, dependensi langsung `libadb-android` dan Conscrypt, aturan R8 terkait, pilihan transport serta seluruh formulir pairing. `AppStateSettingsCodec` sudah mengabaikan kunci asing. Uji bahwa data lama dengan `wireless_virtual_display=true` tetap bisa dibaca, tidak memilih ADB dan tidak dianggap menyetujui pemulihan.

## Penyiapan dan pemulihan

### Tiga keputusan yang berbeda

1. **Izinkan Shizuku** memberi Zafiro akses ke layanan Shizuku. Hanya tombol penyiapan di depan pengguna yang boleh memunculkan dialog otorisasi. Periksa Binder lebih dulu agar Sui tanpa aplikasi Shizuku Manager terdeteksi.
2. **Izinkan kendali agen** menyimpan persetujuan Phone Use. Pertahankan pilihan yang sah. Membuka VD manual, melewati onboarding, memulihkan cadangan, atau mendapati izin sistem sudah aktif tidak boleh memberikan persetujuan baru. Baca keputusan tersimpan sebelum tugas pertama, termasuk saat `MainActivity` belum dibuka.
3. **Aktifkan dan pulihkan Aksesibilitas otomatis** adalah pilihan lokal yang awalnya mati. Jelaskan kemampuan membaca dan bertindak pada layar sebelum pengguna memilihnya. Saat diaktifkan dengan persetujuan agen dan Shizuku siap, mulai aktivasi pertama saat itu juga. Jika layanan sudah tersambung, cukup simpan pilihan. Mematikan opsi menghentikan pemulihan dan membatalkan percobaan tertunda. Pengguna tetap bisa mengatur layanan melalui Android.

Tampilkan ketiganya di **Setelan Umum → Kendali layar**. `/vd` dan kartu percakapan yang tertahan membuka pengaturan yang sama. Gunakan `SettingsPageSpec`, `pageViewModel`, `ConsentDialog` dan komponen `ui-kit`. Status dan dialog terbuka berada di State. Navigasi ke Setelan sistem hanya terjadi lewat Effect setelah ketukan pengguna. Sediakan teks dalam delapan bahasa aplikasi.

### Contoh alur pada ponsel

- **Baru memasang Zafiro.** Pengguna memilih aktivasi otomatis. Bila Shizuku belum siap, panel menunjukkan langkah yang kurang. Setelah pengguna menjalankan dan mengizinkan Shizuku, lanjutkan permintaan aktivasi yang sama selama penyiapan masih aktif. Menutup penyiapan membatalkan permintaan tertunda. Jangan simpan permintaan yang belum selesai untuk dijalankan saat boot.
- **Agen sedang membaca halaman.** Bila sambungan putus dan belum kembali setelah 3 detik, kartu menampilkan “Menyambungkan kembali Aksesibilitas · 1/2” dan tombol **Batalkan**. Setelah pulih, agen membaca ulang halaman sebelum menggunakan elemen. Pembatalan tidak menutup VD.
- **Ponsel baru dinyalakan ulang.** Begitu pengguna membuka perangkat dan Shizuku tersedia, periksa status saat Zafiro berjalan. Pengguna dengan izin yang masih aktif dapat langsung melanjutkan lewat tugas baru. Bila Android menunjukkan layanan mati dan opsi otomatis menyala, Zafiro mengaktifkannya lagi lewat Shizuku tanpa membuka Setelan.

### Keputusan berdasarkan kondisi sebenarnya

| Kondisi | Respons Zafiro |
| --- | --- |
| Pengguna memilih aktivasi pertama dan Shizuku sudah diizinkan | Minta aktivasi layanan Zafiro untuk instalasi ini. Konfirmasi status Android dan sambungan layanan. Bila Android memerlukan tindakan pengguna, tampilkan **Buka Setelan Aksesibilitas** sekali di panel. |
| Layanan aktif dan tersambung | Lanjutkan langsung. Periksa kembali pemilik layar dan ketersediaan jendela tujuan. Pohon elemen yang kosong tidak memicu pemulihan layanan. |
| Layanan aktif tetapi terputus | Beri Android waktu untuk menyambung sendiri. Bila opsi otomatis aktif, jalankan satu siklus pemulihan bersama melalui Shizuku yang sudah diizinkan: tulis ulang daftar layanan aktif agar Android membangun sambungan baru. Selama itu kartu dan sentuhan manual tetap berfungsi. |
| Layanan dimatikan, persetujuan dicabut, atau status tak bisa dipastikan | Hentikan operasi terkait. Bila opsi otomatis dan persetujuan masih aktif, aktifkan lagi layanan yang hilang dari daftar Android lewat Shizuku. Bila opsi otomatis mati atau persetujuan dicabut, tunggu pengguna. Saat status tak diketahui, baca ulang sekali tanpa mengubah izin. |
| Shizuku berhenti atau otorisasinya dicabut | Hentikan percobaan lewat Shizuku. Tampilkan **Jalankan Shizuku** atau **Izinkan Shizuku** sesuai penyebabnya. Lepaskan VD yang kehilangan pengendali. Koneksi Aksesibilitas yang masih sah di layar utama tetap dapat digunakan. |
| HP baru menyala atau aplikasi diperbarui | Periksa lagi saat proses utama berjalan setelah perangkat dibuka dan Shizuku tersedia. Jika Shizuku perlu dijalankan ulang, tunggu pengguna menjalankannya. Jangan melanjutkan tugas lama yang sudah dibatalkan. |
| Pemulihan gagal | Sampaikan alasan terakhir, jumlah percobaan dan tindakan **Coba lagi**. Bila pemulaian ulang paket dijalankan, pengguna membuka Zafiro lagi dan siklus baru dimulai. Hentikan pengulangan sampai layanan benar-benar tersambung atau pengguna meminta percobaan baru. |

Android tidak selalu memberi tahu penyebab hilangnya layanan dari daftar aktif. Mika juga mencoba mengaktifkan layanan yang hilang dari daftar. Bila opsi otomatis menyala, persetujuan masih ada, perangkat tidak terkunci dan Shizuku sudah diizinkan, Zafiro mengaktifkan lagi layanan tersebut lewat Shizuku. Bila salah satu syarat tidak terpenuhi, aktivasi menunggu pengguna agar keputusan mematikan layanan di Android tetap berlaku. Pada perangkat yang membatasi aktivasi, pengguna menyelesaikannya melalui Setelan Android.

### Waktu tunggu bersama

Gunakan satu koordinator di proses utama untuk layar fisik dan semua VD. Waktu dihitung sejak gangguan pertama dengan jam monoton. Permintaan baru bergabung ke siklus berjalan dan memakai sisa waktunya.

| Tahap | Batas yang diusulkan |
| --- | --- |
| Sambung kembali secara alami | 3 detik sebelum upaya pemulihan. Segera selesai bila layanan kembali. |
| Pemulihan aktif | Maksimal 2 percobaan per gangguan, tunggu koneksi hingga 8 detik per percobaan, jeda 5 detik sebelum percobaan kedua. Periksa ulang kelayakan sebelum setiap percobaan. |
| Pemulihan terakhir | Bila layanan terdaftar tetapi Android tidak pernah menyambungkannya setelah kedua percobaan, jalankan satu kali pemulaian ulang paket lewat Shizuku agar sambungan mati dibuang, lalu daftarkan layanan lagi. |
| Penantian tugas | Tunggu biasa hingga 5 detik. Perpanjang hanya selama pemulihan benar-benar berjalan. Batas total 29 detik termasuk waktu yang sudah lewat, komunikasi Shizuku dan jeda. Tenggat tugas yang lebih pendek tetap berlaku. |
| Penghentian | Penolakan, pencabutan, perangkat terkunci, tugas terakhir dibatalkan atau target berpindah menghentikan pekerjaan yang tak lagi berlaku. Gangguan yang sama tidak mendapat anggaran baru karena pergantian halaman atau panggilan tool berulang. |

Pemicu yang relevan adalah pilihan aktivasi pengguna, permintaan agen yang memerlukan Aksesibilitas, perubahan sambungan layanan ketika kendali agen sedang digunakan, serta kembalinya Shizuku atau aplikasi ke depan saat ada operasi yang menunggu. Pembukaan manual `/vd` sendiri tidak memulai aktivasi. Hindari polling permanen. Saat dua percakapan menunggu, pembatalan satu percakapan melepas penunggunya saja.

### Bukti bahwa pemulihan bekerja

Uji lebih dulu pada satu perangkat dengan Shizuku yang sudah diizinkan. Pisahkan permintaan **aktivasi pertama** dari permintaan **sambungkan ulang** untuk layanan yang masih aktif. Android yang mengikat instans layanan. Sambung ulang memakai penulisan ulang daftar layanan aktif, bukan mengubah status komponen paket, karena perubahan status komponen meninggalkan sambungan mati. Jika perangkat tidak menyediakan cara untuk meminta penyambungan ulang, akhiri upaya aktif dan andalkan pemulaian ulang paket sebagai langkah terakhir. Jangan menghitung pemeriksaan status berulang sebagai upaya pemulihan.

| Hasil yang dicatat | Bukti minimum |
| --- | --- |
| Pulih sendiri | Status aktif dan sambungan kembali sebelum permintaan pemulihan pertama dikirim. |
| Tersambung setelah bantuan Shizuku | Ada permintaan yang diterima, kemudian `onServiceConnected()` dari generasi baru, status masih aktif dan pembacaan pada aplikasi uji berhasil. Catat waktunya terpisah dari kasus pulih sendiri. |
| Perlu tindakan pengguna | Sistem meminta konfirmasi, kemampuan pemulihan tidak tersedia, atau layanan tetap putus saat batas waktu tercapai. Catat alasan terakhir dan pastikan tidak ada percobaan lanjutan otomatis. |
| Akses dihentikan | Pengguna mencabut izin atau membatalkan tugas. Tidak ada input baru dan keputusan ini dikeluarkan dari perhitungan keberhasilan pemulihan. |

Untuk membandingkan dengan Mika, gunakan aplikasi uji, kondisi Shizuku dan jenis gangguan yang sama. Ulangi tiap gangguan sepuluh kali, laporkan jumlah keberhasilan per kategori dan median waktu sampai pembacaan pertama berhasil. Bila layanan tersambung tetapi jendela tujuan tidak tersedia, laporkan kegagalan pembacaan secara terpisah. Ini mencegah percobaan pemulihan baru hanya karena aplikasi belum selesai dimuat.

## Perubahan per komponen

1. **`business/permission`**. Pisahkan pemeriksaan pasif, penyiapan interaktif dan pemulihan tanpa dialog. Rantai bawaan `PermissionManager` dapat mencoba root dan membuka Setelan. `ShizukuHandler.request()` juga dapat meminta otorisasi ulang. Tambahkan operasi khusus melalui `PermissionManager` yang hanya memakai Shizuku yang masih diizinkan, memeriksa ulang otorisasi saat eksekusi dan mengembalikan alasan kegagalan. Berlakukan juga pada alur `Control` dan `Capture` layar utama agar tidak muncul dialog dari jalur lain.
2. **`TargetStatus`, `ShellGrants` dan `SystemAccessibilityDriver`**. Pisahkan `enabled` untuk komponen instalasi saat ini dan `connected` dari instans layanan aktif. Kode lama menilai aktivasi dari hasil perintah. Baca ulang status dan tunggu `onServiceConnected()` sebelum menyatakan siap. Permintaan aktivasi yang sama pada layanan yang sudah aktif belum membuktikan penyambungan ulang. Jika perangkat tidak mendukung pemulihan sambungan, berhenti dengan alasan yang jelas. Pertahankan layanan aksesibilitas lain dan gunakan `ComponentName` dari `AppServices` agar debug dan rilis terisolasi.
3. **`AccessibilityReadiness` dan `PhoneScreenAccess`**. Kembangkan penantian `3 + 5` detik di cabang eksperimen menjadi koordinator berbasis peristiwa di atas. Amati perubahan izin, generasi layanan, status Shizuku dan pembatalan. Simpan fase, waktu mulai, jumlah percobaan dan hasil terakhir dalam satu `StateFlow`. Jangan tahan kunci `AppScreens` saat menunggu. Batasi aktivasi awal pada tindakan penyiapan pengguna. Agen dan CodeMode hanya boleh menunggu kesiapan yang sudah diizinkan.
4. **`XRepo`, onboarding dan cadangan**. Gunakan satu penulis keputusan Phone Use. Hapus pemberian persetujuan implisit dari `VirtualDisplayViewModel` dan jalur selesai onboarding. Simpan pilihan pemulihan per instalasi, terpisah dari persetujuan Phone Use dan Dynamic Hooks. Kecualikan dari ekspor dan impor preferensi melalui `neverExportKeys` serta dari pemulihan otomatis lintas perangkat. Status sambungan hanya hidup dalam memori.
5. **`ZafiroAccessibilityService` dan `A11yDisplayPort`**. Pertahankan penanda waktu startup upstream. Saat `onUnbind` atau `onDestroy`, lepas hanya instans aktif dan penunjuk terkait. `AppScreens` memiliki kartu VD. Saat generasi layanan berubah, kosongkan tabel node, referensi mentah dan YAML. Tolak token lama. Bila koneksi putus setelah aksi dikirim, kembalikan `ACTION_UNVERIFIED` dan minta observasi baru tanpa mengulangi ketukan atau pengetikan.
6. **`VirtualDisplayController` dan `AppScreens`**. Pertahankan pemeriksaan Binder Sui dan pengujian upstream. Gunakan kembali pemantauan kematian Binder, validasi display, operasi Kembali khusus VD dan pelepasan pengendali saat layar terakhir ditutup. Pisahkan `openFromPicker` dari `Screens.open` dan `show` milik agen. Jalur agen tetap mengecek persetujuan saat memakai ulang layar manual. Teruskan `VirtualDisplayOrientation` saat membuat layar, termasuk pilihan potret atau lanskap di `/vd`. Layar yang sedang dipakai mempertahankan orientasinya.
7. **`transferVirtualScreen` dan `VirtualDisplayFrames`**. Pindahkan kepemilikan, pemetaan percakapan dan kartu secara bersamaan saat fork, regenerate atau rewind. Pertahankan layar dan orientasinya. Batalkan pekerjaan pemilik lama, periksa pemilik lagi setelah penantian dan tolak hasil screenshot yang sudah berpindah sesi. Pertahankan satu pembaca `ImageReader` untuk pratinjau dan PNG resolusi penuh, termasuk saat kartu tersembunyi. Jangan beralih ke layar utama saat VD gagal.
8. **`ScreenOperationBuiltin`, `ScreenToolsTest` dan `phone-use`**. Teruskan kode seperti `ACCESSIBILITY_UNAVAILABLE`, `SERVICE_NOT_CONNECTED`, `SHIZUKU_UNAVAILABLE`, `SHIZUKU_DENIED` dan `ACTION_UNVERIFIED` sampai ke agen. Terapkan perilaku yang sama untuk pemanggilan langsung dan CodeMode. Tampilkan satu tindakan yang relevan di kartu percakapan. Jangan menyimpan isi layar, teks input atau gambar dalam log pemulihan.

## Urutan pengerjaan dan bukti penerimaan

Prioritaskan uji kelayakan aktivasi awal dan penyambungan ulang lewat Shizuku pada ROM sasaran sebelum menyelesaikan tampilan pengaturan. Gunakan hasilnya untuk menentukan apakah perangkat mendukung pemulihan aktif atau hanya penantian sambungan Android. Jika aktivasi memerlukan interaksi sistem, jangan tampilkan status otomatis berhasil.

1. Gabungkan `upstream/main` ke cabang integrasi dari `main` Zafiro5. Selesaikan konflik fork dan periksa fitur provider, header LLM, percakapan, migrasi data, CodeMode serta cadangan.
2. Bawa kendali VD manual dan screenshot secara selektif. Sesuaikan `VirtualDisplayControllerPrepareTest` dengan Kembali per layar dan pemantauan Binder. Periksa `VirtualDisplayTouchMappingTest` untuk kedua orientasi.
3. Tambahkan aktivasi dan pemulihan bersama, lalu hubungkan Setelan, onboarding, `/vd` dan kartu percakapan. Sesuaikan `PhoneScreenAccessTest` dengan pola `ServiceRegistry` upstream. Periksa `AccessibilityReadinessTest`, `PermissionEngineTest`, `ShellGrantsTest`, `PermissionEntryGuardTest`, `ScreenToolsTest` dan `A11yDisplayScreenTest`.
4. Saat build diminta, jalankan pengujian dan build Android lewat GitHub Actions. Pertahankan pemeriksaan manifest `com.niki914.zafiro.debug` sebelum unggah. Sampaikan tautan artefak sesuai preferensi pengguna.

| Uji perangkat | Hasil yang harus terlihat |
| --- | --- |
| Buka dan tutup kartu 10 kali, lalu buat ulang VD 10 kali dengan Aksesibilitas mati | Nol dialog Aksesibilitas dan nol perpindahan otomatis ke Setelan. Sentuhan, Kembali dan pergantian aplikasi berjalan di VD yang benar. |
| Pilih aktivasi dengan Shizuku siap, lalu ulangi tugas agen | Satu keputusan pengguna. Status siap muncul sesudah sambungan nyata. Tugas berikutnya tidak mengulang penyiapan. |
| Putuskan sambungan dengan layanan tetap aktif, lalu pulihkan pada detik ke-2 atau selama percobaan kedua | Kasus pertama selesai tanpa upaya aktif. Kasus kedua melanjutkan hanya operasi yang belum dikirim. Kedua kasus mempertahankan kartu dan ID layar. |
| Dua percakapan menunggu pada ROM yang gagal menyambung | Satu siklus, maksimal dua percobaan dan batas total 29 detik. Panggilan selanjutnya langsung menerima alasan kegagalan sampai ada pemulihan atau tindakan pengguna. |
| Cabut izin, matikan opsi otomatis, kunci perangkat atau hentikan Shizuku di tengah penantian | Tidak ada aktivasi baru, dialog berulang, input ganda atau perpindahan ke `phone`. Setelah reboot, periksa kembali sesudah perangkat dibuka dan Shizuku tersedia. |
| Uji Sui tanpa Manager, Shizuku biasa, debug dan rilis berdampingan, serta layanan aksesibilitas lain | Zafiro hanya menangani komponen instalasi yang dipilih. Layanan lain tetap berfungsi. |
| Lanskap dan potret, kartu tersembunyi, fork, regenerate dan rewind saat tugas menunggu | Koordinat sesuai tampilan, PNG sesuai dimensi VD. Hanya pemilik baru dapat menerima hasil dan mengirim input. |

Bandingkan Zafiro dan Mika pada perangkat serta ROM yang sama. Catat jumlah permintaan izin, pembukaan Setelan, waktu sampai tersambung, keberhasilan pemulihan dan aksi ganda. Uji Android standar dan ROM pengguna secara terpisah. Kesetaraan pemulihan baru bisa dinilai dari hasil tersebut.

## Rujukan yang diperiksa

- [Panduan Shizuku Mika](https://github.com/wangzan101/Mika/blob/489d54f237e3510645081dd4b03274578ec90340/docs/setup-guide.en.md#L259-L271) dan [pengamatan status layanan](https://github.com/wangzan101/Mika/blob/489d54f237e3510645081dd4b03274578ec90340/app/src/main/java/com/wangzan101/mika/cap/phone/setup/BuiltinShellRecovery.kt#L134-L184).
- [Batas pemulihan Mika](https://github.com/wangzan101/Mika/blob/489d54f237e3510645081dd4b03274578ec90340/core/src/main/kotlin/com/wangzan101/mika/core/device/shell/AccessibilityRepair.kt#L84-L170) dan [waktu tunggu tugas](https://github.com/wangzan101/Mika/blob/489d54f237e3510645081dd4b03274578ec90340/app/src/main/java/com/wangzan101/mika/task/TaskRun.kt#L923-L926).
- [Siklus hidup AccessibilityService di Android](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#lifecycle), [PhoneScreenAccess upstream](https://github.com/niki914/zafiro/blob/a73cb772dc849e0445e780e834e1c1c1db307689/app/src/main/java/com/niki914/zafiro/app/screen/PhoneScreenAccess.kt) dan [kontrak Screens 2.2.0](https://github.com/niki914/zafiro/blob/a73cb772dc849e0445e780e834e1c1c1db307689/business/screen/src/main/java/com/niki914/zafiro/api/screen/Screen.kt).

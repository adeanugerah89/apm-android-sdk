# 01 — Kontrak Data & API

**PRD APM Kit** · Dokumen bersama Mobile · Backend · Frontend

> ## ⚠️ Dokumen ini adalah satu-satunya sumber kebenaran
>
> Dokumen tim **tidak boleh menyalin** isi di sini — cukup mereferensikan nomor bagiannya.
> Setiap perubahan wajib melalui review Mobile, Backend, **dan** Frontend, karena ketiganya bergantung pada kontrak ini.
>
> Perubahan yang tidak backward-compatible menaikkan `schema_version`.

---

## 1. Siapa Bergantung pada Apa

| Bagian | Mobile | Backend | Frontend |
|---|:---:|:---:|:---:|
| §2 Envelope | menulis | membaca | — |
| §3 Event | menulis | membaca | — |
| §4 Tipe & atribut | menulis | membaca | menampilkan |
| §5 Enum `failure_category` | menghasilkan | menyimpan | filter & grouping |
| §6 Fingerprinting | — | menghitung | menampilkan sebagai Issue |
| §7 Ingestion API | memanggil | menyediakan | — |
| §8 Symbol API | CI memanggil | menyediakan | status ditampilkan |
| §9 Config API | memanggil | menyediakan | admin mengatur |
| §10 Read API | — | menyediakan | memanggil |

---

## 2. Envelope

Satu request berisi satu envelope. Konteks statis diletakkan di envelope (tidak diulang per event) untuk menghemat bandwidth dan disk.

```json
{
  "schema_version": 1,
  "sdk":     { "name": "apmkit-ios", "version": "1.0.0",
               "health": { "written": 1420, "sent": 1398, "dropped": 22,
                           "drop_reasons": { "queue_full": 18, "rejected": 4 } } },
  "app":     { "id": "com.company.appname", "version": "3.2.1", "build": "1042" },
  "device":  { "os": "iOS", "os_version": "17.4", "model": "iPhone14,2",
               "locale": "id_ID", "timezone": "Asia/Jakarta" },
  "integrity": { "is_emulator": false, "is_rooted": false,
                 "is_dev_mode": false, "debugger_attached": false },
  "install_id": "8f14e45f-ea1a-4f2c-9d3b-7c2a1b0e5d44",
  "session_id": "b3d9c1a2-5e6f-4a7b-8c9d-0e1f2a3b4c5d",
  "user_id":    "client-supplied-string-or-sdk-generated",
  "user_id_source": "host",
  "events": [ /* array of Event */ ]
}
```

| Field | Tipe | Keterangan |
|---|---|---|
| `schema_version` | int | Dinaikkan saat ada breaking change. Backend **wajib menolak** versi yang tidak dikenal dengan `400`. |
| `install_id` | UUID | Identitas instalasi, digenerate saat SDK pertama kali jalan. **Bukan identitas user.** Reset saat app di-uninstall. |
| `session_id` | UUID | Satu sesi = dari app foreground sampai background > 30 detik. |
| `user_id` | string \| null | Identifier yang di-set app host — **string bebas** (boleh nomor telepon, email, user ID internal, atau apa pun). Kalau app host tidak mengisinya, SDK meng-generate ID acak stabil per install. **Dikirim mentah lewat TLS**, lalu di-hash jadi `user_ref` di ingestion (BE-21) — nilai mentah **tidak pernah disimpan**. Lihat §2.1. |
| `user_id_source` | enum: `host` \| `generated` | Apakah `user_id` berasal dari `setUser` app host, atau digenerate SDK sebagai fallback. Lihat §2.2. |
| `integrity` | object | Sinyal environment device, di-snapshot sekali per sesi: `is_emulator`, `is_rooted`, `is_dev_mode`, `debugger_attached` (semua `bool`). Bersifat heuristik (MOB-29..31). Bukan PII. |
| `sdk.health` | object | Penghitung kesehatan SDK sendiri (MOB-27): `written`, `sent`, `dropped`, dan `drop_reasons`. Lihat §2.3. |

### 2.2 `user_id_source` — kenapa perlu dibedakan

Nilai `user_id` terisi: bila app host tidak memanggil `setUser`, SDK memakai ID acak
yang stabil per install. **Satu pengecualian (SDK 0.0.16):** envelope yang berisi crash
dari sesi yang user-nya tidak bisa dipulihkan (laporan crash dari SDK lama, atau data sesi
rusak) mengosongkan `user_id` dan `user_id_source` — SDK tidak mengisinya dengan user
launch berikutnya, karena itu bisa orang lain. Backend menyimpan `user_ref` null. Dari sisi backend keduanya terlihat identik — sama-sama string
yang di-hash menjadi `user_ref`.

Padahal artinya jauh berbeda. `user_ref` dari identifier app host **dapat dicocokkan**
dengan sistem utama aplikasi (itulah yang membuat "cari user via nomor HP" berfungsi);
`user_ref` dari ID generate **tidak bisa** — ia hanya konsisten di dalam APM.

Tanpa penanda ini, aplikasi yang lupa memanggil `setUser` terlihat sehat sepenuhnya:
User Lookup tetap mengembalikan data, hanya saja tidak pernah bisa dihubungkan ke user
sungguhan, dan tidak ada yang menyadarinya. Inilah salah satu peringatan integrasi di
`04` §3.8.

### 2.3 `sdk.health` — penghitung yang harus keluar dari perangkat

MOB-27 meminta SDK menghitung event yang ditulis, terkirim, dan terbuang. Penghitung yang
hanya hidup di perangkat tidak memenuhi tujuannya — justru saat SDK diam-diam membuang
data itulah tidak ada seorang pun yang bisa melihatnya.

Karena itu penghitung dikirim di envelope, bersifat kumulatif per install, dan dipakai
untuk peringatan integrasi (`04` §3.8): rasio `dropped` terhadap `written` yang naik
berarti antrean penuh atau payload ditolak — masalah yang perlu diketahui sebelum
menjelma jadi lubang data yang tak dijelaskan.

`drop_reasons` bersifat terbuka (mis. `queue_full`, `rejected`, `undecodable`); konsumen
harus menangani kunci yang belum dikenal tanpa rusak.

**Semantik `dropped` dan `drop_reasons` (jangan dicampur):**

- `dropped` = event yang **hilang**: SDK menulisnya atau menerimanya, lalu tidak akan pernah sampai ke
  backend (antrean penuh, payload ditolak, berkas tak terbaca). Hanya `dropped` yang dibagi `written` untuk
  rasio yang memicu peringatan di `04` §3.8.
- `drop_reasons` = rincian penyebab, dan **boleh memuat pembuangan yang disengaja** yang **tidak** dihitung ke
  `dropped` — tidak ada data yang hilang. Contoh: `watchdog_artifact` (APMKit ≥ 0.0.14: report Watchdog yang
  hanya bayangan dari sebuah crash dan sengaja dibuang, §4.3). Sebaliknya, `unparseable_report` (berkas report
  crash yang tidak bisa di-parse) memang kehilangan data, jadi dihitung di `dropped` **dan** di `drop_reasons`.
- Karena itu konsumen **tidak boleh** mengasumsikan `sum(drop_reasons) == dropped`, tidak boleh menampilkan
  jumlah `drop_reasons` sebagai "event terbuang", dan tidak boleh memakainya untuk peringatan `04` §3.8.
  Tampilkan rinciannya sebagai rincian, dengan `dropped` sebagai angka kehilangan.

### 2.1 Identifier: `user_id` (mentah, transit) → `user_ref` (tersimpan)

Model identifier sengaja dipisah dua, supaya app host bebas memakai identifier apa pun **tanpa** menaruh PII di storage APM:

- **`user_id`** — nilai mentah yang dikirim app (atau di-generate SDK). Boleh berupa nomor telepon/email/teks. Ada di envelope, **transit lewat TLS**, tidak pernah dipersistensi mentah.
- **`user_ref`** — hasil `HMAC-SHA256(server_key, user_id)` yang dihitung backend saat ingestion (BE-21). **Hanya nilai inilah yang disimpan** dan dipakai di seluruh downstream: Issue, sesi, Read API, dashboard. Opaque, tidak bisa dibalik tanpa `server_key` yang hanya ada di server.

**Format `user_ref` (spesifikasi, mengikat):**

- Digest **HMAC-SHA256 penuh** — 32 byte, di-encode sebagai **64 karakter hex huruf kecil** (`[0-9a-f]{64}`).
- **Tanpa prefix, tanpa truncation.** Tidak ada bagian digest yang dipotong dengan alasan apa pun — lihat alasan di bawah.
- Dua implementasi acuan yang HARUS konsisten dengan bentuk ini: `apm-backend/internal/userref.Compute` (produksi) dan `apm-backend/internal/contract.UserRefPattern` (`^[0-9a-f]{64}$`, dipakai untuk validasi di Read API dan di frontend dashboard).

Alasan truncation dilarang: sebuah implementasi acuan lama (pilot/`apm-ingest`) pernah memotong digest ke 12 hex karakter dengan prefix `usr_` (bentuk `usr_[0-9a-f]{12}`). Potongan 48-bit itu berkolisi ~0.2% pada populasi 1 juta user; satu kolisi berarti dua user tergabung jadi satu di User Lookup. Produksi **tidak pernah** memakai bentuk ini — ini murni warisan pilot, tidak valid sebagai `user_ref` produksi, dan ditolak secara eksplisit oleh validasi dashboard (`USER_REF_PATTERN`, `apm-backoffice/src/api/contract.ts`) maupun oleh Read API backend. Integrasi apa pun (termasuk SDK Android) yang membaca atau membandingkan `user_ref` HARUS mengasumsikan bentuk 64-hex di atas, dan HARUS memperlakukan bentuk `usr_<12hex>` sebagai tidak valid, bukan sebagai bentuk alternatif yang sah.

Konsekuensinya: input mentah yang sama (mis. nomor telepon yang sama) selalu menghasilkan `user_ref` yang sama → grouping & korelasi per user tetap jalan penuh, tapi storage tidak pernah memuat identitas langsung yang bisa dibaca. Trade-off jujur: nilai mentah **tetap melewati** endpoint ingestion sebelum di-hash-dan-dibuang — klaim yang benar adalah "tidak disimpan", bukan "tidak pernah dikirim".

---

## 3. Event

```json
{
  "event_id": "3f2b1c8a-...",
  "type": "network_failure",
  "ts_client": "2026-07-24T09:12:33.412Z",
  "seq": 1043,
  "attrs": { },
  "ctx": { "connectivity": "wifi", "screen": "CheckoutViewController",
           "app_state": "foreground", "low_power": false }
}
```

| Field | Keterangan |
|---|---|
| `event_id` | UUID v4. **Kunci deduplikasi di backend** — pengiriman bersifat *at-least-once*, event yang sama bisa datang dua kali. Untuk event `crash` dan `termination`, SDK iOS (APMKit ≥ 0.0.13) mengambilnya dari id laporan crash KSCrash (`report.id`), bukan UUID acak per kirim: bentuknya tetap UUID v4 (huruf besar, 36 karakter), tetapi **deterministik per laporan** — laporan yang sama yang diproses ulang atau terkirim dua kali membawa `event_id` yang sama. Backend tidak boleh mengandaikan `event_id` selalu baru per pengiriman. |
| `seq` | Counter monotonik per sesi. Dipakai backend untuk mengurutkan event ketika jam device tidak akurat. **Kualifikasi untuk `type: "crash"`** (APMKit 0.0.8+): SDK memulihkan `session_id` sebuah crash dari sesi yang benar-benar mengalaminya (lewat KSCrash user-info, ditulis sebelum proses mati), tapi `seq`-nya tetap berasal dari counter sesi PELAPOR (sesi baru yang membaca laporan crash tertunda saat proses berikutnya start) — objek `SessionManager` milik sesi yang crash sudah lenyap bersama prosesnya, sehingga counter aslinya tidak bisa dipulihkan. Akibatnya, untuk event `type: "crash"`, `seq` **tidak sebanding** dengan `seq` event lain yang berbagi `session_id` yang sama — jangan diasumsikan ikut deret monotonik sesi tersebut. Backend/dashboard yang mengurutkan event dalam satu sesi sebaiknya memakai `ts_client` untuk baris `crash`, bukan `seq`. |
| `ts_client` | Waktu dari device. **Tidak boleh dipercaya sebagai sumber kebenaran** — backend menyimpan `ts_server` terpisah (BE-05). |
| `ctx` | Konteks volatil yang bisa berubah dalam satu sesi. |

> **Status pengisian `ctx` (dicek terhadap kode APMKit 0.0.15, 2026-10-21) — contoh JSON di atas menunjukkan bentuk penuh yang dicadangkan, BUKAN yang dikirim hari ini.**
>
> | Field | Status | Keterangan |
> |---|---|---|
> | `app_state` | **diisi sebagian** | `foreground` \| `background`. Hanya di event `crash`, `termination`, dan (sejak 0.0.15) `MainThreadHang` — dari transition state KSCrash, aturan di §4.3. Tidak ada untuk crash saat launching/startup, dan **tidak pernah** di `network`, `network_failure`, `error`, `lifecycle`, maupun event cold start. |
> | `connectivity` | **belum diisi SDK (reserved)** | Perubahan koneksi hanya menjadi breadcrumb (`connectivity_lost`/`connectivity_restored`). |
> | `screen` | **belum diisi SDK (reserved)** | `recordScreen(_:)` hanya menjadi breadcrumb `navigation`. Kalau suatu saat diisi, nilainya tetap melewati Scrubber (SEC-05), seperti sekarang. |
> | `low_power` | **belum diisi SDK (reserved)** | — |
>
> "Reserved" berarti: nama dan bentuknya dicadangkan untuk SDK yang kelak mengisinya; **backend dan UI tidak boleh bergantung pada keberadaannya**, dan event tanpa field itu valid (`ctx: {}` adalah bentuk yang paling sering dikirim). Saat ini backend hanya meneruskan `ctx` apa adanya pada `sample_event` di detail issue; tidak ada query yang memfilter atau mengelompokkan berdasarkan field `ctx`. Pelacakan di sisi SDK: `FEATURES.md` APMKit, item 25.

---

## 4. Tipe Event & Atribut

### 4.1 `network` — request selesai

| Atribut | Tipe | Wajib |
|---|---|---|
| `host` | string | ✓ |
| `path` | string (sudah dinormalisasi & di-scrub, lihat SEC-03b) | ✓ |
| `method` | string | ✓ |
| `status_code` | int | ✓ |
| `duration_ms` | int | ✓ |
| `dns_ms`, `tcp_ms`, `tls_ms`, `ttfb_ms` | int | — |
| `req_bytes`, `res_bytes` | int | — |
| `protocol` | string (`http/1.1`, `h2`) | — |
| `tls_version` | string | — |
| `reused_connection` | bool | — |

### 4.2 `network_failure` — request gagal

| Atribut | Tipe | Wajib |
|---|---|---|
| `host`, `path`, `method` | string | ✓ |
| `failure_category` | enum (§5) | ✓ |
| `status_code` | int | ✓ jika `failure_category = http_error`, selain itu — |
| `error_domain`, `error_code` | string, int | ✓ untuk kegagalan transport, — untuk `http_error` |
| `underlying_domain`, `underlying_code` | string, int | — |
| `tls_phase_reached` | enum: `none` \| `started` \| `completed` | — |
| `duration_ms` | int | ✓ |

> **Perilaku untuk respons 4xx/5xx (`http_error`).** Respons dengan status ≥ 400 di level client bukan error transport — di iOS muncul sebagai `didCompleteWithError: nil` yang biasa (tak bisa dibedakan dari sukses tanpa SDK memeriksa status), di Android sebagai response biasa. SDK **memeriksa `status_code` di setiap request yang selesai**, lalu:
> 1. Selalu emit event **`network`** dengan `status_code` asli (§4.1) — request-nya memang selesai.
> 2. Jika `status_code ≥ 400`, **tambahan** emit event **`network_failure`** dengan `failure_category = http_error` dan `status_code` terisi (untuk fingerprinting §6).
>
> `http_error` adalah kategori tersendiri, **terpisah** dari kegagalan transport (`ssl_*`, `timeout`, `dns`, `connectivity`). Satu respons 500 = satu `network` + satu `network_failure(http_error)`; **jangan** juga dihitung sebagai kegagalan transport, supaya "network failure rate" per kategori di dashboard tidak tercampur.

### 4.3 `crash`

| Atribut | Keterangan |
|---|---|
| `crash_type` | `signal` \| `exception` \| `anr` \| `hang` |
| `name`, `reason` | Nama exception/signal dan alasannya |
| `is_fatal` | bool |
| `hang_resolution` | `recovered` \| `unresolved` — **hanya ada saat `crash_type: "hang"`** yang berasal dari KSCrash Watchdog monitor (`report.report.monitor_id == "Watchdog"`). `unresolved` artinya: hang ini tidak pernah terkonfirmasi pulih sebelum prosesnya mati — bukan "tidak diketahui". Lihat paragraf di bawah. **Hang live (sejak SDK 0.0.15):** event `name: "MainThreadHang"` (`is_fatal: false`) yang dikirim `HangDetector` di proses yang sama begitu hang berakhir juga membawa field ini, selalu `recovered` (event hanya dikirim setelah main thread pulih). Hang live yang dikirim SDK ≤ 0.0.14 **tidak** punya field ini (dan tidak punya `hang_*` lain). |
| `hang_duration_ms` | int — durasi hang, dari `error.hang`'s start/end timestamp KSCrash. Hanya ada bersama `hang_resolution`. Pada hang live: bilangan bulat yang sama dengan yang tertulis di `reason` ("main thread blocked for Nms"). |
| `hang_start_state`, `hang_end_state` | string — salah satu dari `startup`, `prewarm`, `launching`, `foregrounding`, `active`, `deactivating`, `background`, `terminating`, `exiting` (nilai transition-state mentah KSCrash, lowercase, bukan daftar yang kita definisikan sendiri). `start` = state saat watchdog **mendeteksi** hang (lihat paragraf di bawah — BUKAN jaminan saat main thread sungguh mulai macet); `end` = state pada tick sidecar terakhir sebelum hang pulih atau prosesnya mati. Hanya ada saat `crash_type: "hang"` dari Watchdog monitor **dan** sidecar KSCrash-nya membawa nilai ini — SDK/KSCrash lama (sebelum field ini ditambahkan) berarti field ini **tidak ada sama sekali**, bukan `"unknown"` dan bukan string kosong. **Hang live (sejak SDK 0.0.15):** `start` = state yang di-cache saat observer Watchdog menerima `started` untuk hang itu (notifikasi dikirim dari thread watchdog setelah laporan hang ditulis, jadi semantiknya sama dengan "saat watchdog mendeteksi" di paragraf bawah); `end` = state yang dibaca saat `ended`, **setelah main thread pulih**, jadi — tidak seperti jalur laporan Watchdog — `end` boleh berbeda dari `start` (mis. hang yang berakhir ketika app sudah masuk background). Kalau `started` tidak pernah diterima untuk hang itu, `hang_start_state` **tidak ada** (SDK tidak menebak dari state saat berakhir). Hang live **tidak** membawa `hang_start_perceptible`/`hang_end_perceptible`; konsumen menurunkannya dari state memakai aturan baris di bawah. |
| `hang_start_perceptible`, `hang_end_perceptible` | bool — `true` kalau state pasangannya (`hang_start_state`/`hang_end_state`) adalah state yang bisa dilihat pengguna (`startup`, `launching`, `foregrounding`, `active`, `deactivating`), `false` untuk `prewarm`/`background`/`terminating`/`exiting`. Dihitung SDK dari `ksapp_transitionStateIsUserPerceptible` milik KSCrash sendiri, bukan tabel yang kita tulis ulang. **Tidak ada** kalau state pasangannya tidak ada — sama aturannya. |
| `threads` | Array thread — bentuknya di §4.3.1 |
| `binary_images` | Daftar binary yang dimuat + UUID — **wajib** untuk symbolication; bentuknya di §4.3.2 |
| `exception_backtrace` | string — array JSON frame, **bentuk yang sama dengan `frames` di §4.3.1** (`index`, `object_name`, `object_addr`, `instruction_addr`, `is_app`, `symbol_name`/`file`/`line` = `null` sampai symbolication). Sumbernya `crash.last_exception_backtrace` KSCrash: backtrace tempat exception DILEMPAR, yang berbeda dari stack thread yang crash (di situ KSCrash menaruh stack handler). **Hanya ada** untuk crash yang punya backtrace itu — `NSException` dan exception C++; **tidak pernah** untuk trap Swift atau sinyal. Maksimum **64 frame**, urutan KSCrash (frame terdalam dulu), `index` = posisi dalam array. Memakai `binary_images` event yang sama untuk symbolication. Sejak SDK 0.0.15. |
| `crash_info_message` | string — pesan yang runtime Swift tulis ke section `__crash_info` sebelum trap (`fatalError`, `precondition`, force unwrap `nil`, index di luar jangkauan, dll.), dalam bentuk `<fileID>:<baris>: Fatal error: <pesan>` (contoh nyata: `VerificationApp/ContentView.swift:31: Fatal error: apm-test 507`; `Swift/ContiguousArrayBuffer.swift:675: Fatal error: Index out of range`). SDK hanya mengambilnya dari image **`libswiftCore.dylib`** (terbukti membawa pesan itu pada laporan nyata; image lain, mis. `libsystem_sim_platform` di Simulator yang menulis nama device + UDID, **tidak pernah** diteruskan), membuang newline penutup, memotongnya di **512 byte UTF-8** (di whitespace terakhir yang muat, kecuali itu membuang lebih dari separuh jatah — satu kata panjang tanpa spasi dipotong di karakter utuh terakhir yang muat; tidak pernah di tengah karakter), dan meneruskannya lewat Scrubber seperti string lain. **Teks bebas milik developer** — lihat catatan privasi di `02` §6.1. Tidak ada kalau tidak ada trap Swift (mis. exception Obj-C, sinyal murni) atau image itu tidak membawa pesan. Sejak SDK 0.0.15. |
| `app_state` | State saat crash — sebenarnya dikirim di `ctx.app_state`, bukan di `attrs`. Aturan pemetaan (sama untuk semua crash): transition-state KSCrash `foregrounding`/`active`/`deactivating` → `foreground`; `background` → `background`; `startup`/`prewarm`/`launching`/`terminating`/`exiting` atau tidak diketahui → **field tidak ada** (tidak ditebak). **Hang live (`MainThreadHang`, sejak SDK 0.0.15):** diisi dari state yang di-cache saat hang dimulai (lihat `hang_start_state`), dengan aturan pemetaan yang sama; event dari SDK ≤ 0.0.14 selalu `ctx: {}`. |
| `time_since_launch_ms` | int |

> **`is_fatal=false` dikecualikan dari crash-free rate — prinsip yang sama dengan §4.7, diperluas.** Alasan `termination` bukan `crash` (§4.7: "Menghitungnya sebagai crash membuat crash-free rate buruk secara palsu") berlaku kata-demi-kata untuk `crash_type` apa pun di bawah `type: "crash"` yang `is_fatal`-nya `false` — misalnya `hang` yang pulih sendiri tanpa mematikan proses. Backend **wajib** mengecualikan baris `is_fatal=false` dari penghitung `crash_sessions`/`crash_users` (metrik crash-free), bukan hanya baris `type='termination'`. Baris `type='crash'` yang tidak punya `is_fatal` sama sekali (event lama, sebelum field ini ada) dihitung **sebagai fatal** — default yang menganggap tak-fatal akan diam-diam membuang crash sungguhan dari metrik, kegagalan yang jauh lebih buruk daripada memasukkan satu hang yang semestinya dikecualikan. Ditemukan 2026-10-01 dari data pilot nyata: KSCrash Watchdog yang tidak dijeda saat app di-background menghasilkan `crash_type: hang, is_fatal: false` persis pada siklus background/foreground, sebelum celah ini ditutup (lihat `FEATURES.md` APMKit, parked item, untuk perbaikan di sisi SDK yang masih tertunda).
>
> **Definisi crash tunggal, dan hang dihitung terpisah (2026-10-22).** `type: "crash"` hanyalah saluran di kabel — hang ikut lewat situ — sedangkan apa yang sebenarnya dialami ditentukan `attrs.crash_type`. Satu definisi, dipakai semua penghitung (crash-free sessions/users, daftar user, outcome sesi):
>
> - **crash** = `type = 'crash'` **dan** `crash_type` bukan `hang`/`anr` **dan** `is_fatal` bukan `false` eksplisit (`crash_type` yang tidak ada, atau `is_fatal` yang tidak ada/rusak, tetap crash — aturan default-fatal di atas);
> - **hang** = `type = 'crash'` dan `crash_type = 'hang'`, baik `recovered` maupun `unresolved`. Hang **dihitung terpisah** (`hangs`), tidak pernah masuk `crashes`/`crash_sessions`/crash-free.
> - **ANR Android adalah hang (2026-12-08, apm-backend feat-040).** `crash_type: "anr"` dari `AnrWatchdog` apm-android-sdk (main thread macet ≥ 5 detik, dikirim saat terdeteksi, `is_fatal: false`, tanpa `hang_resolution`) adalah kembaran `MainThreadHang` iOS (MOB-18 menyebut keduanya bersama). Jadi **hang** = `crash_type` `hang` **atau** `anr`: ANR masuk `hangs`, tidak pernah crash apa pun nilai `is_fatal`-nya, dan bukan freeze karena tidak membawa `hang_resolution`. Sebelum ini `anr` lolos dari kedua definisi dan ANR Android tidak terhitung di metrik mana pun. Pilot tidak terpengaruh: ia sudah mengecualikan `is_fatal=false` dari crash-free dan tidak punya konsep hang.
>
> Sebelum ini tiga penghitung menulis `type = 'crash'` sendiri-sendiri: daftar user menampilkan "Crashes 3" untuk user yang hanya punya tiga `MainThreadHang`, dan outcome sesi menjadi `crashed` karena hang. `RecrashedCrash` (`crash_type: exception`, `is_fatal: true`) tetap crash. Pengelompokan issue tidak berubah: hang tetap issue (v1) bertipe `crash`. Sumber keputusan, audit semua query, dan paritas dengan pilot: `apm-backend/CONSTITUTION.md`, entri 2026-10-22. Implementasi: apm-backend `da16e39` (`internal/readapi/crash_definition.go`), apm-backoffice `fb0b0ac`.
>
> **Hanya apm-backend yang memakai definisi ini.** Pilot (`readapi.py`) tidak melihat `crash_type`: ia masih menghitung hang `unresolved` dan sesi yang hanya berisi hang sebagai crash. Itu satu-satunya perbedaan yang disengaja, dan dikunci di kedua sisi oleh tes paritas (bukan disembunyikan di allowlist).
>
> **Metrik freeze (2026-11-21, APMKit item 18 diputuskan; apm-backend feat-033).** Hang `unresolved` tetap bukan crash, tetapi sekarang dihitung oleh metriknya sendiri, **di samping** crash-free dan tidak pernah di dalamnya:
>
> - **freeze** = hang **dan** `hang_resolution = 'unresolved'`. Hang tanpa `hang_resolution` sama sekali bukan freeze (tidak ada yang bilang ia tidak pulih). `is_fatal` tidak menentukan.
> - Overview (`current`, `previous`, `delta`) membawa **`freeze_free_sessions`** dan **`freeze_free_users`**: persentase sesi/user dalam jendela yang **tidak** punya satu pun event freeze. Penyebut, pembulatan (2 desimal), filter `real_users_only`, dan aturan `null` (penyebut 0 → `null`, bukan 100) sama persis dengan `crash_free_*`.
> - Freeze bisa mencakup proses latar belakang yang diambil iOS tanpa terlihat user (SDK tidak bisa membedakannya dari watchdog-kill sungguhan), karena itu ia tidak dimasukkan ke crash-free. Saat membandingkan dengan Crashlytics, selisih crash-free sebesar sesi freeze ini memang disengaja.
> - **Hanya apm-backend** yang mengirim field ini; pilot tidak punya konsep freeze (allowlist paritas `ModeSkip`). Backoffice menampilkan tile "Freeze-free sessions" dan memperlakukan field yang tidak ada sebagai `null` ("—").
>
> **`hang_resolution: "unresolved"` TIDAK berarti "tidak diketahui" — artinya hang ini tidak pernah terkonfirmasi pulih sebelum prosesnya mati.** KSCrash menandai laporan semacam ini `is_fatal: true` (lewat `WatchdogStitch.m`, di sisi SDK) karena ia tidak bisa membuktikan sebaliknya — proses itu sudah tidak ada untuk dimintai konfirmasi. Tapi "tidak terbukti pulih" bukan sinonim dari "crash sungguhan": kematian proses yang memicu kondisi ini bisa jadi crash nyata, atau bisa jadi semata app di-background lalu di-kill OS (jetsam/memory pressure) — kondisi yang sama sekali bukan crash yang dialami pengguna. **Keputusan SEMENTARA (2026-10-22, menunggu persetujuan item 18): hang `unresolved` TIDAK dihitung sebagai crash maupun sebagai kegagalan lain di mana pun** — ia hanya tampil sebagai hang (`hangs`). Konsekuensinya diterima secara sadar: crash-free sessions bisa terbaca lebih tinggi daripada pilot untuk app yang punya hang `unresolved`, sebesar persis sesi-sesi itu. **Usulan untuk item 18: metrik freeze terpisah** (rasio sesi dengan hang `unresolved`, ditampilkan di samping crash-free, tidak pernah di dalamnya). Pertanyaan produknya apa adanya tetap di `FEATURES.md` APMKit, item 18; item 18 adalah sumbernya, paragraf ini hanya merujuk ke nomor itu, bukan sebaliknya. **`hang_start_state`/`hang_start_perceptible` (di atas) adalah fakta yang keputusan itu kemungkinan besar akan dipakai** — lihat paragraf berikutnya untuk alasannya; `readapi.py` dan `overview.go` **belum membaca `hang_start_state`/`hang_start_perceptible`** sama sekali hari ini (yang dibaca overview.go hanya `crash_type`, untuk definisi crash di atas) (TAHAP 2 FEATURES.md item 18: SDK mengirim faktanya, server belum memutuskan apa-apa dari situ).
>
> **Arti "start": saat watchdog mendeteksi, bukan saat main thread sungguh macet.** KSCrash mencatat `hang_start_state`'s timestamp dari ping terjadwal terakhir (dekat dengan saat macetnya sungguh mulai), tapi transition-state-nya sendiri diambil pada TICK DETEKSI pertama (`watchdogTimerFired`, bisa tertunda hingga ambang 250ms, atau — pada skenario app disuspend lalu di-resume sebelum main thread sempat merespons ping — bisa jauh lebih lambat karena jam dinding terus berjalan selama suspend). Walau begitu, `hang_start_state` tetap field yang andal untuk "apakah pengguna pernah melihat app ini macet": `_transitionState` di KSCrash hanya berubah lewat notifikasi `UIApplication*` yang dikirim SYNCHRONOUS di main thread — kalau main thread benar-benar macet, notifikasi itu TIDAK BISA terkirim, jadi state-nya membeku di nilai terakhir yang sah sebelum macet. Hang yang dimulai `active` (pengguna melihatnya) tetap tercatat `active` walau app lalu dibackground paksa sambil masih macet; hang yang murni terjadi di background (termasuk artefak jam dari skenario suspend/resume di atas, karena notifikasi "masuk background" sudah terkirim sebelum suspend fisik terjadi) tercatat `background`. **Konsekuensinya: untuk satu hang yang sama, `hang_end_state` dalam PRAKTIK sama dengan `hang_start_state`** — karena state hanya bisa berubah lewat notifikasi main-thread, dan main thread yang sedang macet itulah yang seharusnya menjalankan notifikasi tersebut. **Ini TIDAK dijamin secara formal**: tidak ada pembuktian di sini yang menutup semua kasus, dan urutan antara notifikasi `WillEnterForeground` (dikirim main thread saat resume) dengan tick deteksi watchdog sendiri tidak disinkronkan oleh kode ini — ada celah (race), bukan kontradiksi atas mekanisme di atas, tapi juga bukan sesuatu yang dikendalikan SDK ini. `hang_end_state` tetap dikirim apa adanya (SDK tidak menyimpulkan ini, server yang nanti boleh), tapi jangan berharap ia membawa informasi baru di atas `hang_start_state`, dan jangan memperlakukan keduanya sebagai dijamin identik secara konstruksi.

#### 4.3.1 Bentuk `threads`

```json
"threads": [
  {
    "index": 0,
    "crashed": true,
    "name": "com.apple.main-thread",
    "frames": [
      {
        "index": 0,
        "object_name": "MerchantApp",
        "object_addr": "0x104a10000",
        "instruction_addr": "0x104a2c810",
        "is_app": true,
        "symbol_name": null,
        "file": null,
        "line": null
      }
    ]
  }
]
```

| Field frame | Keterangan |
|---|---|
| `index` | Urutan frame dalam thread (0 = terdalam) |
| `object_name` | Nama binary/modul pemilik alamat ini |
| `object_addr` | Alamat basis binary tersebut |
| `instruction_addr` | Alamat instruksi — inilah yang diterjemahkan symbolication |
| `is_app` | **Diisi SDK saat capture.** `true` bila frame berada di binary utama aplikasi (atau framework milik aplikasi), `false` untuk binary sistem. |
| `symbol_name`, `file`, `line` | `null` sampai symbolication berjalan; diisi backend (BE-11) |

> **`is_app` sengaja diisi SDK, bukan diturunkan konsumen.** SDK tahu persis binary utama aplikasinya saat crash terjadi; Frontend tidak, dan menebaknya dari nama akan rapuh (nama modul bisa mirip, framework milik aplikasi tidak akan terdeteksi).
>
> **Konsekuensi penting: penyorotan frame aplikasi TIDAK menunggu symbolication.** Alamat sudah dapat dipetakan ke binary pemiliknya lewat `binary_images` sejak awal, jadi "frame ini milik kode kita" sudah diketahui meski nama fungsinya belum ada. Justru di crash yang belum tersimbolikasi inilah penandanya paling berguna — ia memisahkan "crash di kode kita" dari "crash di framework sistem". FE-06 dapat berjalan penuh sebelum BE-10/11 ada.

**Bentuk `exception_backtrace` (sejak SDK 0.0.15).** Bukan array thread, melainkan satu daftar frame — persis elemen `frames` di atas:

```json
"exception_backtrace": [
  { "index": 0, "object_name": "CoreFoundation", "object_addr": "0x180a00000", "instruction_addr": "0x180a3f2c4", "is_app": false, "symbol_name": null, "file": null, "line": null },
  { "index": 1, "object_name": "MerchantApp", "object_addr": "0x104a10000", "instruction_addr": "0x104a2c810", "is_app": true, "symbol_name": null, "file": null, "line": null }
]
```

Dikirim sebagai string JSON (satu atribut string, konvensi yang sama dengan `threads`), hanya bila ada, maksimum 64 frame. `is_app` dihitung SDK dengan aturan yang sama dengan `threads`. Backend memakai `binary_images` event yang sama untuk menyimbolkannya; untuk `crash_type: "exception"` ia adalah sumber frame yang lebih tepat daripada stack thread yang crash.

**Frame JVM Android dan `app_packages` (apm-backend feat-043, sejak 2026-12-16).** Untuk frame JVM, SDK Android menentukan `is_app` dari nama kelas: kelas berada di salah satu package milik aplikasi atau di bawahnya (batas package wajib: `edts.klikidm.androidx.Foo` bukan bagian dari `edts.klikidm.android`). Daftar package itu dikirim SDK di atribut event crash **`app_packages`** (array string, atau string JSON berisi array seperti `threads`), mis. `["edts.klikidm.android"]`. Default-nya package kelas `Application` aplikasi (namanya tidak diubah R8 karena tercantum di manifest) ditambah `applicationId`; aplikasi bisa menambah package lewat konfigurasi SDK. Alasannya: `applicationId` sering bukan package kode (`edts.klikidm.dev.android` vs kode di `edts.klikidm.android.*`), dan di build release R8 mengganti nama kelas aplikasi, jadi SDK tidak bisa menilai frame itu dengan benar saat capture. Bila event membawa `app_packages` dan frame-nya berhasil di-retrace dengan mapping rilisnya, backend menerapkan aturan yang sama pada nama kelas hasil retrace, frame demi frame (rantai inline dinilai per frame). Frame lain (kelas platform yang tidak ada di mapping, `pending`, `unresolved`) dan semua frame event tanpa `app_packages` (SDK versi lama) tetap memakai `is_app` dari SDK; backend tidak menebak. Jadi `is_app` tetap keputusan SDK: backend hanya memakai aturan dan daftar milik SDK pada nama yang lebih tepat. Sejak apm-backend feat-048 (2026-12-16) daftar ini juga menentukan grouping v2 crash JVM: issue-nya dikelompokkan menurut kelas exception hasil retrace dan fungsi app pertama hasil retrace, dan judulnya "`<exception> in <kelas.method>`" dengan nama exception yang sudah di-retrace. Event tanpa `app_packages` atau tanpa mapping untuk rilisnya tetap dikelompokkan dengan cara lama (nama + reason).

**Frame native Android (apm-backend feat-031, sejak 2026-12-08).** Untuk crash native (tombstone sistem), SDK Android mengisi `instruction_addr` = pc, `object_addr` = alamat muat library (pc − `rel_pc`), `object_name` = nama library, dan `binary_images[].uuid` = build id ELF. Bila `.so` dengan build id itu sudah diunggah (§8), Read API mengembalikan frame `is_app`-nya dengan bentuk yang sama seperti frame iOS yang tersimbolikasi: `symbol_name` (C/C++ dengan scope, mis. `apm::demo::Engine::run`, tanpa daftar argumen), `file`, `line`, `inlined`, `symbolication_status` (`symbolicated` / `pending` / `unresolved`); rantai inline dipecah menjadi beberapa frame (terdalam dulu), `index` dinomori ulang, `object_name` tetap nama library. Alamat yang dicari adalah `instruction_addr − object_addr` di ruang alamat file itu sendiri, tanpa penyesuaian return address (unwinder Android sudah melakukannya). `.so` tingkat `SYMBOL_TABLE` hanya memberi nama fungsi, tanpa `file`/`line`. Sejak apm-backend feat-045 (2026-12-16) nama C++ dari sana di-demangle ke bentuk yang sama dengan nama DWARF (`apm::demo::Engine::run`, tanpa argumen dan return type, seperti `llvm-cxxfilt --no-params`), jadi frame yang sama punya nama dan kunci grouping yang sama di level upload mana pun. Satu-satunya beda adalah lambda: dari `.symtab` tampil `fn(int)::$_0::operator()` (seperti llvm-symbolizer), dari DWARF `fn::(anonymous class)::operator()`. Frame `is_app` yang library-nya punya build id tapi `.so`-nya belum diunggah mendapat `symbolication_status: "no_so"` (apm-backend feat-044, sejak 2026-12-15), juga bila tidak satu pun library event itu punya `.so` (berbeda dari aturan iOS untuk `no_dsym`); frame itu tidak diubah selain status tersebut, dan `symbol_name` dari perangkat (fungsi yang di-export) tetap ada bila dikirim SDK. Frame library sistem dan frame yang library-nya tanpa build id dikembalikan persis seperti diterima, tanpa status.

**Frame JVM Android dan retrace (apm-backend feat-029, sejak 2026-12-08).** Untuk crash JVM, SDK Android mengisi `object_name` = nama class, `symbol_name` = nama method, `file` dan `line` saat capture, tanpa `object_addr`/`instruction_addr` dan tanpa `binary_images`. Pada build release nama-nama itu hasil obfuscation R8 (`a.b.c`, `SourceFile`). Bila `mapping.txt` rilis yang sama (`app.version` + `app.build`, §8) sudah diunggah, Read API mengembalikan frame itu ter-retrace dengan bentuk yang sama seperti frame iOS yang tersimbolikasi: `object_name`, `symbol_name`, `file`, `line` diganti nilai aslinya, ditambah `inlined` dan `symbolication_status`; satu frame yang berisi rantai inline dipecah menjadi beberapa frame (terdalam dulu) dan `index` dinomori ulang. Frame di dalam *outline* R8 (potongan kode yang R8 pindahkan ke method bersama) dihapus, hanya frame yang di-inline ke outline itu yang tetap (`inlined: true`), dan frame sesudahnya (call site outline itu) di-retrace pada baris yang ditunjuk outline, seperti `retrace` milik R8 (apm-backend feat-042, 2026-12-15); jadi jumlah frame bisa berkurang. Sejak apm-backend feat-047 (2026-12-16) aturan R8 9 di luar outline juga diikuti: frame yang isinya hanya jembatan buatan R8 sendiri (`synthesized`) dihapus, frame buatan R8 di tengah rantai inline tetap ada, dan baris yang tidak tercakup mapping dikembalikan dengan class asli, nama method teracak, dan baris apa adanya. Dua pengecualian disengaja: frame kode asli yang dibuang `retrace` R8 tetap ditampilkan, dan frame tanpa nomor baris yang cocok dengan beberapa method asli tetap `unresolved` (R8 memilih salah satu). `symbolication_status`: `symbolicated`, `pending` (worker belum memprosesnya) atau `unresolved` (mapping tidak bisa menjawabnya dengan pasti). Frame yang class-nya tidak ada di mapping (`java.*`, `android.*`) dikembalikan apa adanya tanpa status, dan event yang rilisnya tidak punya mapping dikembalikan persis seperti yang diterima. `is_app` tidak diubah. Data event mentah tidak pernah ditulis ulang. **Nama kelas exception (apm-backend feat-041, 2026-12-16):** `attrs.name` crash JVM (kelas Throwable, sering diganti nama oleh R8, termasuk library seperti `kotlinx.serialization` dan `kotlin.KotlinNullPointerException` → `x0.d`) di-retrace dari mapping rilis yang sama, persis seperti `retrace` R8 menamai kelas di baris exception. Hasilnya ditampilkan di judul issue dan di `attrs.name` pada issue detail. Kelas yang tidak ada di mapping tetap apa adanya. **Hanya tampilan:** ID issue (v1) tetap dihitung dari nama yang diterima, jadi tidak ada issue yang pindah. Untuk issue yang event-nya berasal dari beberapa rilis, nama di judul diambil dari mapping rilis event terbaru.

#### 4.3.2 Bentuk `binary_images`

```json
"binary_images": [
  { "name": "MerchantApp", "uuid": "A1B2C3D4-...", "base_addr": "0x104a10000",
    "size": 2457600, "arch": "arm64", "is_app": true }
]
```

`uuid` wajib — inilah yang mencocokkan binary dengan berkas symbol (dSYM/mapping) yang benar. Symbol dari build lain tidak akan cocok.

### 4.4 `error` — dilaporkan manual

| Atribut | Keterangan |
|---|---|
| `name`, `message` | Deskripsi error |
| `domain`, `code` | Untuk NSError/Exception |
| `handled` | Selalu `true` |
| `source_file` | Berkas asal pemanggilan, terisi otomatis. **iOS: `#fileID`, bukan `#file`.** Android: nama berkas dari stack frame pemanggil. |
| `source_function` | Nama fungsi pemanggil, terisi otomatis (`#function` di iOS) |
| `source_line` | Nomor baris pemanggil, terisi otomatis (`#line` di iOS). **Tampilan saja — tidak masuk fingerprint.** |
| `custom.*` | Key kustom dari developer. Maks 20 key, masing-masing ≤ 256 karakter. |

> **Wajib `#fileID`, bukan `#file`.** `#file` menghasilkan path lengkap dari mesin build — mis. `/Users/<nama>/dev/proyek/Sources/…` — yang membocorkan nama pengguna dan struktur direktori mesin build ke storage monitoring. Pola scrubbing SEC-05 mencari nomor telepon/email/JWT, **tidak** akan menangkap ini. `#fileID` menghasilkan bentuk pendek `Modul/Berkas.swift` yang aman.
>
> Ketiga atribut ini terisi oleh compiler di lokasi pemanggilan, tanpa biaya runtime dan tanpa developer perlu mengingat apa pun.

### 4.5 `breadcrumb`

| Atribut | Keterangan |
|---|---|
| `category` | `navigation` \| `user_action` \| `network` \| `lifecycle` \| `state` \| `log` |
| `message` | Deskripsi singkat |
| `level` | `debug` \| `info` \| `warning` \| `error` |

#### 4.5.1 Snapshot breadcrumb pada `crash` / `error`

Breadcrumb tidak dikirim sebagai event tersendiri ke disk. Ia hidup di ring buffer memori (100 terakhir) dan **ikut terlampir sebagai satu atribut `breadcrumbs`** ketika `crash` atau `error` terjadi. Nilainya adalah **string berisi JSON array** — konsumen perlu men-decode-nya sekali lagi:

```json
"breadcrumbs": "[{\"timestamp\":\"2026-09-01T08:30:57.309Z\",\"category\":\"network\",\"level\":\"info\",\"message\":\"connectivity_restored\"}]"
```

| Field entri | Keterangan |
|---|---|
| `timestamp` | ISO-8601 UTC. Frontend menampilkannya **relatif terhadap crash/error** (mis. `-4.2s`), bukan jam dinding |
| `category` | Sama dengan enum di atas |
| `level` | Sama dengan enum di atas |
| `message` | Teks dari developer atau dari sumber otomatis |

Urutan array kronologis: entri terakhir adalah yang paling dekat dengan kejadian.

> Alasan bentuknya string, bukan array bersarang: dengan menjadi satu atribut string biasa, snapshot ini otomatis melewati lapisan scrubbing yang sama dengan atribut lain (SEC-05) tanpa perlu jalur khusus. Pesan breadcrumb ditulis developer, jadi ia termasuk jalur kebocoran PII yang paling sering.

#### 4.5.2 Integritas payload breadcrumb

Karena `breadcrumbs` adalah string yang perlu di-decode sekali lagi (§4.5.1), ia punya
mode kegagalan yang tidak dimiliki atribut lain: **string-nya bisa sampai dalam keadaan
tidak bisa di-parse.** Kontrak ini mewajibkan mode itu ditangani secara eksplisit.

**Wajib: gagal parse ≠ breadcrumb kosong.** Keduanya adalah keadaan yang berbeda dan
tidak boleh diruntuhkan menjadi satu nilai. Sesi bersih memang tidak punya breadcrumb
secara desain (§10), sehingga "kosong" adalah keadaan sah dan sering terjadi — justru
karena itu, konsumen yang menampilkan payload rusak sebagai "kosong" akan menyembunyikan
kerusakan di balik keadaan yang wajar, dan kerusakan itu tidak akan pernah terlihat.

Setiap konsumen yang men-decode `breadcrumbs` **wajib**:

| Keadaan | Kewajiban |
|---|---|
| Atribut tidak ada, atau array kosong | Laporkan sebagai kosong — ini normal, bukan anomali |
| Decode berhasil | Laporkan sebagai utuh, sertakan isinya |
| Decode gagal | Laporkan sebagai **rusak**, dengan nilai yang berbeda dari "kosong". String mentahnya **dipertahankan**, tidak dibuang |

Melempar exception lalu mengembalikan `null`/`[]` tanpa penanda apa pun **melanggar
kontrak ini**, sekalipun tidak ada yang crash.

Bentuk pelaporannya di Read API ada di §10 (`breadcrumbs_status`).

**Batas ukuran & perilaku pemotongan — ditetapkan 2026-09-25.**

Ada DUA batas berbeda di sini, yang sempat tertukar dalam pengamatan lama (diarsipkan di
bawah) — sekarang dibedakan eksplisit:

- **Kapasitas ring buffer** (`02-Mobile-SDK.md` MOB-13): 100 entri breadcrumb terakhir yang
  disimpan di memori app. Ini soal berapa banyak breadcrumb yang app tahu, bukan berapa
  banyak yang dikirim.
- **Budget encoder** (APMKit `CrashBreadcrumbEncoder.maxEncodedBytes`,
  `Sources/APMKit/Crash/CrashBreadcrumbEncoder.swift:32`): 1000 byte — margin di bawah cap
  1024 byte milik KSCrash sendiri (`KSUSERINFO_MAX_STRING_LENGTH`,
  `KSCrashMonitor_UserInfo.c:41`) untuk string yang di-mirror ke crash report. Ini soal
  berapa banyak isi ring buffer yang MUAT dikirim tanpa memicu truncation upstream yang
  merusak JSON.

Sesi terverifikasi 2026-09-25 memuat 39 crumb di ring buffer (di bawah kapasitas 100 — ring
buffer tidak membuang apa pun di sesi ini) dan hanya 8 yang muat dalam budget 1000 byte
tersebut; 31 dibuang oleh budget encoder, bukan oleh kapasitas ring buffer. Pembuangan
dilakukan SDK sendiri, newest-first (crumb tertua dibuang lebih dulu) — bukan oleh KSCrash.

#### `breadcrumbs_dropped`

Field pendamping `breadcrumbs`, dikirim terpisah dari payload breadcrumb itu sendiri.

| Aspek | Kontrak |
|---|---|
| Tipe & asal | Ditulis SDK sebagai **string** (KVS milik KSCrash hanya menerima string), di-coerce ke integer satu kali di titik baca (`apm-ingest/readapi.py`'s `_parse_breadcrumbs_dropped`). Konsumen lain wajib melakukan coercion yang sama di satu titik, bukan di tiap pemanggil. |
| Makna | Jumlah crumb yang dibuang oleh **budget encoder** di atas sebelum upload — BUKAN oleh kapasitas ring buffer. Ring buffer men-drop crumb tertua secara diam-diam jauh sebelum crash terjadi (perilaku normalnya, di luar hitungan ini); field ini hanya menghitung apa yang dibuang SDK saat mem-budget sisa crumb untuk crash report. |
| Tiga keadaan | (1) **Angka, termasuk 0** — 0 ditulis eksplisit setiap kali tidak ada yang dibuang, tidak pernah diomit. (2) **null karena field tidak ada** — SDK dari sebelum perbaikan buffer crash (APMKit `cfc5aedd`) tidak pernah mengirim field ini. (3) **null karena tidak bisa di-parse** — nilai hadir tapi bukan integer valid, diduga kerusakan pipeline. **(2) dan (3) berasal dari sebab berbeda dan tidak boleh diruntuhkan menjadi satu "null".** |
| Hubungan dengan §4.5.1 | §4.5.1 menetapkan crumb yang TERSIMPAN tetap urut kronologis, tua ke baru. Yang DIBUANG untuk mencapai itu adalah crumb **tertua** — kebalikan dari intuisi "yang terbaru pasti dibuang duluan". Ditulis eksplisit karena kontra-intuitif dan pernah salah dinyatakan.

**Pengamatan lama, diarsipkan sebagai konteks historis (bukan lagi TBD):**

- Pada data pilot lama, `breadcrumbs` pernah teramati sampai dalam keadaan terpotong di
  tengah array sehingga tidak bisa di-parse — inilah bug yang bagian ini sekarang perbaiki.
- Titik potong yang teramati saat itu (~1024 / 567 / 456 karakter) berasal dari database
  yang sudah dihapus dan tidak bisa diperiksa ulang. Rantai sebab di atas menjelaskan
  MENGAPA truncation terjadi dan mengapa ia merusak JSON, tapi angka 567/456 itu sendiri
  tidak rekonsiliasi dengan cap 1024 byte KSCrash di bawah mekanisme manapun yang bisa
  ditelusuri — lihat koreksi 2026-09-25 di `APMKit/FEATURES.md` untuk detailnya. Dicatat
  sebagai pertanyaan terbuka, bukan fakta yang sudah selesai.

### 4.6 `lifecycle` / `performance`

| Atribut | Keterangan |
|---|---|
| `state` | `cold_start` \| `warm_start` \| `foreground` \| `background` \| `terminate` |
| `duration_ms` | Untuk cold start: waktu sampai frame pertama |

> `state: terminate` berarti aplikasi ditutup secara normal dan teramati **saat itu juga**. Proses yang mati mendadak tanpa sempat melapor adalah hal berbeda — lihat §4.7.

> **Celah ditemukan 2026-10-02: kontrak mendefinisikan lima `state`, SDK hanya pernah mengirim satu — dan bahkan itu pun opsional.** `warm_start`, `foreground`, `background`, `terminate` tidak punya kode pengirim sama sekali di APMKit (digrep di seluruh `Sources/APMKit/`, nihil) — hanya `cold_start` yang diimplementasikan (`ColdStartTracker.swift:51-55`), dan itu pun **host-invoked by design, not automatic** (`ColdStartTracker.swift:9`): SDK hanya menyediakan `recordFirstFrame(sink:sessionManager:)`, aplikasi host yang harus memanggilnya dari titik "first frame" miliknya sendiri. Pilot `edts-klikidm-ios` tidak pernah memanggilnya (digrep, nihil). Akibatnya **tidak ada satu pun event `type: "lifecycle"` yang pernah tercatat di database pilot** — dikonfirmasi langsung: `SELECT type, COUNT(*) FROM events GROUP BY type` hanya mengembalikan `crash`/`error`, tidak pernah `lifecycle`. Empat nilai `state` ini kelas MOB-01 (kontrak menjanjikan nilai yang sah, kode tidak pernah memenuhinya untuk keempatnya) — lihat §10's catatan `crash_free_sessions` untuk konsekuensinya pada metrik headline, dan `apm-docs/00-Overview.md` §11 untuk keputusan cakupan produk yang masih terbuka soal ini.
>
> **Ditutup sebagian, APMKit 0.0.9 (revisi):** `foreground` sekarang dikirim otomatis oleh SDK sendiri (bukan host-invoked) — khusus untuk menutup celah penyebut `crash_free_sessions`/`crash_free_users` di §10 — tapi **BUKAN saat `APM.start()`/app launch**. `didFinishLaunchingWithOptions` (tempat `start()` dipanggil) juga berjalan untuk proses yang diluncurkan murni di background (silent push `content-available`, background fetch); mengirim di titik itu akan menghitung sesi yang tidak pernah benar-benar dipakai ke penyebut, membuat crash-free rate terlihat terlalu bagus — kebalikan dari celah yang paragraf di atas gambarkan, tapi tetap sebuah kebohongan. Titik kirimnya sekarang: **saat sesi itu PERTAMA KALI benar-benar teramati di foreground** (`UIApplication.didBecomeActiveNotification`, bukan `willEnterForeground` — yang terakhir tidak pernah terpicu pada cold launch langsung ke foreground) atau saat `SessionManager` merotasi ke sesi baru (rotasi itu sendiri ADALAH kembali ke foreground), mana pun yang lebih dulu untuk `session_id` tersebut — dijaga satu-per-`session_id`, jadi tidak ada duplikasi dari urutan panggilan. **Konsekuensi yang disengaja: proses yang diluncurkan di background dan tidak pernah dibuka pengguna tidak mengirim apa pun, dan tidak pernah masuk ke penyebut manapun di §10** — ini bukan efek samping, ini seluruh alasan titik kirimnya dipindah. **Sesi pertama sebuah app (begitu benar-benar di foreground) mengirim `state: "foreground"`, BUKAN `state: "cold_start"`** — `cold_start` tetap host-invoked dan opsional seperti sebelumnya (lihat paragraf di atas), jadi pembaca tidak boleh menyimpulkan `cold_start` selalu terkirim untuk launch pertama. `warm_start`, `background`, `terminate` masih belum punya kode pengirim sama sekali.

### 4.7 `termination` — proses mati tanpa crash

Ditemukan **retrospektif saat peluncuran berikutnya**: proses sebelumnya mati tanpa sempat menulis penanda penutupan normal, dan bukan karena crash. Sifatnya seperti crash report (dilaporkan belakangan), bukan seperti lifecycle (dilaporkan langsung).

| Atribut | Tipe | Wajib |
|---|---|---|
| `termination_reason` | enum: `memory_limit` \| `memory_pressure` \| `cpu` \| `thermal` \| `low_battery` | ✓ |
| `time_since_launch_ms` | int | — |

**Aturan emit:** SDK **hanya** mengirim event ini bila penyebabnya termasuk enum di atas — yakni kondisi sumber daya kritis yang benar-benar teramati sebelum proses mati. Terminasi yang penyebabnya tidak diketahui OS (`unexplained`) **tidak dikirim sama sekali**.

> **Kenapa `unexplained` dibuang.** Kategori itu didominasi perilaku normal: user menggeser app dari app switcher, developer menekan Stop di Xcode, atau rebuild. Sistem operasi tidak memberi informasi lebih setelah SIGKILL, sehingga terminasi semacam ini tidak bisa dibedakan dari penutupan biasa dan tidak punya nilai diagnostik. Mengirimnya hanya menghasilkan derau bervolume tinggi.
>
> **Kenapa bukan `crash`.** Proses yang dihentikan dari luar tidak punya stack trace, tidak disebabkan kode aplikasi, dan tidak bisa dicegah olehnya. Menghitungnya sebagai crash membuat crash-free rate buruk secara palsu — selama pengembangan hampir setiap sesi berakhir demikian. Temuan ini muncul dari run nyata pertama pada app pilot. Prinsip yang sama (jangan hitung non-app-fault sebagai crash) sejak 2026-10-01 berlaku juga **di dalam** `type: "crash"` sendiri, untuk `is_fatal=false` — lihat catatan di §4.3.
>
> **Catatan paritas.** Android menghasilkan bentuk data yang setara lewat `ApplicationExitInfo` (`REASON_LOW_MEMORY` dan sejenisnya), jadi tipe event ini berlaku untuk kedua platform. Pemetaan nilai Android ke enum di atas ditetapkan saat port Android dikerjakan.

**Fingerprint (§6):** hash dari (`termination_reason` + versi app).

---

## 5. Enum `failure_category`

Nilai **identik di iOS & Android**. Dipakai untuk grouping dan filter di dashboard.

| Nilai | Arti |
|---|---|
| `ssl_certificate` | Sertifikat server tidak valid, kedaluwarsa, atau root tidak dikenal |
| `ssl_pinning_rejected` | Validasi pinning kustom aplikasi menolak sertifikat |
| `tls_handshake` | Handshake gagal di luar dua kasus di atas |
| `timeout` | Request melewati batas waktu |
| `dns` | Resolusi nama gagal |
| `connectivity` | Tidak ada koneksi atau koneksi terputus di tengah |
| `cancelled` | Dibatalkan aplikasi secara sengaja |
| `http_error` | Response diterima dengan status 4xx/5xx (aturan emit di §4.2) |
| `unknown` | Tidak terpetakan |

> **Catatan implementasi iOS:** validasi pinning kustom yang menolak koneksi umumnya muncul sebagai `NSURLErrorCancelled`, bukan sebagai error SSL. SDK harus membedakannya dari pembatalan biasa dengan menandai request yang gagal di tahap trust evaluation, lalu memetakannya ke `ssl_pinning_rejected`. Tanpa ini, kegagalan pinning tidak akan terlihat sebagai masalah keamanan di dashboard.

---

## 6. Fingerprinting (Grouping)

Backend mengelompokkan event menjadi **Issue**. Website menampilkan Issue, bukan event mentah — tanpa ini dashboard menjadi ribuan baris duplikat.

| Tipe | Aturan fingerprint |
|---|---|
| `crash` | **v2** (BE-11 tahap B): hash dari (`app_id` + nama exception/signal + `trap_kind` bila ada + kunci kanonik frame aplikasi teratas); bila frame tidak bisa diberi nama, dari pesan `crash_info_message` yang dinormalisasi (sejak SDK 0.0.15) — lihat bawah. **v1** (tetap berlaku untuk crash yang belum punya signature v2): hash dari (nama exception + `reason` yang dinormalisasi). |
| `network_failure` | Hash dari (host + `failure_category` + `status_code`) |
| `error` | Hash dari (domain + code + message yang dinormalisasi + `source_file` + `source_function`). **`source_line` sengaja TIDAK ikut** — lihat catatan di bawah. |
| `termination` | Hash dari (`termination_reason` + versi app) |

> **Kenapa `source_line` dikecualikan.** Menambah satu baris di atas lokasi pemanggilan akan menggeser nomor barisnya. Jika `source_line` ikut fingerprint, issue lama tampak "hilang" dan muncul issue baru yang identik — padahal bug-nya sama dan tidak ada yang diperbaiki. `source_file` + `source_function` cukup stabil terhadap penyuntingan biasa, sekaligus memisahkan dua error berbeda yang kebetulan punya domain, code, dan pesan serupa. `source_line` tetap dikirim dan ditampilkan untuk melompat ke kode.

### 6.1 Crash: pengelompokan v2 (BE-11 tahap B)

Crash yang symbolication-nya sudah menghasilkan frame aplikasi punya baris `event_fingerprint` versi 2 (signature = hash dari `app_id`, nama exception/signal, `trap_kind`, dan kunci kanonik frame aplikasi teratas; kunci kanonik membuang nomor closure, sehingga `closure #2 in X.f()` dan `closure #3 in X.f()` satu kunci). Crash yang tidak bisa diberi frame yang benar **dan** tidak membawa pesan trap yang bisa dipakai (tanpa thread, hanya frame tanpa nama, image tanpa dSYM) **tetap v1** — tidak ada tebakan.

| | v1 | v2 |
|---|---|---|
| `id` | 12 hex (`3821336ebbd7`) | `v2_` + 16 hex (`v2_3fa9c1d200b47e11`); tidak mungkin bertabrakan dengan v1 |
| `title` | `<nama> · <reason>` | `<label> in <frame teratas>`; label = `trap_kind` bila ada (huruf pertama kapital: `Index out of range in …`), selain itu nama exception/signal apa adanya |
| `fingerprint_version` | `1` | `2` |
| `fingerprint_basis` | `name+reason` (+ `fingerprint_note`, `id_stable: false`) | `frame` atau `crash_info` (`id_stable: true`, tanpa catatan) |

**Sumber frame (sejak SDK 0.0.15).** Untuk `crash_type = exception` (`NSException`, C++), frame diambil dari `attrs.exception_backtrace` — stack tempat exception DILEMPAR — bukan dari thread yang crash (di situ KSCrash hanya menaruh stack handler Crashlytics/reporter, sehingga semua `NSGenericException` dulu jatuh ke satu kunci yang sama). Backtrace itu di-decode dan di-symbolicate persis seperti thread (`binary_images` event yang sama); **semua** frame-nya alamat kembali, termasuk frame 0, sehingga pencariannya `alamat − 1`. Aturan jalan (walk) sama dengan thread: frame sistem/reporter dilewati, frame app tanpa nama menghentikan walk, dSYM utama yang belum ada menunda (`NotReady`). Bila backtrace tidak menghasilkan nama, thread yang crash dipakai seperti biasa. Event tanpa field itu (SDK ≤ 0.0.14, trap Swift, sinyal) tidak berubah sama sekali — signature-nya tetap yang lama, dan satu `NSException` baru berbagi grup dengan yang lama bila frame app tempat ia dilempar sama.

**`crash_info_message` sebagai cadangan (basis `crash_info`).** Pesan `<Module>/<File>.swift:<baris>: Fatal error: <pesan>` (§4.3) dipakai **hanya** bila walk frame berhenti karena frame app yang tidak bisa diberi nama (closure/thunk tanpa nama, alasan `unnamed-app-frame`) atau karena tidak ada frame app sama sekali (`no-app-frame`). Alasan berhenti lain (titik masuk, image app tanpa UUID atau tanpa dSYM, dSYM utama yang belum datang) **tidak** memakainya. Signature yang sudah dihasilkan walk frame **tidak pernah berubah** karena pesan ini; pesan tidak pernah menggantikan frame.

- Parser: `<path>:<baris>: ` lalu jenis (`Fatal error`, `Precondition failed`, `Assertion failed`, selain itu `other`) lalu pesan (boleh kosong). File = **basename** (`CartViewController.swift`; modul dan direktori adalah detail build). Baris disimpan sebagai metadata dan **tidak ikut signature** (alasan sama dengan `source_line` di atas). String yang tidak berbentuk itu dianggap "tidak dipahami" → tetap v1.
- Normalisasi pesan, berurutan: teks dalam kutip (`"…"`, “…”, `` `…` ``, `'…'`) → `"<str>"`; UUID → `<uuid>`; `0x…` → `0x#`; setiap deret angka → `#`; whitespace dilipat jadi satu spasi; dipotong **120 karakter**. Huruf besar/kecil dipertahankan.
- Signature = `sha256("v2|<app_id>|<nama exception/signal>|ci|<file>|<jenis>|<pesan ternormalisasi>")`. Pesan yang kosong setelah normalisasi → tetap v1 (tidak ada yang bisa dikelompokkan). Trap stdlib di build Release tidak membawa `crash_info_message`; event itu tetap memakai `trap_kind` seperti sebelumnya.
- `event_fingerprint` menyimpan `basis = 'crash_info'` dan `crash_info = {file, line, kind, message}` (pesan ternormalisasi); baris berbasis frame menyimpan keduanya `NULL`.
- Read API: `fingerprint_basis: "crash_info"`; `title` = `<jenis>: <pesan> in <File>.swift` (mis. `Fatal error: apm-test in CartViewController.swift`; jenis `other` tidak ditulis; pesan kosong → `Fatal error in <File>.swift`); detail membawa `crash_info: {file, line, kind, message}` dari event contoh (baris = milik event itu). Backoffice menjelaskannya di kartu "Grouping basis".
- **Privasi.** `crash_info_message` adalah teks bebas dari developer dan bisa memuat email, nomor kartu, atau token. Ia tidak pernah muncul di log backend mana pun (worker, ingest, Read API, rencana `fingerprintbackfill`); yang tersimpan di baris hanya bentuk ternormalisasinya. Dijaga test yang menangkap output log.

Saklar: Read API membaca **satu** setting proses, `APM_READ_GROUPING_V2` (default **mati**), dan setting itu berlaku sama untuk semua endpoint (daftar issue, detail, PATCH status, overview, user detail, integration). Mati = perilaku persis sebelum tahap B; `fingerprint_version` selalu `1`.

Event dengan `crash_type = hang` **tidak pernah** mendapat signature v2 (benang yang dibawanya hanyalah posisi main thread saat watchdog menembak); hang tetap v1.

**Tidak ada regroup diam-diam.** Saat saklar menyala:
- issue v1 yang kehilangan sebagian event: daftar membawa `regrouped_events` (jumlah event yang pindah), detail membawa `regrouped_into: [{id,title,events}]`;
- issue v2: detail membawa `merged_from: [{id,events}]`, `top_frame` (kunci kanonik), `trap_kind`;
- id v1 yang tidak punya event lagi menjawab **`404 {"error":"issue_moved","moved_to":[{id,title,events}]}`** (bukan `not_found`; hanya untuk app yang sama; hitungan mengikuti `days` dan `real_users_only`). `PATCH` ke id itu menjawab sama.

**Status per app.** `issue_status` berkunci `(app_id, issue_id)`; PATCH hanya menulis untuk app di path. Issue v2 yang belum pernah di-PATCH mewarisi status dari issue v1 asal event-nya **hanya bila semuanya sepakat** (`status_source: "carried"`); bila berbeda, statusnya `new` dengan `status_source: "conflict"`. Baris lama tanpa app (`app_id = ''`) dijawab sebagai fallback sampai `cmd/issuestatusscope` menyalinnya ke tiap app.

**Regresi (v1 dan v2 sama).** Issue `resolved` yang menerima event dengan `ts_server` lebih baru dari waktu resolve ditampilkan `status: "new"`, `regressed: true`, `resolved_at`. ("Resolve in version X" belum ada; backlog.)

Semua field baru bersifat aditif dan **hanya muncul bila berlaku** (kecuali `fingerprint_version`), jadi respons v1 tidak berubah satu byte pun untuk konsumen lama. Desain dan ukuran biaya query: [design/BE-11/tahap-B-plan.md](design/BE-11/tahap-B-plan.md).

> **Aturan ini milik Backend, tapi Frontend bergantung padanya.** Mengubah aturan mengubah pengelompokan data historis — perubahan wajib dikomunikasikan dan diberi versi.
>
> Kualitas fingerprint sangat bergantung pada normalisasi path (SEC-03b) yang dilakukan Mobile. Path yang tidak dinormalisasi menghasilkan ribuan Issue unik untuk satu masalah yang sama.

---

## 7. `POST /v1/ingest`

**Headers:** `X-APM-Key` (kunci per app) · `X-APM-Sdk` (nama & versi) · `Content-Type: application/json` · `Content-Encoding: gzip`

**Body:** Envelope (§2). Maksimum **1 MB terkompresi**, maksimum **200 event** per request.

> **Endpoint ini WAJIB menerima body tanpa `Content-Length` (`Transfer-Encoding: chunked`), bukan hanya body dengan `Content-Length` yang sudah dihitung.** OkHttp (SDK Android) men-stream body gzip tanpa menyatakan ukurannya lebih dulu, jadi setiap request dari device Android nyata datang chunked, tanpa `Content-Length` sama sekali — ini bukan kasus tepi, melainkan bentuk permintaan yang normal untuk platform tertentu. Kontrak ini sebelumnya diam soal ini, dan diamnya itu yang membuat dua implementasi menebak berbeda: `apm-backend` (Go, `net/http`) menangani `Transfer-Encoding: chunked` secara transparan tanpa perubahan apa pun (stdlib-nya men-dechunk sebelum handler melihat body), sedangkan `apm-ingest` sebelumnya hanya membaca `Content-Length` byte — untuk request chunked itu selalu 0, sehingga body yang terbaca kosong dan berakhir `400 malformed json`. Implementasi mana pun yang melayani endpoint ini wajib menangani kedua bentuk transfer tersebut, bukan hanya salah satunya.

### Kontrak response — wajib disepakati Mobile & Backend

| Kode | Arti | Aksi SDK |
|---|---|---|
| `202` | Diterima & diantrikan | Hapus batch dari disk |
| `400` | Payload malformed / schema tidak dikenal | **Buang batch** — jangan retry selamanya. Catat sebagai metrik internal. |
| `401` / `403` | Kunci tidak valid | Nonaktifkan pengiriman 24 jam, jangan hammer server |
| `413` | Payload terlalu besar | Pecah batch jadi setengah, retry |
| `429` | Rate limited | Backoff sesuai header `Retry-After` |
| `5xx` | Error server | Exponential backoff (30s → 60s → … → maks 30 menit), data tetap di disk |

> Kontrak ini sumber bug klasik kalau tidak disepakati di awal: SDK yang me-retry `400` selamanya akan menghabiskan baterai user dan membanjiri server dengan payload yang memang tidak akan pernah diterima.

**Idempotensi:** backend melakukan dedup berdasarkan `event_id` dengan window minimal **7 hari**. Dedup ini yang menyerap duplikat crash/termination: SDK iOS ≥ 0.0.13 memakai id laporan crash sebagai `event_id` (§4.3, §4.7), jadi laporan yang sama selalu ter-dedup, dan backend hanya boleh memvalidasi `event_id` sebagai string tidak kosong (jangan menolak berdasarkan huruf besar/kecil atau versi UUID).

---

## 8. `POST /v1/apps/{id}/symbols`

Upload dari CI, **bukan dari device**. Satu endpoint untuk kedua platform (apm-backend `cmd/symbolupload`, feat-018, feat-029 dan feat-031; route dan kredensial disatukan 2026-11-27, menggantikan bentuk lama `POST /v1/symbols` multipart yang tidak pernah diimplementasikan).

- **Autentikasi:** header `X-APM-Upload-Token`, token upload yang diterbitkan per app dengan `keyctl upload-token issue --app=<id>`. Terpisah dari kunci app (`X-APM-Key`, SEC-13) dan dari token baca; keduanya ditolak di sini. Token untuk app lain → `404`.
- **Body:** file mentah (bukan multipart). Rilis dan platform ada di query string.

| Platform | Query | Body | Identitas yang disimpan |
|---|---|---|---|
| iOS | tanpa `platform`, atau `platform=ios`; opsional `bundle_id`, `version`, `build`; header opsional `X-Symbol-UUID` | satu file DWARF Mach-O dari `<app>.dSYM/Contents/Resources/DWARF/<nama>` | `(app_id, uuid)` per slice arsitektur, dibaca dari `LC_UUID` file itu |
| Android | `platform=android`, **wajib** `version` dan `build` (maks. 128 byte masing-masing) | `mapping.txt` dari build release R8 | `(app_id, version, build)`, plus `map_id` dari header `# pg_map_id:` bila ada |
| Android native | `platform=android-native`, tanpa query lain | satu file **ELF `.so` unstripped** per request, dari `native-debug-symbols.zip` keluaran AGP (`debugSymbolLevel = FULL`; `SYMBOL_TABLE` juga diterima, hanya nama fungsi) | `(app_id, build_id)`, `build_id` dibaca server dari `.note.gnu.build-id` dalam bentuk `binary_images[].uuid` event Android (hex huruf kecil, tanpa tanda hubung). Tanpa field ABI: build id sudah berbeda per ABI |

Untuk Android, `version` dan `build` **harus** sama dengan `app.version` / `app.build` yang dikirim event (`versionName` / `versionCode` yang diberikan ke `ApmConfig`), karena mapping tidak punya UUID: rilis itulah satu-satunya cara mencocokkan crash dengan mapping-nya.

**Respons:**

| Kode | Arti |
|---|---|
| `200` | `{"results":[…]}`, tiap hasil `status: "uploaded"` atau `"already_present"` (file yang sama persis sudah tersimpan: aman diulang dari CI). Untuk `android-native` hasilnya `{platform, build_id, arch, so_name, has_dwarf, status}` |
| `400` | `not_dwarf_macho` / `uuid_mismatch` (iOS); `not_r8_mapping` / `missing_release` / `release_too_long` / `uuid_not_applicable` (Android); `not_elf_shared_object` / `no_build_id` / `no_symbols` (file stripped: tanpa `.symtab` dan tanpa DWARF) / `uuid_not_applicable` (Android native); `unsupported_platform` |
| `401` | Token tidak ada atau tidak dikenal |
| `404` | Token sah, tetapi untuk app lain |
| `409` | Identitas yang sama sudah punya file **lain** (`uuid_conflict` / `mapping_conflict` / `build_id_conflict`). File lama tidak pernah ditimpa diam-diam, karena crash yang sudah dibaca dengannya harus tetap terbaca sama |
| `413` | Body melebihi 500 MB |

> **Status Android (2026-12-08):** `mapping.txt` diterima, disimpan, dan **dipakai** untuk me-retrace frame JVM di issue detail (bentuknya di §4.3.1). Crash yang datang sebelum mapping-nya diunggah ikut di-retrace begitu mapping tiba. Belum: nama exception di judul issue tetap nama hasil R8 (bagian dari fingerprint v1, jadi mengubahnya mengubah grouping), dan grouping Android tetap v1.

> **Status Android native (2026-12-08, apm-backend feat-031):** `.so` diterima dan **dipakai** untuk menyimbolkan frame native app di issue detail (bentuknya di §4.3.1). Crash yang datang sebelum `.so`-nya diunggah ikut tersimbolkan begitu file tiba. Hanya frame `is_app` (library di direktori instalasi app); `/system`, `/apex`, `/vendor` tidak pernah disentuh. `.so` vendor tanpa symbol dilewati task CI dengan peringatan, tidak menggagalkan build; frame-nya tetap library + alamat. Sejak apm-backend feat-046 (2026-12-16) crash native Android ikut grouping v2, seperti iOS: signature = nama sinyal (`SIGSEGV`, `SIGABRT`) + fungsi app pertama yang dinamai `.so` di thread yang crash (fungsi terluar dari rantai inline, template disatukan). Frame non-app, `abort`/`std::terminate`/`__cxa_*`, dan libc++ (`std::`) dilewati. Crash tetap di v1 bila frame app pertama ada di library tanpa `.so`, di lambda C++ (DWARF tidak memberi nomor lambda), atau di alamat tanpa fungsi. Jalur iOS tidak berubah.

> **Gate rilis:** pipeline CI harus **gagal** jika upload symbol gagal. Tanpa symbol, crash report tidak terbaca dan datanya praktis hilang — dan baru ketahuan berminggu-minggu kemudian saat ada yang mencoba membaca crash.

---

## 9. `GET /v1/config`

SDK mengambil konfigurasi remote saat startup, dengan cache lokal dan fallback ke default bila gagal.

```json
{ "enabled": true,
  "sampling": { "network": 1.0, "breadcrumb": 1.0 },
  "max_batch": 200,
  "upload_interval_s": 30,
  "disabled_features": [] }
```

`enabled: false` berfungsi sebagai **kill switch** — memungkinkan menonaktifkan SDK di seluruh app tanpa rilis baru. Wajib ada sebelum rollout ke tim lain.

> **`sampling` belum aktif di kedua SDK (keputusan 2026-12-07, apm-backend feat-036 / MOB-22).** iOS dan Android membaca nilainya tetapi tidak membuang event apa pun. Selama ini berlaku, nilai `sampling` di server **tidak boleh** diturunkan di bawah `1.0`: tidak ada field yang memberi tahu Read API rate-nya, sehingga semua hitungan akan terlalu kecil. Rancangan untuk saat sampling dibutuhkan (`02` §3.6: bila proyeksi volume melebihi kapasitas): atribut `sample_rate` **per event** (absen = `1.0`, jadi event lama tetap terhitung persis), satu undian per request untuk `network` dan `network_failure`-nya, kegagalan transport selalu `1.0`, dan `sampling.breadcrumb` tidak berlaku karena breadcrumb ikut di ring buffer crash, bukan sebagai event.
>
> **Tidak ada field rotasi app key (keputusan 2026-12-07, apm-backend feat-035 / SEC-14 ditunda).** Satu `app_id` bisa dipakai build iOS dan Android sekaligus, dan SDK yang tidak mengenal field baru akan mengabaikannya. Rotasi lewat config hanya dibangun bila kedua SDK mendukungnya dalam rilis yang sama. Sampai itu, key yang bocor diganti dengan `keyctl issue`, rilis app baru, lalu `keyctl revoke`.

---

## 10. Read API (untuk Website)

Autentikasi **terpisah** dari ingestion — sesi user / SSO, bukan `X-APM-Key`.

> **Celah ditemukan 2026-10-02: penyebut `crash_free_sessions`/`crash_free_users` tidak pernah didefinisikan di kontrak ini.** `03-Backend.md` BE-16 dan `04-Frontend-Website.md` FE-01 menamai metriknya ("crash-free rate", "crash-free session rate") tapi tidak satu pun baris menyatakan populasi penyebutnya — bukan "seluruh sesi," bukan pula "sesi yang punya event lain." Implementasi (`apm-ingest/readapi.py`) diam-diam memilih `COUNT(DISTINCT session_id) FROM events` tanpa filter type — yaitu, penyebutnya adalah **sesi yang muncul di tabel `events` sama sekali**, bukan "seluruh sesi yang pernah berjalan." Karena §4.6 `lifecycle`'s empat `state` (`warm_start`/`foreground`/`background`/`terminate`) tidak pernah diimplementasikan dan `cold_start` hampir tidak pernah dipanggil (lihat catatan di §4.6), **sesi yang berjalan bersih (tidak ada crash, error, atau network request) tidak meninggalkan baris apa pun** — ia tidak pernah masuk hitungan sebagai sesi sama sekali, bukan dihitung sebagai "sesi sehat." Dikonfirmasi terhadap database pilot nyata: lima siklus pemakaian bersih berturut-turut (buka, pakai, tutup, tanpa crash/error disengaja) menghasilkan 0 baris; dari seluruh siklus pengujian, hanya sesi yang kebetulan memicu error/hang yang pernah muncul di `events`. Akibatnya `crash_free_sessions`/`crash_free_users` secara struktural **tidak bisa pernah mendekati nilai sehat** untuk app yang berperilaku normal — bukan karena crash-nya banyak, tapi karena sesi sehat tidak terlihat sama sekali oleh penyebutnya sendiri. Ini celah desain yang belum pernah diputuskan (bukan pelanggaran kontrak — tidak ada baris yang dilanggar, karena tidak ada baris yang pernah mendefinisikan ini), kelas yang sama dengan celah `is_fatal` yang ditutup 2026-10-01. Keputusan cakupan produk yang masih terbuka: `apm-docs/00-Overview.md` §11.

| Endpoint | Fungsi |
|---|---|
| `GET /v1/apps` | Daftar app yang boleh diakses user |
| `GET /v1/apps/{id}/overview` | Metrik ringkas + tren. Termasuk `freeze_free_sessions`/`freeze_free_users` (hanya apm-backend, §4.3 "Metrik freeze"). |
| `GET /v1/apps/{id}/issues` | Daftar issue (filter, sort, paginasi) |
| `GET /v1/issues/{id}` | Detail issue + stack tersimbolikasi + sample event |
| `GET /v1/issues/{id}/breadcrumbs` | Timeline breadcrumb untuk sample event |
| `GET /v1/apps/{id}/network` | Agregasi network per host & kategori. Dengan `&host=…&failure_category=…` mengembalikan blok `drilldown` — lihat catatan di bawah. |
| `POST /v1/apps/{id}/users/resolve` | Menerima identifier mentah (mis. nomor telepon/email), meng-hash-nya dengan `server_key`, mengembalikan `user_ref`. **Input tidak disimpan.** Ini yang membuat "cari user via nomor HP" tetap bisa tanpa menyimpan nomornya. |
| `GET /v1/apps/{id}/users` | Daftar user dalam satu jendela, satu halaman per permintaan (layar User Lookup, di bawah kotak cari) — lihat catatan di bawah. **Hanya ada di apm-backend**, pilot tidak punya. |
| `GET /v1/apps/{id}/users/{user_ref}` | Ringkasan user + timeline sesi (layar User Lookup). Tiap sesi membawa `outcome` (`crashed` \| `hang` \| `errors` \| `clean`), `crashes`, `hangs` (field `hangs` hanya dari apm-backend), `timeline` (dari event tersimpan) dan `breadcrumbs` — lihat catatan di bawah. |
| `GET /v1/apps/{id}/issues/{issue_id}/users` | User yang terdampak satu issue dalam satu jendela, satu halaman per permintaan (daftar di balik angka `users_affected` pada detail issue). Parameter `days`, `limit`, `cursor`. **Hanya ada di apm-backend**, pilot tidak punya — lihat catatan di bawah. |
| `GET /v1/apps/{id}/integration` | Data peringatan integrasi (`04` §3.8): `user_id_source`, `sdk_health`, versi SDK terpasang vs terbaru, dan status symbolication. Setiap blok membawa `available` — bila `false`, kondisi itu **belum bisa dinyatakan** dan Frontend tidak boleh menampilkannya sebagai "aman". |
| `GET /v1/apps/{id}/devices` | Crash-free per model perangkat atau per versi OS (halaman Devices, FE-24). Hanya apm-backend — lihat catatan "Halaman ANALYZE" di bawah. |
| `GET /v1/apps/{id}/releases` | Kesehatan satu rilis (versi + build) dibanding semua rilis lain, plus issue baru dan regresi di rilis itu (halaman Releases, FE-12). Hanya apm-backend. |
| `GET /v1/apps/{id}/performance` | Waktu app start, hang, dan 5 endpoint paling lambat (halaman Performance, FE-25). Hanya apm-backend. |
| `PATCH /v1/issues/{id}` | Ubah status (triaged / resolved / ignored) |
| `GET/POST /v1/apps/{id}/alerts` | Konfigurasi alert |

> **Filter device-integrity berlaku lintas endpoint.** Endpoint `overview`, `issues`, dan `network` menerima parameter filter `is_emulator`, `is_rooted`, `is_dev_mode` — termasuk opsi "kecualikan sesi non-real (emulator/debug)" untuk metrik headline (FE-22).

> **`GET /v1/apps/{id}/users` — daftar user (apm-backend, 2026-10-21; `hangs` sejak 2026-10-22).** Parameter: `days` (default 7), `sort` = `crashes` \| `last_seen` \| `sessions` (menurun; kunci kedua `user_ref`), `real_users_only` (default `true`, sama dengan halaman lain), `limit` (default 25, maksimum 100) dan `cursor` (buram — pakai `next_cursor` dari respons sebelumnya apa adanya; cursor milik `sort` lain, app lain, atau endpoint lain ditolak `400 invalid_cursor` — apm-backend feat-026, 2026-11-21). Tidak pernah mengembalikan semua user sekaligus. Event tanpa `user_ref` bukan user dan tidak terdaftar. Tiap entri:
>
> | Field | Arti |
> |---|---|
> | `user_ref`, `sessions`, `first_seen`, `last_seen` | `COUNT(DISTINCT session_id)` dan rentang `ts_server` event user itu dalam jendela |
> | `crash_sessions`, `crashes` | sesi dan event **crash** menurut definisi tunggal di §4.3 — **tanpa hang** |
> | `hangs` | event **hang** (`crash_type: hang`, recovered atau unresolved), dihitung terpisah; user yang hanya punya hang tampil `crashes: 0`, `hangs: N` |
> | `network_failures` | `COUNT` event `network_failure` |
> | `device`, `app_version`, `is_dev_mode` | dari event TERBARU user itu dalam jendela (`null` bila event itu tidak membawanya) |
>
> Respons: `app_id`, `window_days`, `sort`, `real_users_only`, `limit`, `users`, `has_more`, `next_cursor`.
>
> **Outcome sesi pada `GET /v1/apps/{id}/users/{user_ref}`.** `crashed` bila ada ≥1 crash; bila tidak, `hang` bila ada ≥1 hang; bila tidak, `errors` bila ada error atau `network_failure`; selain itu `clean`. **Urutan: crashed > hang > errors > clean.** Sesi yang hanya berisi hang BUKAN `crashed` (pilot menyebutnya `crashed` — perbedaan yang disengaja, lihat §4.3). Breadcrumb sesi diambil dari event `crash`/`error` terakhirnya, jadi sesi `hang` membawa breadcrumb bila event hang-nya membawanya (§4.5.1).
>
> **`GET /v1/apps/{id}/issues/{issue_id}/users` — user yang terdampak satu issue (apm-backend, 2026-10-22).** Menjelaskan angka `users_affected` pada detail issue: daftar ini dibangun dari event yang SAMA dengan cara yang sama, jadi `total_users` selalu sama dengan `users_affected` untuk issue, jendela, dan mode grouping yang sama. Parameter: `days` (default **30**, 1..retensi — sama dengan detail issue), `limit` (default 25, maksimum 100) dan `cursor` (buram — pakai `next_cursor` dari respons sebelumnya apa adanya; cursor yang rusak, milik urutan lain, issue lain, app lain, atau endpoint lain ditolak `400 invalid_cursor` — apm-backend feat-026, 2026-11-21; cursor terbitan sebelum tanggal itu ditolak sekali, mulai lagi dari halaman pertama; `days`/`limit` di luar rentang juga 400). Urutan: `last_seen` menurun, kunci kedua `user_ref` menaik. Tidak pernah mengembalikan semua user sekaligus. Tiap entri:
>
> | Field | Arti |
> |---|---|
> | `user_ref` | User yang punya ≥1 event issue ini dalam jendela |
> | `events` | Jumlah event issue ini milik user itu dalam jendela |
> | `first_seen`, `last_seen` | `ts_server` event pertama dan terakhir user itu pada issue ini (bukan pada seluruh app) |
> | `device` | Model perangkat dari event TERBARU user itu pada issue ini **yang menyebut model**; `null` bila tidak satu pun menyebutnya |
>
> Respons: `app_id`, `issue_id`, `window_days`, `limit`, `total_users`, `users`, `has_more`, `next_cursor`.
>
> - **Mengikuti saklar grouping.** Issue dikenali dengan fungsi yang sama dengan daftar issue dan detail, dalam mode `APM_READ_GROUPING_V2` pada permintaan itu (lihat §6.1). Id issue v2 tidak dikenal saat saklar mati: **`404 {"error":"not_found"}`**, seperti issue yang memang tidak ada. Id v1 yang semua eventnya sudah pindah ke issue v2 (saklar menyala) menjawab **sama persis dengan detail issue**: **`404 {"error":"issue_moved","moved_to":[{id,title,events}]}`**, dihitung dalam jendela `days` permintaan ini dan hanya untuk app di path (apm-backend feat-025, 2026-11-21; sebelumnya endpoint ini menjawab `not_found`).
> - **Tidak membaca `real_users_only`** (dan filter device-integrity lain), sama seperti detail issue: angka yang dijelaskannya tidak difilter, jadi daftarnya pun tidak.
> - **Event tanpa `user_ref`** dihitung untuk issue tetapi bukan user mana pun, persis seperti `users_affected` — mereka tidak muncul di daftar dan tidak masuk `total_users`.
> - **Hanya ada di apm-backend.** Pilot (`apm-ingest/readapi.py`) tidak punya endpoint ini dan tidak ada oracle paritas; kebenarannya dijaga test yang menyamakan `total_users` dengan `users_affected`.

> **`sdk_versions` per entri — field tambahan (feat-016 follow-up).** Tiap entri array `sdk_versions` pada `GET /v1/apps/{id}/integration` membawa, selain `sdk_name`/`version`/`sessions`/`latest_known`/`is_outdated`:
>
> | Field | Arti |
> |---|---|
> | `installs` | `COUNT(DISTINCT install_id)` dalam jendela — ukuran adopsi yang lebih jujur daripada `sessions`: satu install yang membuka app berkali-kali menghasilkan banyak sesi tapi tetap satu install. Selalu hadir (bukan `null`), karena setiap entri berasal dari baris `GROUP BY` dengan ≥1 event. |
> | `last_seen` | ISO 8601, `MAX(ts_server)` untuk pasangan `(sdk_name, version)` itu dalam jendela. Memungkinkan Frontend membedakan versi lama yang **masih aktif** dari versi lama yang cuma sisa data beberapa hari lalu (`04` §3.8) — lihat catatan ambang 24 jam di sana. |
>
> `installs` dan `last_seen` dihitung identik di `readapi.py` (pilot) dan `integration.go` (Go) — dibuktikan oleh `TestIntegrationParityAgainstRealPilot`.

> **Breadcrumb pada timeline sesi — apa yang ada dan apa yang tidak.** Breadcrumb hidup di ring buffer memori perangkat dan **hanya ikut terkirim ketika ada `crash` atau `error`** (§4.5.1). Konsekuensinya:
>
> | Hasil sesi | `breadcrumbs` | `breadcrumbs_status` | `timeline` |
> |---|---|---|---|
> | `crashed` / `hang` / `errors` | Terisi — jejak lengkap sebelum kejadian | `ok` | Terisi |
> | `clean` | **Kosong** — tidak pernah dikirim | `ok` | Terisi |
> | payload gagal di-parse | **Kosong** — isinya tidak terbaca | `corrupt` | Terisi |
>
> Sesi bersih tidak punya breadcrumb **secara desain**, bukan karena datanya hilang. Mengirimkannya untuk setiap sesi akan melipatgandakan volume unggahan tanpa manfaat diagnostik — tidak ada yang perlu didiagnosa pada sesi yang berjalan normal.
>
> Karena itu setiap sesi juga membawa `timeline`, disusun dari event yang benar-benar tersimpan (request network, crash, error, termination, lifecycle). Untuk sesi bersih, inilah satu-satunya rekaman aktivitas yang tersedia — dan ia data nyata, bukan pengganti. Frontend memakai `breadcrumbs_available` untuk memilih tampilan, dan **tidak menampilkan hitungan breadcrumb pada sesi bersih**.
>
> **`breadcrumbs_status` — kenapa `breadcrumbs_available` saja tidak cukup.** `breadcrumbs_available` adalah boolean, sedangkan keadaan yang nyata ada tiga: terisi, kosong secara desain, dan **rusak** (§4.5.2). Payload yang gagal di-parse menghasilkan `breadcrumbs_available: false` — tidak bisa dibedakan dari sesi bersih yang memang tidak pernah mengirim breadcrumb. Karena "kosong" adalah keadaan yang sah dan sering, kerusakan jadi tidak terlihat sama sekali.
>
> Karena itu setiap respons yang memuat `breadcrumbs` **wajib** juga memuat `breadcrumbs_status` dengan nilai `ok` atau `corrupt`. Ini berlaku untuk `GET /v1/issues/{id}`, `GET /v1/issues/{id}/breadcrumbs`, dan tiap entri sesi pada `GET /v1/apps/{id}/users/{user_ref}`.
>
> `breadcrumbs_available` **tetap ada dan tidak berubah artinya** — penambahan ini bersifat aditif, konsumen lama tidak perlu diubah. Konsumen baru memakai `breadcrumbs_status` untuk membedakan rusak dari kosong.
>
> Ini penerapan langsung dari prinsip `04-Frontend-Website.md` §3.8: *jangan tampilkan "semua aman" untuk kondisi yang belum bisa dijawab.* `breadcrumbs_available: false` pada payload rusak adalah persis pelanggaran itu — tampak seperti sesi sehat tanpa breadcrumb, padahal datanya ada dan hilang terbaca.

> **Definisi `requests`, `failures`, `failure_rate`, dan persentil pada endpoint network** (per host, per route breakdown, DAN `network_failure_rate` overview — koreksi feat-010/feat-012, 2026-10-13; rumus `requests` DISEMPURNAKAN 2026-10-13 dengan komponen `GREATEST`, lihat di bawah). §4.2 di atas menetapkan: satu respons ≥ 400 **selalu** menghasilkan DUA baris event untuk SATU request — satu `network` (status asli) **ditambah** satu `network_failure(failure_category=http_error)`. Siapa pun yang mengimplementasikan endpoint ini (termasuk, secara eksplisit, pembaca Android SDK di masa depan) harus tahu persis bagaimana pasangan itu dihitung, supaya tidak menghitung satu request sebagai dua — dan supaya sebuah http_error yang KEHILANGAN pasangannya (lihat di bawah) tidak menghilang dari hitungan:
>
> ```
> requests = COUNT(network)
>          + COUNT(network_failure WHERE failure_category ≠ http_error)
>          + GREATEST(0, COUNT(network_failure WHERE failure_category = http_error)
>                        - COUNT(network WHERE status_code ≥ 400))
> ```
>
> | Metrik | Rumus | Kenapa |
> |---|---|---|
> | `requests` | Rumus `GREATEST` di atas, dihitung PER KELOMPOK (per host, per route, per app untuk overview) | Suku pertama+kedua: `network` dihitung apa adanya; `network_failure` non-`http_error` (`timeout`, `dns`, `ssl_*`, dst.) tidak punya pasangan `network` sama sekali, jadi tetap dihitung, sekali. Suku `GREATEST`: `http_error` idealnya TIDAK ditambahkan (request-nya sudah terhitung lewat baris `network` pasangannya, §4.2) — TAPI itu hanya benar selama pasangannya memang ada. `GREATEST(0, he - paired)` mengkreditkan PERSIS SELISIH `http_error` yang tidak terpasangkan dengan `network`-nya sendiri, sehingga tiap `http_error` yatim tetap terhitung sebagai satu request miliknya — bukan hilang dari penyebut, dan bukan pula membuat `failures` lebih besar daripada `requests`. |
> | `failures` | `COUNT(network_failure)` — tidak berubah | `http_error` TETAP dihitung sebagai kegagalan di sini; yang dikoreksi hanya penghitungannya di `requests`, bukan di `failures`. |
> | `failure_rate` | `100 × failures / requests`, atau **`null`** bila `requests = 0` | Konvensi Go yang sudah ada untuk pembagi nol (null, bukan 0 — "tidak ada data" bukan "0%"). Dengan rumus `GREATEST` di atas, `requests = 0` HANYA mungkin kalau kelompok itu benar-benar tidak punya event sama sekali (baik `network` maupun `network_failure`) — kelompok seperti itu tidak akan pernah muncul sebagai baris pada endpoint ini (GROUP BY tidak menghasilkan baris untuk kelompok kosong), jadi di level host/route ini secara praktis tidak teramati; `network_failure_rate` tingkat overview TETAP bisa 0 denominator sungguhan (app/window benar-benar kosong) dan sudah lama memakai null di sana. |
> | `p50` / `p95` / `p99` | Hanya dari durasi baris **`network`** | Baris `network_failure(http_error)` adalah KOPI dari durasi pasangan `network`-nya (request yang sama) — memasukkannya menghitung durasi itu dua kali. Baris kegagalan transport tidak pernah punya respons yang selesai sungguhan, jadi durasinya (kalau ada) tidak pernah mewakili latensi nyata dan tidak boleh ikut memengaruhi persentil — termasuk saat durasinya sangat panjang (mis. timeout), yang kalau diikutkan bisa menggeser `p99` jauh dari kenyataan. Komponen `GREATEST` TIDAK memengaruhi baris ini: persentil tetap hanya dari `network`, titik. |
>
> **Kenapa komponen `GREATEST` perlu ada sama sekali.** Versi pertama koreksi ini (per keputusan sebelumnya) langsung MENGECUALIKAN setiap `http_error` dari `requests`, dengan asumsi request-nya selalu sudah terhitung lewat pasangan `network`-nya. Asumsi itu TERBUKTI salah untuk kasus:
> - **SDK versi lama** yang belum mengimplementasikan pasangan ganda §4.2 (sebelum MOB-02b di Android, atau sebelum commit pertama APMKit untuk iOS) — mengirim `network_failure(http_error)` saja, tanpa `network` pendampingnya.
> - **Platform lain, atau bug di satu platform** yang menyimpang dari pasangan ganda yang didokumentasikan, tanpa diketahui dulu oleh server.
> - **Event yang hilang** di jalur transport/ingest (jaringan device putus persis setelah satu dari dua event terkirim) — tidak ada yang menjamin pasangan sampai berdua atau tidak sama sekali.
>
> Tanpa `GREATEST`, kasus-kasus itu membuat `requests` dihitung TERLALU RENDAH, dan pada kasus ekstrem membuat `failures > requests` — contoh nyata: 1 respons sukses berpasangan + 2 `http_error` tanpa pasangan dulu terbaca `requests=1, failures=2` → *failure rate* 200%, sebuah angka yang mustahil secara definisi. `GREATEST(0, he - paired)` memperbaiki ini tanpa mengubah perilaku untuk data yang pasangannya lengkap: kalau `he ≤ paired` (kasus normal, SDK yang patuh §4.2), suku itu bernilai 0 dan hasilnya identik dengan rumus pengecualian murni di atas.
>
> Sebelum koreksi pertama, `requests` menghitung setiap baris `network` + `network_failure` tanpa pembedaan — sebuah route yang 100% gagal dengan status 404 terbaca sebagai *fail rate* 50%, bukan 100%, karena setiap kegagalan ikut menggandakan pembilang request.

> **Blok `drilldown` pada endpoint network.** Diaktifkan dengan `&host=…` (opsional `&failure_category=…`) dan berisi, selain deret waktu per menit:
>
> | Field | Kegunaan |
> |---|---|
> | `failures`, `users_affected` | Skala dampak |
> | `started`, `last_seen`, `peak` | Kapan mulai dan puncaknya — untuk anotasi pada grafik |
> | `app_versions`, `platforms`, `os_versions` | Sebaran; masing-masing dengan `count` dan `pct` |
> | `affected_version_count` / `active_version_count` | Berapa versi terdampak dari berapa versi yang aktif mengirim ke host itu |
> | `all_active_versions_affected` | `true` bila **seluruh** versi aktif terdampak |
>
> Field terakhir itu yang mengubah callout "likely cause" (FE-11) dari dugaan menjadi kesimpulan berbukti: kegagalan yang melonjak di **semua versi aplikasi sekaligus** tidak mungkin berasal dari rilis baru — polanya menunjuk ke perubahan di sisi server (rotasi sertifikat terhadap klien yang mem-pin). Sebaliknya, kegagalan yang hanya muncul di satu versi menunjuk ke regresi di versi itu. Tanpa pembanding ini, Frontend hanya bisa menyatakan dugaan.

> **Halaman ANALYZE — Devices, Releases, Performance (disetujui 2026-12-08: diusulkan Jovanes Jovanotti selaku owner, direview Ade Anugerah; apm-backend feat-037/038/039).** Tiga endpoint baca baru untuk tiga halaman yang selama ini nonaktif di sidebar. Semuanya **aditif** (§11): tidak ada field lama yang berubah, tidak ada migrasi (`device_model`, `os_version`, `app_version`, `app_build`, `hang_duration_ms` dan `lifecycle.duration_ms` sudah tersimpan). Hanya apm-backend; pilot tidak punya, tidak ada oracle paritas. Aturan bersama ketiganya:
>
> - **Parameter `days`** (default 7, 1..retensi; di luar rentang → `400`) dan **`real_users_only`** (default `true`), sama dengan `overview`. Viewer role cukup.
> - **Definisi sama dengan `overview`, tidak ditulis ulang.** Crash menurut §4.3 (hang bukan crash), penyebut sesi/user dan pembulatan 2 desimal sama dengan `crash_free_*` di atas, sehingga angka halaman ini tidak bisa berbeda dari Overview untuk jendela dan filter yang sama.
> - **`null` berarti "belum bisa dinyatakan"**, bukan 0 atau 100 (prinsip `04` §3.8). Frontend menampilkannya "—".
>
> **`GET /v1/apps/{id}/devices`** — parameter tambahan `group` = `model` (default) \| `os`. Satu baris per `device_model` (atau per `os_version`), urut `sessions` menurun:
>
> | Field | Arti |
> |---|---|
> | `key` | `device_model` atau `os_version` mentah (mis. `iPhone11,8`). **Nama yang mudah dibaca (iPhone XR) bukan urusan API** — daftar tetap di backoffice. Event tanpa nilai masuk ke `key: null`. |
> | `sessions`, `share` | Sesi dalam jendela, dan persentasenya dari seluruh sesi (jumlah `share` = 100) |
> | `crash_free_sessions` | Seperti `overview`, dihitung dalam grup itu. **`null` bila grup punya < 50 sesi** — angka dari sampel sekecil itu menyesatkan (1 crash dari 3 sesi terbaca 66,67%). |
> | `issues` | Jumlah issue berbeda yang punya ≥1 event crash di grup itu |
>
> Respons: `app_id`, `window_days`, `real_users_only`, `group`, `app_crash_free_sessions` (nilai seluruh app, untuk tanda "di bawah rata-rata"), `min_sessions` (= 50), `rows`. **Tidak ada di v1:** filter per platform, grafik per grup, tautan baris ke daftar issue.
>
> **`GET /v1/apps/{id}/releases`** — **rilis = pasangan `app_version` + `app_build`** (keputusan owner 2026-12-08), karena TestFlight memakai ulang string versi untuk build berbeda. Parameter tambahan `version` dan `build` (keduanya kosong = rilis terbaru menurut `first_seen`; `version` tanpa `build` → `400`). Event tanpa `app_build` membentuk rilis `{version, build: null}` (UI "—").
>
> | Field | Arti |
> |---|---|
> | `releases` | Daftar untuk pemilih: `{version, build, first_seen}` per rilis yang mengirim event dalam jendela, urut `first_seen` menurun |
> | `selected` | `{version, build, first_seen}` rilis yang dijawab |
> | `active_users_share`, `active_users` | Persentase dan jumlah user dalam jendela yang punya event dari rilis ini |
> | `this.crash_free_users`, `this.crash_free_sessions` | Untuk rilis terpilih saja |
> | `others.crash_free_users`, `others.crash_free_sessions` | Untuk **semua rilis lain digabung**. Seluruh blok `others` bernilai **`null`** bila hanya ada satu rilis dalam jendela — bukan error, bukan 100. |
> | `delta.crash_free_users`, `delta.crash_free_sessions` | `this − others` dalam poin persen; `null` bila salah satunya `null` |
> | `issues` | Issue **baru** dan **regresi** di rilis ini, urut `users_affected` menurun, maksimum 20: `{id, title, kind, crashes, users_affected}`. `kind` = `new` (issue ini tidak punya event dari rilis mana pun yang `first_seen`-nya lebih awal) \| `regressed` (flag `regressed` yang sudah ada, apm-backend feat-021). Mengikuti saklar grouping seperti daftar issue (§6.1). |
>
> **Perilaku rinci (dicatat 2026-12-09 dari implementasi apm-backend feat-038, menunggu review owner + Ade):** (1) `build=` kosong berarti rilis dengan build `null`; `build` tanpa `version` juga `400`. (2) Rilis yang tidak punya event dalam jendela → `404` dengan kode `release_not_found`. (3) `issues` hanya berisi issue **crash** — hang tidak ikut, sama seperti crash-free (§4.3). (4) "Baru" melihat ke belakang sampai batas retensi (30 hari), bukan hanya jendela yang dipilih, agar issue lama tidak tampil "baru" di jendela 24h. (5) `first_seen` adalah waktu event **tiba di server** (`ts_server`), sama seperti semua jendela. Akibatnya build yang event-nya tertahan di antrean app (mis. URL ingest kosong) tampil sebagai rilis terbaru saat antrean terkirim, walaupun event-nya lebih lama (`ts_client`).
>
> Respons juga membawa `app_id`, `window_days`, `real_users_only`. "Semua issue di versi ini" adalah daftar issue yang sudah ada dengan filter versinya (FE-04) — **tidak ada endpoint baru untuk itu.** **Tidak ada di v1:** pemilih A-vs-B, grafik per waktu, delta freeze-free / error rate / network, tabel Top 10.
>
> **`GET /v1/apps/{id}/performance`** — tiga blok, masing-masing bisa `null` sendiri-sendiri:
>
> | Field | Arti |
> |---|---|
> | `app_start.median_ms` | Median `duration_ms` event `lifecycle` `state: cold_start` (§4.6) dalam jendela, semua rilis |
> | `app_start.latest_median_ms`, `app_start.latest` | Median yang sama untuk rilis terbaru saja (`{version, build}`, definisi rilis sama dengan `releases`) |
> | `app_start.previous_median_ms`, `app_start.delta_pct` | Median jendela sebelumnya dengan panjang sama, dan perubahan dalam persen (negatif = lebih cepat) |
> | `app_start.daily` | `[{date, median_ms}]` per hari UTC untuk grafik; hari tanpa event `median_ms: null` |
> | `hangs.per_1000_sessions`, `hangs.previous_per_1000_sessions` | Event hang (`crash_type: hang`, recovered **dan** unresolved — bukan hanya freeze) per 1.000 sesi, penyebut sesi sama dengan `crash_free_sessions` |
> | `hangs.median_duration_ms` | Median `hang_duration_ms` dari hang yang membawanya; hang tanpa field itu tidak ikut |
> | `slowest_endpoints` | 5 route teratas menurut `p50` dari query route breakdown endpoint `network` (apm-backend feat-012) — definisi `requests`, `failure_rate` dan persentil persis seperti catatan network di atas: `{host, route, requests, p50_ms, success_rate}` dengan `success_rate = 100 − failure_rate`. Route dengan < 20 request tidak masuk. |
>
> Blok `app_start` bernilai **`null`** bila tidak ada satu pun event `cold_start` dalam jendela. SDK hanya mengirim `cold_start` bila app host memanggil `recordFirstFrame()` (§4.6). klik iDM memanggilnya sejak `4e5299a62` (branch `testing/apmkit`, 2026-12-09, belum rilis), saat splash berpindah ke Home atau onboarding; sampai build itu dirilis, data app start hanya datang dari simulator dan build debug, yang disembunyikan oleh `real_users_only`. Frontend wajib menjelaskan sebabnya, bukan menampilkan "0 ms" atau kartu kosong tanpa keterangan. Field tambahan (aditif, §11): `app_start.samples` (jumlah event `cold_start` di balik median), `hangs.hangs` dan `hangs.sessions` (pembilang dan penyebut), `min_requests` (= 20). **Tidak ada di v1:** pemilih versi, tabel cold start per versi, p95/p99, tabel endpoint lengkap (itu halaman Network).
>
> **Keputusan review (2026-12-08, owner + Ade):** (1) ambang tetap **50 sesi** (Devices) dan **20 request** (endpoint), masing-masing satu konstanta di apm-backend agar mudah diubah; (2) ANR Android **ikut** `hangs` di Performance tanpa perubahan lain, karena hang = `crash_type` `hang` **atau** `anr` (§4.3, feat-040); ANR tidak membawa `hang_duration_ms`, jadi tidak ikut `hangs.median_duration_ms`; (3) `app_build` Android adalah `versionCode` (`BuildConfig.VERSION_CODE`, `apm-android-sdk` INTEGRATION.md), iOS adalah `CFBundleVersion`, sehingga definisi rilis versi + build sama di dua platform.

---

## 11. Aturan Perubahan Kontrak

| Jenis perubahan | Contoh | Perlakuan |
|---|---|---|
| **Aditif** | Menambah atribut opsional baru | Tidak menaikkan `schema_version`. Backend abaikan field yang tidak dikenal; Frontend tangani ketiadaannya. |
| **Breaking** | Menghapus/mengganti nama field, mengubah tipe, mengubah arti enum | Naikkan `schema_version`. Backend wajib mendukung versi lama selama masih ada app terpasang yang mengirimkannya. |
| **Enum bertambah nilai** | `failure_category` dapat nilai baru | Aditif, tapi Frontend wajib punya fallback tampilan untuk nilai yang belum dikenal. |

> **Konsekuensi khas mobile:** app versi lama akan tetap terpasang di device user berbulan-bulan setelah rilis baru. Backend tidak bisa berasumsi semua client sudah upgrade — dukungan multi-versi bersifat permanen, bukan sementara.

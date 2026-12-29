# Video Downloader (serverhoss)

Aplikasi Android untuk mengunduh video dari link serverhoss.com (v2.0).

Tampilan memakai **Material 3** (Jetpack Compose), termasuk Dynamic Color / Material You di Android 12+ dan mode gelap.

**Domain mirror juga bisa.** Situs ini sering pindah domain. Aplikasi tidak terikat ke satu domain: semua langkah mengikuti domain dari link yang ditempel (atau domain tujuan redirect). Link tanpa `https://` juga diterima.

- **Satu video:** tempel link `https://<domain>/d/…`, lalu tekan **Buka**.
- **Satu folder:** tempel link `https://<domain>/f/…`, lalu tekan **Buka**. Centang video yang mau diunduh (atau **Pilih semua**), lalu tekan tombol **Download (n)** di kanan bawah. Bisa juga tekan **Download semua** untuk seluruh isi folder, atau ikon download di samping subfolder untuk mengunduh subfolder itu (beserta subfolder di dalamnya) tanpa membukanya.
- **Folder induk:** kalau folder berisi subfolder, tekan **Download semua + N subfolder** untuk mengunduh seluruh isinya sekaligus (sampai 6 tingkat). Struktur foldernya ikut tersimpan di Koleksi (`Induk/Subfolder`).
- **Progres:** setiap folder yang diunduh punya kartu progres: jumlah terdownload / total, persen, yang sedang berjalan, antre, gagal, dan MB. Video yang sudah ada di Koleksi dilewati.
- Thumbnail tampil di setiap video. Ketuk thumbnail untuk **menonton langsung di aplikasi** (pemutar Media3/ExoPlayer). Video yang sudah diunduh diputar dari file di HP.
- Link juga bisa di-*share* dari browser ke aplikasi ini.

**Download di latar:** download tetap jalan saat HP dikunci atau layar mati (layanan latar dengan satu notifikasi progres). Maksimal 2 video diunduh bersamaan, dan link tiap video baru dicari tepat sebelum diunduh supaya tidak kedaluwarsa. Kalau gagal (jaringan putus, link kedaluwarsa), video dicoba lagi otomatis sampai 2 kali.

**Bookmark:** buka folder atau video lalu ketuk ikon bookmark di kanan atas (atau ikon bookmark di baris subfolder). Semua bookmark ada di tab **Bookmark**.

**Koleksi per folder:** tab Koleksi menampilkan folder dan subfolder seperti file manager. Ketuk folder untuk masuk, tombol kembali untuk naik. Tekan lama video atau folder untuk mulai memilih, lalu pilih beberapa sekaligus (atau ikon pilih semua) dan hapus. Menghapus folder ikut menghapus semua isinya.

Video disimpan di folder khusus aplikasi (`Android/data/com.surya.videodownloader/files/Movies`), jadi **tidak tampil di Galeri maupun file explorer**. Video hanya bisa ditonton dan dihapus lewat tab **Koleksi** di aplikasi. Folder ini ikut terhapus kalau aplikasi di-uninstall.

Pemutar: tombol mundur/maju 10 detik, ketuk dua kali di kiri/kanan layar untuk mundur/maju 10 detik, dan tahan layar untuk memutar 2× lebih cepat.

APK siap pasang ada di halaman [Releases](https://github.com/punyasurya/TribunBrowser/releases) (Android 7.0+).

## Build

```bash
./gradlew assembleRelease
```

Butuh JDK 17+ dan Android SDK (compileSdk 36). Isi `local.properties` dengan `sdk.dir=<path SDK>`.
Hasil build: `app/build/outputs/apk/release/app-release.apk`.

## Cara kerja

`Resolver.kt` membaca HTML tiap halaman, tanpa nama path atau domain yang di-hardcode:
halaman video → `src` iframe player (atribut atau variabel JS yang dipasang ke `.src`) → halaman stream (iframe dari variabel JS atau `<link rel="prefetch">`) → `<source src>` / `<video src>` MP4 di CDN.
Jenis link ditentukan dari isi halaman: halaman folder berisi daftar link `/d/…`, halaman video punya player. `/d/` atau `/f/` di link hanya dipakai sebagai petunjuk cadangan.
Setiap permintaan mengirim halaman sebelumnya sebagai `Referer`; CDN menolak permintaan tanpa `Referer`, jadi download dikirim lewat DownloadManager dengan header `Referer` dan `User-Agent`.
Subfolder `/f/…` dan halaman `?page=N` di folder juga ikut dibaca.

## Rilis APK otomatis

Setiap tag `v*` yang di-push (contoh `v1.3`) akan di-build oleh GitHub Actions
(`.github/workflows/release.yml`), lalu APK-nya diunggah ke GitHub Release dengan tag itu.
Bisa juga dijalankan manual lewat tab **Actions → Release APK → Run workflow**.

Kalau secret `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD` dan `KEY_ALIAS` diisi di
Settings → Secrets and variables → Actions, APK ditandatangani dengan keystore itu.
Kalau belum diisi, APK ditandatangani dengan debug key milik runner. Akibatnya,
saat update kamu harus menghapus versi lama dulu sebelum memasang versi baru.

## Cek duplikat

Di tab **Koleksi**, tekan ikon cek duplikat di kanan atas. Setiap video dibandingkan dari:
- **isi file** (MD5 dari 1 MB awal + 1 MB akhir + ukuran), untuk menemukan file yang identik;
- **gambar** (dHash 64-bit dari frame di 20%, 50% dan 80% durasi), untuk menemukan video yang sama tapi beda resolusi atau di-encode ulang;
- **durasi**, **resolusi**, **ukuran** dan **nama file** (tanpa akhiran seperti `(1)` atau `-1`).

Hasilnya dikelompokkan sebagai *Pasti sama*, *Sangat mirip*, atau *Nama & durasi sama*. Kamu bisa menghapus per video, atau menyimpan yang terbesar dan menghapus sisanya.


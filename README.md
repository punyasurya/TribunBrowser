# Video Downloader (serverhoss)

Aplikasi Android untuk mengunduh video dari link serverhoss.com.

- **Satu video:** tempel link `https://serverhoss.com/d/…`, lalu tekan **Buka**.
- **Satu folder:** tempel link `https://serverhoss.com/f/…`, lalu tekan **Buka**. Centang video yang mau diunduh (atau **Pilih semua**), lalu tekan **Download yang dipilih**.
- Link juga bisa di-*share* dari browser ke aplikasi ini.

File tersimpan di `Download/` (video tunggal) atau `Download/<nama folder>/` (video dari folder).

APK siap pasang ada di halaman [Releases](https://github.com/punyasurya/TribunBrowser/releases) (ditandatangani dengan debug key, Android 7.0+).

## Build

```bash
./gradlew assembleRelease
```

Butuh JDK 17+ dan Android SDK (compileSdk 36). Isi `local.properties` dengan `sdk.dir=<path SDK>`.
Hasil build: `app/build/outputs/apk/release/app-release.apk`.

## Cara kerja

`Resolver.kt` menelusuri `/d/<id>` → `/ip129jk?…` → `stream.php?…` sampai menemukan `<source src>` MP4 di CDN.
CDN menolak permintaan tanpa header `Referer`, jadi download dikirim lewat DownloadManager dengan header `Referer` dan `User-Agent`.
Halaman folder `/f/<id>` dibaca dari link kartu `/d/…`. Subfolder `/f/…` dan halaman `?page=N` juga ikut dibaca.

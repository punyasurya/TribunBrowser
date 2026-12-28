package com.surya.videodownloader

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Mencari video di Koleksi yang kemungkinan sama (duplikat).
 *
 * Tiap video diberi "sidik": ukuran file, durasi, resolusi, nama yang dinormalisasi,
 * sidik isi (MD5 dari 1 MB awal + 1 MB akhir), dan sidik gambar (dHash 64-bit dari
 * 3 frame di 20%, 50% dan 80% durasi). Dua video dianggap duplikat kalau:
 *  - PASTI SAMA: ukuran sama persis dan sidik isinya sama (file identik byte-per-byte).
 *  - SANGAT MIRIP: gambar di ketiga titik hampir sama dan durasinya selisih ≤ 2 detik
 *    (misalnya video yang sama tapi di-encode ulang / beda resolusi).
 *  - NAMA SAMA: nama file sama (setelah dibuang angka urut seperti "(1)" atau "-1")
 *    dan durasinya selisih ≤ 2 detik.
 */
object DuplicateChecker {

    enum class Reason(val label: String) {
        IDENTICAL("Pasti sama (isi file identik)"),
        VISUAL("Sangat mirip (gambar & durasi hampir sama)"),
        NAME("Nama & durasi sama"),
    }

    data class Info(
        val item: LibraryItem,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val contentHash: String,
        val frameHashes: List<Long>,
        val normName: String,
    )

    data class Group(val reason: Reason, val members: List<Info>) {
        /** Total ukuran yang bisa dihemat kalau hanya satu yang disimpan. */
        val savable: Long get() = members.sortedByDescending { it.item.size }.drop(1).sumOf { it.item.size }
    }

    /** [onProgress] dipanggil dengan (sudah dianalisis, total). */
    fun scan(items: List<LibraryItem>, onProgress: (Int, Int) -> Unit): List<Group> {
        val infos = ArrayList<Info>()
        items.forEachIndexed { i, item ->
            runCatching { analyze(item) }.getOrNull()?.let { infos += it }
            onProgress(i + 1, items.size)
        }

        val n = infos.size
        val parent = IntArray(n) { it }
        val reason = arrayOfNulls<Reason>(n)
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            return r
        }
        fun note(i: Int, why: Reason) {
            val cur = reason[i]
            if (cur == null || why.ordinal < cur.ordinal) reason[i] = why
        }
        fun union(a: Int, b: Int, why: Reason) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
            note(a, why)
            note(b, why)
        }

        for (a in 0 until n) for (b in a + 1 until n) {
            val x = infos[a]
            val y = infos[b]
            val why = when {
                x.item.size == y.item.size && x.contentHash == y.contentHash -> Reason.IDENTICAL
                similarFrames(x, y) && closeDuration(x, y) -> Reason.VISUAL
                x.normName.isNotEmpty() && x.normName == y.normName && closeDuration(x, y) -> Reason.NAME
                else -> null
            }
            if (why != null) union(a, b, why)
        }

        return (0 until n).groupBy { find(it) }
            .filter { it.value.size > 1 }
            .map { (_, idx) ->
                // Alasan grup = alasan terkuat dari pasangan-pasangan di dalamnya.
                val why = idx.mapNotNull { reason[it] }.minByOrNull { it.ordinal } ?: Reason.NAME
                Group(why, idx.map { infos[it] }.sortedByDescending { it.item.size })
            }
            .sortedBy { it.reason.ordinal }
    }

    private fun closeDuration(a: Info, b: Info): Boolean =
        a.durationMs > 0 && b.durationMs > 0 && kotlin.math.abs(a.durationMs - b.durationMs) <= 2000

    private fun similarFrames(a: Info, b: Info): Boolean {
        if (a.frameHashes.size < 3 || b.frameHashes.size < 3) return false
        // Setiap frame harus mirip (jarak Hamming ≤ 10 dari 64 bit).
        return a.frameHashes.indices.all { i -> java.lang.Long.bitCount(a.frameHashes[i] xor b.frameHashes[i]) <= 10 }
    }

    private fun analyze(item: LibraryItem): Info {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(item.file.absolutePath)
            val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val hashes = if (duration > 0) {
                listOf(0.2, 0.5, 0.8).mapNotNull { pos ->
                    r.getFrameAtTime((duration * pos * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?.let { frame -> dHash(frame).also { frame.recycle() } }
                }
            } else emptyList()
            return Info(
                item = item,
                durationMs = duration,
                width = w,
                height = h,
                contentHash = contentHash(item.file),
                frameHashes = hashes,
                normName = normalizeName(item.file.nameWithoutExtension),
            )
        } finally {
            runCatching { r.release() }
        }
    }

    /** dHash: kecilkan ke 9x8 abu-abu, bandingkan tiap piksel dengan tetangga kanannya. */
    private fun dHash(src: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(src, 9, 8, true)
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (gray(small.getPixel(x, y)) > gray(small.getPixel(x + 1, y))) hash = hash or (1L shl bit)
                bit++
            }
        }
        if (small !== src) small.recycle()
        return hash
    }

    private fun gray(c: Int): Int = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000

    /** MD5 dari 1 MB awal + 1 MB akhir + ukuran: cepat, dan praktis unik untuk video. */
    private fun contentHash(f: File): String {
        val md = MessageDigest.getInstance("MD5")
        val chunk = 1024 * 1024
        RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            val buf = ByteArray(chunk)
            val head = raf.read(buf, 0, minOf(chunk.toLong(), len).toInt())
            if (head > 0) md.update(buf, 0, head)
            if (len > chunk) {
                raf.seek(maxOf(len - chunk, chunk.toLong()))
                val tail = raf.read(buf)
                if (tail > 0) md.update(buf, 0, tail)
            }
            md.update(len.toString().toByteArray())
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun normalizeName(name: String): String = name.lowercase()
        .replace(Regex("""\s*\(\d+\)$"""), "")   // "video (1)"
        .replace(Regex("""-\d$"""), "")          // "video-1" (nama ganda dari DownloadManager)
        .replace(Regex("""[^a-z0-9]+"""), "")
}

package com.hebi.gallipick.data

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.SimilarPhotoGrouper
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

private const val MAX_EDIT_PAIRS = 300
private const val MAX_ORIGINALS_PER_NAME = 24
private val editMarker = Regex("""(?:edit(?:ed)?|crop(?:ped)?|filter(?:ed)?|retouched|snapseed|편집(?:본|됨)?|수정(?:본|됨)?|보정(?:본|됨)?)[0-9]*""")
private val nameSeparators = Regex("""[\s._()\[\]-]+""")
private val cameraEdit = Regex("""img_e([0-9]{4,})""")

private data class PhotoVersion(val file: MediaItem, val stem: String, val edited: Boolean, val bits: Long)

private fun version(file: MediaItem, proof: CachedPhotoHash?): PhotoVersion? {
    if (file.kind != MediaKind.PHOTO || file.isTrashed || file.width <= 0 || file.height <= 0 ||
        file.sizeBytes <= 0 || file.volumeVersion.isBlank() || proof == null || proof.uri != file.uri ||
        proof.fingerprint != file.fingerprint || proof.volumeVersion != file.volumeVersion) return null
    val hash = proof.phash ?: return null
    if (hash.length != 16 || hash.any { it !in "0123456789abcdef" }) return null
    val bits = hash.toULong(16).toLong()
    val stem = Normalizer.normalize(file.displayName.substringBeforeLast('.'), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
    cameraEdit.matchEntire(stem)?.let {
        return PhotoVersion(file, "img_" + it.groupValues[1], true, bits)
    }
    val tokens = stem.split(nameSeparators).filter { it.isNotEmpty() }.toMutableList()
    if (tokens.isEmpty()) return null
    val marker = when {
        editMarker.matches(tokens.last()) -> tokens.lastIndex
        tokens.size > 2 && tokens.last().toIntOrNull() != null &&
            editMarker.matches(tokens[tokens.lastIndex - 1]) -> tokens.lastIndex - 1
        editMarker.matches(tokens.first()) -> 0
        else -> -1
    }
    if (marker >= 0) {
        if (marker == 0) tokens.removeAt(0) else tokens.subList(marker, tokens.size).clear()
    }
    if (tokens.isEmpty()) return null
    return PhotoVersion(file, tokens.joinToString("_"), marker >= 0, bits)
}

/** A review hint only. File names suggest direction and do not establish provenance. */
internal fun editedPhotos(
    files: List<MediaItem>,
    hashes: List<CachedPhotoHash>,
): List<Pair<MediaItem, MediaItem>> {
    if (hashes.isEmpty()) return emptyList()
    val proofs = hashes.associateBy { it.uri to it.fingerprint }
    val originals = mutableMapOf<String, MutableList<PhotoVersion>>()
    val edits = mutableListOf<PhotoVersion>()
    val seen = hashSetOf<String>()
    for (file in files) {
        val photo = version(file, proofs[file.uri to file.fingerprint]) ?: continue
        if (!seen.add(file.uri)) continue
        if (photo.edited) {
            edits += photo
        } else {
            val bucket = originals.getOrPut(photo.stem) { mutableListOf() }
            // Keep one overflow sentinel so common names cannot cause quadratic comparisons.
            if (bucket.size <= MAX_ORIGINALS_PER_NAME) bucket += photo
        }
    }
    return buildList {
        for (edit in edits.sortedBy { it.file.uri }) {
            val candidates = originals[edit.stem] ?: continue
            if (candidates.size > MAX_ORIGINALS_PER_NAME) continue
            val ratio = edit.file.width.toDouble() / edit.file.height
            var closest: MediaItem? = null
            var best = SimilarPhotoGrouper.MAX_DISTANCE + 1
            for ((file, _, _, bits) in candidates) {
                if (abs(ratio / (file.width.toDouble() / file.height) - 1.0) > 0.12) continue
                val distance = java.lang.Long.bitCount(bits xor edit.bits)
                if (distance < best) {
                    closest = file
                    best = distance
                } else if (distance == best) {
                    closest = null
                }
            }
            if (closest != null) add(closest to edit.file)
            if (size >= MAX_EDIT_PAIRS) break
        }
    }
}

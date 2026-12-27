package com.blip.scan

import kotlin.math.abs

enum class FingerprintStrength { NAME, PAYLOAD }

/** The parts of an advertisement that stay the same when a device rotates its address. */
data class AdFingerprint(val key: String, val strength: FingerprintStrength) {
    companion object {
        private const val MIN_NAME_LENGTH = 3
        private const val MIN_PAYLOAD_BYTES = 8

        fun of(ad: ParsedAdvertisement): AdFingerprint? {
            val name = ad.localName?.trim()?.takeIf { it.length >= MIN_NAME_LENGTH }
            val payload = stablePayload(ad)
            if (name == null && payload == null) return null
            val key = listOf(
                name.orEmpty(),
                ad.serviceUuids.sorted().joinToString(","),
                ad.manufacturerData.map { it.companyId }.sorted().joinToString(","),
                payload.orEmpty(),
            ).joinToString("|")
            return AdFingerprint(
                key = key,
                strength = if (payload != null) FingerprintStrength.PAYLOAD else FingerprintStrength.NAME,
            )
        }

        /** The longest manufacturer or service payload that is long enough to identify a device. */
        private fun stablePayload(ad: ParsedAdvertisement): String? {
            val payloads = ad.manufacturerData.map { "m${it.companyId}:" to it.payload } +
                ad.serviceData.map { (uuid, data) -> "s$uuid:" to data }
            val best = payloads
                .filter { (_, data) -> data.size >= MIN_PAYLOAD_BYTES && data.any { it != 0.toByte() } }
                .maxByOrNull { (_, data) -> data.size }
                ?: return null
            return best.first + best.second.toHex()
        }
    }
}

/**
 * Decides when a new randomized address is really a device already being tracked. It stays
 * conservative: the old address must have gone quiet, the signal must be similar, and exactly one
 * device may match. Two identical products nearby therefore stay separate.
 */
object RotationMerger {
    data class Candidate(
        val id: String,
        val fingerprint: AdFingerprint,
        val lastSeenMs: Long,
        val rssi: Float,
    )

    private const val MIN_GAP_MS = 1_500L
    private const val MAX_GAP_NAME_MS = 5L * 60_000L
    private const val MAX_GAP_PAYLOAD_MS = 15L * 60_000L
    private const val MAX_RSSI_DIFFERENCE = 15f

    fun findMatch(
        fingerprint: AdFingerprint,
        rssi: Int,
        nowMs: Long,
        candidates: Iterable<Candidate>,
    ): String? {
        val maxGap = when (fingerprint.strength) {
            FingerprintStrength.NAME -> MAX_GAP_NAME_MS
            FingerprintStrength.PAYLOAD -> MAX_GAP_PAYLOAD_MS
        }
        val matches = candidates.filter { candidate ->
            val gap = nowMs - candidate.lastSeenMs
            candidate.fingerprint == fingerprint &&
                gap in MIN_GAP_MS..maxGap &&
                abs(candidate.rssi - rssi) <= MAX_RSSI_DIFFERENCE
        }
        return matches.singleOrNull()?.id
    }
}

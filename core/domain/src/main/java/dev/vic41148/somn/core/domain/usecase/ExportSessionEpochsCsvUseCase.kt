package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.TrackingMode
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Single-night epoch CSV for #204 threshold tuning: the raw per-epoch inputs the
 * classifier saw, one row per 30-second epoch, oldest first.
 *
 * RFC 4180 shape: CRLF line breaks, a fixed header, and fields quoted only when
 * they need it. Numbers always use a US decimal dot, so a comma-decimal locale
 * can never split one field into two. Timestamps carry their UTC offset, so a
 * night recorded in another timezone stays unambiguous off the device.
 *
 * Calibration context (P5): when the caller passes [placement], [mode],
 * [appVersion], or [deviceModel], leading `# key=value` comment lines record
 * them before the header so an exported night stays interpretable off-device
 * (placement scales the classifier floors; mode changes the magnitude units).
 * Lines are emitted only for supplied values, so the default no-metadata
 * output is byte-identical to the legacy seven-column CSV. Parsers should skip
 * leading lines starting with `#`. [ImportSleepAsAndroidUseCase] consumes a
 * different session-export format and is unaffected either way.
 */
class ExportSessionEpochsCsvUseCase {

    operator fun invoke(
        epochs: List<SleepEpoch>,
        zone: ZoneId = ZoneId.systemDefault(),
        placement: PhonePlacement? = null,
        mode: TrackingMode? = null,
        appVersion: String? = null,
        deviceModel: String? = null
    ): String {
        val sb = StringBuilder()
        metadataLines(placement, mode, appVersion, deviceModel).forEach { line ->
            sb.append(line).append(CRLF)
        }
        sb.append(HEADER).append(CRLF)
        for (epoch in epochs.sortedBy { it.timestampMillis }) {
            val timestamp = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                OffsetDateTime.ofInstant(Instant.ofEpochMilli(epoch.timestampMillis), zone)
            )
            sb.append(csvField(timestamp)).append(',')
                .append(csvField(epoch.stage.name)).append(',')
                .append(csvField(String.format(Locale.US, "%f", epoch.movementMagnitude))).append(',')
                .append(csvField(String.format(Locale.US, "%f", epoch.movementVariability))).append(',')
                .append(csvField(epoch.vecRms?.let { String.format(Locale.US, "%f", it) } ?: "")).append(',')
                .append(csvField(epoch.deltaThetaMaxDeg?.let { String.format(Locale.US, "%f", it) } ?: "")).append(',')
                .append(csvField(epoch.featureVersion?.toString() ?: ""))
                .append(CRLF)
        }
        return sb.toString()
    }

    private fun metadataLines(
        placement: PhonePlacement?,
        mode: TrackingMode?,
        appVersion: String?,
        deviceModel: String?
    ): List<String> = buildList {
        placement?.let { add("# placement=${it.name}") }
        mode?.let { add("# mode=${it.name}") }
        // Free-form values can never be allowed to break the line structure.
        appVersion?.replace('\r', ' ')?.replace('\n', ' ')?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { add("# app_version=$it") }
        deviceModel?.replace('\r', ' ')?.replace('\n', ' ')?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { add("# device_model=$it") }
    }

    private fun csvField(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }

    private companion object {
        const val HEADER = "timestamp_iso_with_offset,stage,movement_magnitude,movement_variability,vec_rms,delta_theta_max_deg,feature_version"
        const val CRLF = "\r\n"
    }
}

/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.share

import androidx.compose.runtime.Immutable

/**
 * Type of content to be shared.
 * Maps to HarmonyOS utd types:
 * - TEXT  → utd.UniformDataType.PLAIN_TEXT
 * - LINK  → utd.UniformDataType.HYPERLINK
 * - HTML  → utd.UniformDataType.HTML
 * - IMAGE → utd.UniformDataType.IMAGE (PNG/JPEG auto-detected)
 * - VIDEO → utd.UniformDataType.VIDEO
 * - AUDIO → utd.UniformDataType.AUDIO
 * - FILE  → utd.UniformDataType.GENERAL_FILE
 */
@Immutable
enum class ShareContentType(val value: String) {
    TEXT("text"),
    LINK("link"),
    HTML("html"),
    IMAGE("image"),
    VIDEO("video"),
    AUDIO("audio"),
    FILE("file");

    companion object {
        fun fromString(value: String): ShareContentType =
            entries.find { it.value == value } ?: TEXT
    }
}

/**
 * Share data record, corresponding to HarmonyOS SharedRecord.
 * Unsupported platform fields are silently ignored.
 *
 * @param type          Content type
 * @param content       Text/link/HTML content (required for TEXT/LINK/HTML types)
 * @param uri           File URI (file:// protocol, required for IMAGE/VIDEO/AUDIO/FILE types)
 * @param title         Title
 * @param description   Description (HarmonyOS/iOS supported)
 * @param label         Label (displayed in HarmonyOS single-selection mode, ignored on other platforms)
 * @param thumbnail     Thumbnail bytes (≤32KB, HarmonyOS prioritizes over thumbnailUri)
 * @param thumbnailUri  Thumbnail URI (HarmonyOS API 12+)
 * @param extraData     Extension data (HarmonyOS supported)
 */
data class ShareItem(
    val type: ShareContentType,
    val content: String? = null,
    val uri: String? = null,
    val title: String? = null,
    val description: String? = null,
    val label: String? = null,
    val thumbnail: ByteArray? = null,
    val thumbnailUri: String? = null,
    val extraData: Map<String, String>? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ShareItem) return false
        if (type != other.type) return false
        if (content != other.content) return false
        if (uri != other.uri) return false
        if (title != other.title) return false
        if (description != other.description) return false
        if (label != other.label) return false
        if (thumbnail != null) {
            if (other.thumbnail == null) return false
            if (!thumbnail.contentEquals(other.thumbnail)) return false
        } else if (other.thumbnail != null) return false
        if (thumbnailUri != other.thumbnailUri) return false
        if (extraData != other.extraData) return false
        return true
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + (content?.hashCode() ?: 0)
        result = 31 * result + (uri?.hashCode() ?: 0)
        result = 31 * result + (title?.hashCode() ?: 0)
        result = 31 * result + (description?.hashCode() ?: 0)
        result = 31 * result + (label?.hashCode() ?: 0)
        result = 31 * result + (thumbnail?.contentHashCode() ?: 0)
        result = 31 * result + (thumbnailUri?.hashCode() ?: 0)
        result = 31 * result + (extraData?.hashCode() ?: 0)
        return result
    }
}

/** Preview mode for share panel (HarmonyOS feature, ignored on other platforms) */
@Immutable
enum class SharePreviewMode(val value: String) {
    /** Thumbnail card, recommended for text/links */
    DEFAULT("default"),
    /** Detailed preview, recommended for images/videos */
    DETAIL("detail");

    companion object {
        fun fromString(value: String): SharePreviewMode =
            entries.find { it.value == value } ?: DEFAULT
    }
}

/** Selection mode for share panel (HarmonyOS feature, ignored on other platforms) */
@Immutable
enum class ShareSelectionMode(val value: String) {
    /** Single selection (user picks one record to share when multiple records exist) */
    SINGLE("single"),
    /** Batch (share all records together) */
    BATCH("batch");

    companion object {
        fun fromString(value: String): ShareSelectionMode =
            entries.find { it.value == value } ?: SINGLE
    }
}

/**
 * System abilities that can be excluded from share panel (HarmonyOS API 12+, ignored on other platforms).
 * Maps to systemShare.ShareAbilityType enum values.
 */
@Immutable
enum class ShareAbilityType {
    /** Copy to clipboard */
    COPY_TO_PASTEBOARD,
    /** Save to media library */
    SAVE_TO_MEDIA_ASSET,
    /** Save as file */
    SAVE_AS_FILE,
    /** Print */
    PRINT,
    /** Save to super hub */
    SAVE_TO_SUPERHUB
}

/** Anchor position for share panel popup (HarmonyOS supported, ignored on other platforms) */
data class ShareAnchor(
    val x: Float,
    val y: Float,
    val width: Float = 0f,
    val height: Float = 0f
)

/**
 * Share configuration.
 *
 * @param previewMode       Preview mode (HarmonyOS)
 * @param selectionMode     Selection mode (HarmonyOS)
 * @param anchor            Anchor position (HarmonyOS)
 * @param excludedAbilities Excluded system abilities list (HarmonyOS API 12+)
 */
data class ShareConfig(
    val previewMode: SharePreviewMode = SharePreviewMode.DEFAULT,
    val selectionMode: ShareSelectionMode = ShareSelectionMode.SINGLE,
    val anchor: ShareAnchor? = null,
    val excludedAbilities: List<ShareAbilityType> = emptyList()
)

/**
 * Result of share operation.
 */
sealed class ShareResult {
    /**
     * Share completed.
     * @param targetApp Target application identifier:
     *  - HarmonyOS API 18+ (5.1.0+): from shareCompleted event, format: bundleName#moduleName#abilityName
     *  - HarmonyOS API 11~17: from dismiss event, targetApp is null
     *  - iOS: activityType string
     *  - Android: always null
     */
    data class Completed(val targetApp: String? = null) : ShareResult()

    /** User cancelled */
    object Cancelled : ShareResult()

    /** Share failed */
    data class Failed(val error: String) : ShareResult()
}

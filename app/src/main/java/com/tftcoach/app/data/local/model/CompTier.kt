package com.tftcoach.app.data.local.model

import kotlinx.serialization.Serializable

/**
 * Meta composition strength tier for the current TFT patch.
 */
@Serializable
enum class CompTier(val sortOrder: Int) {
    S(0),
    A(1),
    B(2);

    companion object {
        fun fromString(raw: String?): CompTier {
            if (raw.isNullOrBlank()) return B
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: B
        }
    }
}

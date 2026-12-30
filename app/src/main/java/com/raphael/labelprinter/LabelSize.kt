package com.raphael.labelprinter

enum class LabelSize(
    val displayName: String,
    val widthMm: Int,
    val heightMm: Int,
) {
    SIZE_100X150("100 x 150 mm", 100, 150),
    SIZE_78X100("78 x 100 mm", 78, 100);

    val widthDots: Int get() = widthMm * 8
    val heightDots: Int get() = heightMm * 8

    companion object {
        fun fromOrdinal(ordinal: Int): LabelSize = entries.getOrElse(ordinal) { SIZE_78X100 }
    }
}

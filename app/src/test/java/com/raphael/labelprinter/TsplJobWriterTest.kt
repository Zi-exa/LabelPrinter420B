package com.raphael.labelprinter

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TsplJobWriterTest {
    @Test
    fun `writes label setup bitmap payload and print command`() {
        val output = ByteArrayOutputStream()

        TsplJobWriter.write(
            output = output,
            bitmap = byteArrayOf(0xa1.toByte()),
            pixelWidth = 8,
            pixelHeight = 1,
            copies = 2,
        )

        val expected = buildList<Byte> {
            addAll(
                (
                    "SIZE 100 mm,150 mm\r\n" +
                        "GAP 2 mm,0 mm\r\n" +
                        "DIRECTION 1,0\r\n" +
                        "REFERENCE 0,0\r\n" +
                        "DENSITY 8\r\n" +
                        "SPEED 3\r\n" +
                        "CLS\r\n" +
                        "BITMAP 0,0,1,1,0,"
                ).toByteArray(Charsets.US_ASCII).toList(),
            )
            // TSPL BITMAP is inverted: internal 1=black -> TSPL 0=black (ones-complement)
            add(0x5e.toByte())
            addAll("\r\nPRINT 2,1\r\n".toByteArray(Charsets.US_ASCII).toList())
        }.toByteArray()

        assertArrayEquals(expected, output.toByteArray())
    }
    @Test
    fun `writes 78 by 100 label size`() {
        val output = ByteArrayOutputStream()
        TsplJobWriter.write(
            output = output,
            bitmap = ByteArray(LabelSize.SIZE_78X100.widthDots / 8 * LabelSize.SIZE_78X100.heightDots),
            pixelWidth = LabelSize.SIZE_78X100.widthDots,
            pixelHeight = LabelSize.SIZE_78X100.heightDots,
            labelSize = LabelSize.SIZE_78X100,
        )
        assertTrue(output.toString(Charsets.US_ASCII).startsWith("SIZE 78 mm,100 mm\r\n"))
        assertTrue(LabelSize.SIZE_78X100.widthDots == 624)
        assertTrue(LabelSize.SIZE_78X100.heightDots == 800)
    }
}

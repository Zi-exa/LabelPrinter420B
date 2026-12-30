package com.raphael.labelprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import java.io.FileNotFoundException
import java.io.OutputStream

object PdfLabelRenderer {

    fun pageCount(context: Context, uri: Uri): Int =
        openRenderer(context, uri) { renderer -> renderer.pageCount }

    fun printAll(
        context: Context,
        uri: Uri,
        output: OutputStream,
        copies: Int = 1,
        selectedPages: List<Int>? = null,
        quality: PrintQuality = PrintQuality.NORMAL,
        labelSize: LabelSize = LabelSize.SIZE_78X100,
        offsetXDots: Int = 0,
        offsetYDots: Int = 0,
        scalePercent: Int = 100,
        onPage: (page: Int, total: Int) -> Unit,
    ): Int = openRenderer(context, uri) { renderer ->
        val total = renderer.pageCount
        require(total > 0) { "PDF tidak memiliki halaman" }
        val pagesToPrint: List<Int> = if (selectedPages == null) {
            (1..total).toList()
        } else {
            require(selectedPages.isNotEmpty()) { "Tidak ada halaman dipilih" }
            selectedPages.forEach {
                require(it in 1..total) { "Halaman $it di luar rentang 1..$total" }
            }
            // de-duplicate preserving order
            val seen = linkedSetOf<Int>()
            selectedPages.filter { seen.add(it) }
        }
        require(pagesToPrint.isNotEmpty()) { "Tidak ada halaman dipilih" }
        var printed = 0
        for (pageNumber in pagesToPrint) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException("Print dibatalkan")
            }
            val index = pageNumber - 1
            renderer.openPage(index).use { page ->
                val bitmapData = renderMonochrome(page, quality, labelSize, offsetXDots, offsetYDots, scalePercent)
                printed++
                onPage(printed, pagesToPrint.size)
                TsplJobWriter.write(
                    output = output,
                    bitmap = bitmapData,
                    pixelWidth = labelSize.widthDots,
                    pixelHeight = labelSize.heightDots,
                    copies = copies,
                    density = quality.density,
                    speed = quality.speed,
                    labelSize = labelSize,
                )
            }
        }
        printed
    }

    private fun renderMonochrome(
        page: PdfRenderer.Page,
        quality: PrintQuality = PrintQuality.NORMAL,
        labelSize: LabelSize = LabelSize.SIZE_78X100,
        offsetXDots: Int = 0,
        offsetYDots: Int = 0,
        scalePercent: Int = 100,
    ): ByteArray {
        val labelWidthDots = labelSize.widthDots
        val labelHeightDots = labelSize.heightDots
        val bitmap = Bitmap.createBitmap(
            labelWidthDots,
            labelHeightDots,
            Bitmap.Config.ARGB_8888,
        )
        return try {
            bitmap.eraseColor(Color.WHITE)
            val scaledWidth = (labelWidthDots * scalePercent / 100).coerceAtLeast(1)
            val scaledHeight = (labelHeightDots * scalePercent / 100).coerceAtLeast(1)
            val fitted = PrintGeometry.fit(
                sourceWidth = page.width,
                sourceHeight = page.height,
                targetWidth = scaledWidth,
                targetHeight = scaledHeight,
            )
            val left = (labelWidthDots - scaledWidth) / 2 + fitted.left + offsetXDots
            val top = (labelHeightDots - scaledHeight) / 2 + fitted.top + offsetYDots
            val destination = Rect(
                left,
                top,
                left + fitted.width,
                top + fitted.height,
            )
            page.render(bitmap, destination, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

            val pixels = IntArray(labelWidthDots * labelHeightDots)
            bitmap.getPixels(
                pixels,
                0,
                labelWidthDots,
                0,
                0,
                labelWidthDots,
                labelHeightDots,
            )
            if (quality.useDithering) {
                MonochromeEncoder.encodeWithDithering(
                    argbPixels = pixels,
                    width = labelWidthDots,
                    height = labelHeightDots,
                    threshold = quality.threshold,
                )
            } else {
                MonochromeEncoder.encode(
                    argbPixels = pixels,
                    width = labelWidthDots,
                    height = labelHeightDots,
                    threshold = quality.threshold,
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    private inline fun <T> openRenderer(
        context: Context,
        uri: Uri,
        block: (PdfRenderer) -> T,
    ): T {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw FileNotFoundException("PDF tidak ditemukan")
        return descriptor.use {
            PdfRenderer(it).use(block)
        }
    }
}

package com.ensignenterprises.audio.library

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

internal fun decodeDesktopCover(bytes: ByteArray): ImageBitmap? =
    MemoryCacheImageInputStream(bytes.inputStream()).use { input ->
        val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
        try {
            reader.setInput(input, true, true)
            if (reader.getWidth(0) !in 1..COVER_MAX_EDGE || reader.getHeight(0) !in 1..COVER_MAX_EDGE) return null
            reader.read(0).toComposeImageBitmap()
        } finally {
            reader.dispose()
        }
    }

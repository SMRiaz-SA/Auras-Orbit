package com.lagradost.cloudstream3.desktop.ui.screens.profile

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.imageio.ImageIO

/** Bounds avatar decoding before either ImageIO or the native preview allocates pixels. */
internal object AvatarImageBudget {
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_PIXELS = 16_000_000L
    private const val MAX_ANIMATION_PIXELS = 64_000_000L
    private const val MAX_FRAMES = 512

    fun decodeFirstFrame(bytes: ByteArray): BufferedImage {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Invalid avatar size" }
        val input = ImageIO.createImageInputStream(ByteArrayInputStream(bytes))
            ?: throw IOException("Unsupported avatar image")
        input.use { stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) throw IOException("Unsupported avatar image")
            val reader = readers.next()
            try {
                reader.setInput(stream, false)
                val isGif = reader.formatName.equals("gif", ignoreCase = true)
                if (isGif) {
                    val root = reader.streamMetadata?.getAsTree("javax_imageio_gif_stream_1.0")
                        ?: throw IOException("Missing GIF screen metadata")
                    val children = root.childNodes
                    val screen = (0 until children.length).map { children.item(it) }
                        .firstOrNull { it.nodeName == "LogicalScreenDescriptor" }
                        ?: throw IOException("Missing GIF screen dimensions")
                    val width = screen.attributes.getNamedItem("logicalScreenWidth")?.nodeValue?.toIntOrNull() ?: 0
                    val height = screen.attributes.getNamedItem("logicalScreenHeight")?.nodeValue?.toIntOrNull() ?: 0
                    require(width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS) {
                        "Avatar screen dimensions are too large"
                    }
                }
                val count = if (isGif) reader.getNumImages(true) else 1
                require(count in 1..MAX_FRAMES) { "Avatar contains too many frames" }
                var totalPixels = 0L
                for (index in 0 until count) {
                    val width = reader.getWidth(index)
                    val height = reader.getHeight(index)
                    val pixels = width.toLong() * height
                    require(width > 0 && height > 0 && pixels <= MAX_PIXELS) { "Avatar dimensions are too large" }
                    totalPixels += pixels
                    require(totalPixels <= MAX_ANIMATION_PIXELS) { "Avatar animation is too large" }
                }
                return reader.read(0) ?: throw IOException("Unable to decode avatar")
            } finally {
                reader.dispose()
            }
        }
    }
}

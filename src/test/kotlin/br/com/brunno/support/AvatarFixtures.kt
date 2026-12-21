package br.com.brunno.support

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

fun png(
    width: Int = 1,
    height: Int = 1,
): ByteArray =
    ByteArrayOutputStream().use {
        check(ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY), "png", it))
        it.toByteArray()
    }

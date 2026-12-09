package com.openkaraoke.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import java.util.*
import kotlin.math.roundToInt

/**
 * Renders a QR code for the given data (e.g. "http://192.168.1.50:8080/join").
 * Uses zxing-android-embedded for encoding, drawn on a Compose Canvas.
 *
 * If zxing is not available, falls back to a text-only display of the data.
 */
@Composable
fun QrCode(
    data: String,
    sizeDp: Dp = 240.dp,
    onError: (Throwable) -> Unit = {}
) {
    val qrMatrix = remember(data) {
        try {
            generateQrMatrix(data)
        } catch (e: Exception) {
            onError(e)
            null
        }
    }

    Box(
        modifier = Modifier.size(sizeDp).background(Color.White),
        contentAlignment = Alignment.Center
    ) {
        if (qrMatrix != null) {
            val moduleSize = (sizeDp.toPx() / qrMatrix.width).roundToInt().toFloat()
            Canvas(
                modifier = Modifier.size(sizeDp)
            ) {
                drawQrMatrix(qrMatrix, moduleSize)
            }
        } else {
            Text(
                text = data,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(16.dp)
            )
        }
    }
}

private fun generateQrMatrix(data: String): BitMatrix {
    val writer = QRCodeWriter()
    val hints = HashMap<EncodeHintType, Any>()
    hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
    hints[EncodeHintType.ERROR_CORRECTION] = com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M
    return writer.encode(data, BarcodeFormat.QR_CODE, 400, 400, hints)
}

private fun DrawScope.drawQrMatrix(matrix: BitMatrix, moduleSize: Float) {
    val black = Color(0xFF000000)
    val width = matrix.width
    val height = matrix.height
    for (y in 0 until height) {
        for (x in 0 until width) {
            if (matrix.get(x, y)) {
                drawRect(
                    color = black,
                    topLeft = androidx.compose.ui.geometry.Offset(x * moduleSize, y * moduleSize),
                    size = androidx.compose.ui.size(moduleSize, moduleSize)
                )
            }
        }
    }
}

/**
 * Simple borderless card wrapper used for the TV QR badge.
 */
@Composable
fun QrBadge(
    data: String,
    sizeDp: Dp = 80.dp
) {
    Column(
        modifier = Modifier
            .size(sizeDp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape = CircleShape)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        QrCode(data = data, sizeDp = (sizeDp - 16.dp), onError = {})
        Text(
            text = "Scan",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

package com.arixon.arixcall

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

private val ArixQrGold = Color(0xFFD8AE55)

internal fun parseArixQrUid(raw: String): String? {
    val value = raw.trim()
    val uid = if (value.startsWith("ARIXCALL:UID:", ignoreCase = true)) {
        value.substringAfter(":", "").substringAfter(":", "")
    } else value
    return uid.takeIf { it.matches(Regex("\\d{10}")) }
}

@Composable
internal fun ArixQrCode(uid: String, modifier: Modifier = Modifier) {
    val bitmap = remember(uid) {
        runCatching {
            val hints = mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 2
            )
            val matrix = QRCodeWriter().encode("ARIXCALL:UID:$uid", BarcodeFormat.QR_CODE, 720, 720, hints)
            Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888).also { image ->
                for (x in 0 until 720) for (y in 0 until 720) {
                    image.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                }
            }
        }.getOrNull()
    }
    if (bitmap != null) {
        Surface(color = Color.White, shape = RoundedCornerShape(16.dp), modifier = modifier) {
            Image(bitmap.asImageBitmap(), contentDescription = "Your ARIX QR code",
                modifier = Modifier.fillMaxWidth().padding(12.dp).aspectRatio(1f))
        }
    } else {
        Text("QR code could not be generated.", color = Color(0xFFFF8A80), fontSize = 12.sp)
    }
}

@Composable
internal fun ArixQrScannerButton(onScanned: (String) -> Unit) {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val uid = result.contents?.let(::parseArixQrUid)
        if (uid != null) onScanned(uid)
    }
    IconButton(onClick = {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan an ARIX CALL QR code")
            setBeepEnabled(false)
            setOrientationLocked(false)
        }
        launcher.launch(options)
    }) {
        Icon(Icons.Default.QrCodeScanner, contentDescription = "Scan QR code", tint = ArixQrGold)
    }
}

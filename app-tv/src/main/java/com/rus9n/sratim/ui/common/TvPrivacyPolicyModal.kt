package com.rus9n.sratim.ui.common

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.rus9n.sratim.BuildConfig
import com.rus9n.sratim.core.data.PrivacyPolicyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

@Composable
fun TvPrivacyPolicyFooter(
    onOpenPrivacyPolicy: () -> Unit,
    modifier: Modifier = Modifier,
    showVersion: Boolean = true,
    upTargetFocusRequester: FocusRequester? = null,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showVersion) {
            Text(
                text = "v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelSmall,
                color = Color.Gray,
            )
        }
        OutlinedButton(
            onClick = onOpenPrivacyPolicy,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            modifier = if (upTargetFocusRequester != null) {
                Modifier.focusProperties { up = upTargetFocusRequester }
            } else {
                Modifier
            },
        ) {
            Text(
                text = "Privacy Policy",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
fun TvPrivacyPolicyModal(
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val closeFocusRequester = remember { FocusRequester() }
    val browserFocusRequester = remember { FocusRequester() }
    var noBrowserNotice by remember { mutableStateOf(false) }

    val qrBitmap by produceState<ImageBitmap?>(initialValue = null) {
        value = withContext(Dispatchers.Default) {
            encodePrivacyQrBitmap()
        }
    }

    LaunchedEffect(Unit) {
        yield()
        try {
            closeFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.84f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .onPreviewKeyEvent { event ->
                val code = event.nativeKeyEvent.keyCode
                code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            modifier = Modifier
                .width(740.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF16161A))
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)), RoundedCornerShape(18.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(28.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(168.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (qrBitmap != null) Color.White else Color(0xFF22222A))
                        .padding(8.dp),
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap!!,
                            contentDescription = "Privacy Policy QR Code",
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Text(
                    text = "Scan to read on phone",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.LightGray,
                    textAlign = TextAlign.Center,
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Privacy Policy",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )

                Text(
                    text = "${PrivacyPolicyConfig.PRIVACY_POLICY_URL}  •  ${PrivacyPolicyConfig.CONTACT_EMAIL}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF90CAF9),
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 210.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PrivacyPolicyConfig.SUMMARY_POINTS.forEach { bullet ->
                        Text(
                            text = "• $bullet",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.LightGray,
                        )
                    }
                }

                if (noBrowserNotice) {
                    Text(
                        text = "No web browser is installed on this TV. Scan the QR code or open ${PrivacyPolicyConfig.PRIVACY_POLICY_URL} on another device.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFFB74D),
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .focusRequester(closeFocusRequester)
                            .focusProperties {
                                right = browserFocusRequester
                                left = closeFocusRequester
                            },
                    ) {
                        Text("Close")
                    }
                    OutlinedButton(
                        onClick = {
                            if (!PrivacyPolicyConfig.openInBrowser(context)) {
                                noBrowserNotice = true
                            }
                        },
                        modifier = Modifier
                            .focusRequester(browserFocusRequester)
                            .focusProperties {
                                left = closeFocusRequester
                                right = browserFocusRequester
                            },
                    ) {
                        Text("Open in Browser")
                    }
                }
            }
        }
    }
}

private const val PRIVACY_QR_SIZE_PX = 384

private fun encodePrivacyQrBitmap(): ImageBitmap? {
    return try {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(
            PrivacyPolicyConfig.PRIVACY_POLICY_URL,
            BarcodeFormat.QR_CODE,
            PRIVACY_QR_SIZE_PX,
            PRIVACY_QR_SIZE_PX,
            hints,
        )
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        val black = Color.Black.toArgb()
        val white = Color.White.toArgb()
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (matrix[x, y]) black else white
            }
        }
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

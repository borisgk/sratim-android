package com.rus9n.sratim.mobile.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.rus9n.sratim.core.data.PrivacyPolicyConfig
import com.rus9n.sratim.mobile.BuildConfig

@Composable
fun MobilePrivacyPolicyFooter(
    modifier: Modifier = Modifier,
    showVersion: Boolean = true,
) {
    val context = LocalContext.current
    var showFallbackDialog by remember { mutableStateOf(false) }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showVersion) {
            Text(
                text = "v${BuildConfig.VERSION_NAME}  •  ",
                style = MaterialTheme.typography.labelSmall,
                color = Color.Gray,
            )
        }
        TextButton(
            onClick = {
                if (!PrivacyPolicyConfig.openInBrowser(context)) {
                    showFallbackDialog = true
                }
            },
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Text(
                text = "Privacy Policy",
                style = MaterialTheme.typography.labelSmall.copy(
                    textDecoration = TextDecoration.Underline,
                ),
                color = Color.LightGray,
            )
        }
    }

    if (showFallbackDialog) {
        AlertDialog(
            onDismissRequest = { showFallbackDialog = false },
            title = { Text("Privacy Policy") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrivacyPolicyConfig.SUMMARY_POINTS.forEach { bullet ->
                        Text(
                            text = "• $bullet",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Full policy: ${PrivacyPolicyConfig.PRIVACY_POLICY_URL}\nContact: ${PrivacyPolicyConfig.CONTACT_EMAIL}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showFallbackDialog = false }) {
                    Text("Close")
                }
            },
        )
    }
}

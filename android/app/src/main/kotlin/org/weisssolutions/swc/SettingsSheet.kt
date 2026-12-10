package org.weisssolutions.swc

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    gateState: AppGateState,
    auth: AndroidDeviceAuth,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        gateState.refreshUsage(auth)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onDismiss) { Text("Done") }
            }

            Text("Daily Allowance", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

            val usage = gateState.usage
            if (usage != null) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        formatUsd(usage.usedUsd),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "of ${formatUsd(usage.limitUsd)} used today",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                LinearProgressIndicator(
                    progress = { usage.progressFraction },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = if (usage.progressFraction >= 0.9f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("${formatUsd(usage.remainingUsd)} remaining", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    usage.resetsAt?.let { instant ->
                        val formatted = DateTimeFormatter.ofPattern("h:mm a")
                            .withZone(ZoneId.systemDefault())
                            .format(instant)
                        Text("Resets $formatted", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                Text("Requests today: ${usage.requestCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (gateState.isLoadingUsage) {
                Text("Checking daily allowance...", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (gateState.usageError != null) {
                Text(gateState.usageError!!, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            TextButton(
                onClick = { scope.launch { gateState.refreshUsage(auth) } },
                enabled = !gateState.isLoadingUsage,
            ) {
                Text("Refresh")
            }

            HorizontalDivider()

            Text("About", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Standard Works Corpus v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
            for ((title, url) in listOf(
                "Visit standardworkscorpus.org" to AppConfig.SITE_URL,
                "Terms of Service" to "${AppConfig.SITE_URL}/terms",
                "Privacy Policy" to "${AppConfig.SITE_URL}/privacy",
            )) {
                TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) {
                    Text(title)
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun formatUsd(amount: Double): String {
    val fmt = NumberFormat.getCurrencyInstance(Locale.US)
    fmt.minimumFractionDigits = 2
    fmt.maximumFractionDigits = 4
    return fmt.format(amount)
}

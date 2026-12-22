package com.kafi.iptv.ui.update

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Blocking screen shown when the admin has forced an update and the installed
 * build is below the required versionCode. The rest of the app is unreachable.
 */
@Composable
fun UpdateRequiredScreen(
    message: String,
    updateUrl: String,
    installedVersion: String,
    requiredVersion: String = "",
    onRecheck: (() -> Unit)? = null
) {
    val context = LocalContext.current
    // The URL comes from remote config; only web links are ever opened, so a
    // tampered value can't fire arbitrary intents (intent://, market://, ...).
    val safeUpdateUri = remember(updateUrl) {
        runCatching { Uri.parse(updateUrl) }.getOrNull()
            ?.takeIf { it.scheme?.lowercase() in setOf("http", "https") }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "K",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                "Update required",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            if (safeUpdateUri != null) {
                Button(onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, safeUpdateUri))
                    }
                }) {
                    Text("Update now")
                }
            } else {
                Text(
                    "Download the latest version from where you installed this app, then reopen it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            val versions = buildList {
                if (installedVersion.isNotBlank()) add("Installed $installedVersion")
                if (requiredVersion.isNotBlank()) add("Required $requiredVersion")
            }.joinToString("  •  ")
            if (versions.isNotBlank()) {
                Text(
                    versions,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            if (onRecheck != null) {
                TextButton(onClick = onRecheck) { Text("Check again") }
            }
        }
    }
}
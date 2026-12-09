package org.weisssolutions.swc

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.openchatui.ui.foundation.prefersDarkAppearance
import dev.openchatui.ui.workspace.ChatWorkspaceView
import dev.openchatui.ui.workspace.WorkspaceShellOptions

class MainActivity : ComponentActivity() {
    private lateinit var model: CorpusAppModel

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val apiBaseUrl = if (BuildConfig.DEBUG) {
            intent?.getStringExtra("api_base_url")?.takeIf { it.isNotBlank() } ?: AppConfig.API_BASE_URL
        } else {
            AppConfig.API_BASE_URL
        }
        val debugPrompt = if (BuildConfig.DEBUG) intent?.getStringExtra("debug_prompt") else null
        val openSettings = if (BuildConfig.DEBUG) intent?.getBooleanExtra("debug_open_settings", false) == true else false
        model = CorpusAppModel(applicationContext, apiBaseUrl = apiBaseUrl)
        model.start(debugPrompt = debugPrompt, openSettings = openSettings)

        setContent {
            val isDark = model.configuration.resolvedTheme(isSystemInDarkTheme()).prefersDarkAppearance
            LaunchedEffect(isDark) {
                val style = if (isDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.argb(0x80, 0x1B, 0x1B, 0x1B))
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }

            MaterialTheme {
                if (model.gateState.updateRequired) {
                    UpdateRequiredScreen(
                        message = model.gateState.updateMessage,
                        updateUrl = model.gateState.updateUrl,
                    )
                } else {
                    ChatWorkspaceView(
                        workspace = model.workspace,
                        configuration = model.configuration,
                        options = WorkspaceShellOptions(
                            sidebar = true,
                            incognito = false,
                            projects = false,
                            bottomBar = false,
                        ),
                    )
                    if (model.isSettingsOpen) {
                        SettingsSheet(
                            gateState = model.gateState,
                            auth = model.auth,
                            onDismiss = { model.isSettingsOpen = false },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        model.onResume()
    }

    override fun onDestroy() {
        super.onDestroy()
        model.close()
    }
}

@Composable
private fun UpdateRequiredScreen(message: String, updateUrl: String?) {
    val context = LocalContext.current
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        ) {
            Image(
                painter = painterResource(R.drawable.brand_mark),
                contentDescription = "Standard Works Corpus",
                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(16.dp)),
            )
            Text("Update Required", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(
                message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (!updateUrl.isNullOrBlank()) {
                Button(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(updateUrl)))
                }) {
                    Text("Update")
                }
            }
        }
    }
}

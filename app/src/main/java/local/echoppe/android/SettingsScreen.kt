package local.echoppe.android

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
fun SettingsScreen(state: State) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val settings = state.settings
    var choosing by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf(false) }
    var notifies by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        notifies = News.allowed(context)
        onPauseOrDispose {}
    }
    Page("Settings") {
        Section("Updates") {
            row {
                Box {
                    Line("Look for updates", interval(settings.hours), R.drawable.sym_schedule, onClick = { choosing = true })
                    DropdownMenu(choosing, { choosing = false }, shape = MaterialTheme.shapes.medium) {
                        for (hours in listOf(0, 6, 12, 24, 72, 168)) DropdownMenuItem({ Text(interval(hours)) }, { choosing = false; Store.change { it.copy(hours = hours) } })
                    }
                }
            }
            row { SwitchLine("Only on Wi-Fi", "Or another network that costs nothing", settings.unmetered, R.drawable.sym_wifi, settings.hours > 0) { on -> Store.change { it.copy(unmetered = on) } } }
            row {
                SwitchLine("Install them by itself", "Through Shizuku, when it runs. An app that is open closes for its update.", settings.automatic, R.drawable.sym_update, settings.hours > 0) { on -> Store.change { it.copy(automatic = on) } }
            }
            if (!notifies) row {
                Line("Notifications are off", "The store cannot tell you about updates", R.drawable.sym_notifications, onClick = { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) })
            }
        }
        Section("Installing") {
            row { Line("Shizuku", state.access.text, if (state.access == Access.Ready) R.drawable.sym_check_circle else R.drawable.sym_warning, onClick = { openShizuku(context, state.access) }.takeIf { state.access != Access.NotInstalled }) }
        }
        Section("Sources") {
            row { Line("Sources", "Repositories, Google Play and links", R.drawable.sym_storefront, onClick = { nav.go(Screen.Sources) }) }
            row { Line("GitHub token", if (settings.token.isEmpty()) "None. GitHub answers 60 questions an hour, about one for each link." else "In use, and kept encrypted on this phone", R.drawable.sym_key, onClick = { token = true }) }
        }
        val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        Text("Échoppe $version", Modifier.padding(24.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (token) TokenDialog(settings.token.isNotEmpty()) { token = false }
}

private fun interval(hours: Int) = when (hours) {
    0 -> "Only when you ask"
    24 -> "Every day"
    72 -> "Every three days"
    168 -> "Every week"
    else -> "Every $hours hours"
}

@Composable
private fun TokenDialog(has: Boolean, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismiss,
        title = { Text("GitHub token") },
        text = {
            Column {
                Text("With one, GitHub answers 5000 questions an hour. Make it in GitHub's settings under Developer settings, and give it no rights at all: the store only reads what is public.", Modifier.padding(bottom = 12.dp))
                Entry(text, { text = it }, "Token", secret = true, action = ImeAction.Done)
            }
        },
        confirmButton = { TextButton({ onDismiss(); Store.setToken(text) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton({ onDismiss(); if (has) Store.setToken("") }) { Text(if (has) "Remove" else "Cancel") } },
    )
}

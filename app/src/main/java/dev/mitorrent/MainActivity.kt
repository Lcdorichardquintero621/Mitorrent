package dev.mitorrent

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.Image
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File

// Colores sacados del logo
private val GreenLight = Color(0xFF1DC87A)
private val GreenMid = Color(0xFF038E64)
private val GreenDark = Color(0xFF005A3C)

@Composable
private fun MitorrentTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = GreenMid, onPrimary = Color.White,
        primaryContainer = Color(0xFFD5F5E6), onPrimaryContainer = GreenDark,
        secondary = GreenLight, tertiary = GreenDark,
        surface = Color.White, background = Color(0xFFF4F9F6),
        surfaceVariant = Color(0xFFE3F1EA)
    ),
    content = content
)

@Composable
private fun AppTitle() = Row(verticalAlignment = Alignment.CenterVertically) {
    Image(painterResource(R.drawable.logo_m), contentDescription = "Logo", modifier = Modifier.size(34.dp))
    Spacer(Modifier.width(8.dp))
    Text(buildAnnotatedString {
        withStyle(SpanStyle(color = Color.Black)) { append("M") }
        withStyle(SpanStyle(brush = Brush.horizontalGradient(listOf(GreenLight, GreenMid, GreenDark)))) { append("itorrent") }
    }, fontSize = 24.sp, fontWeight = FontWeight.Bold)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // Carpeta propia de la app: no requiere permisos de almacenamiento
        TorrentEngine.start(File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "MiTorrent"))
        startForegroundService(Intent(this, TorrentService::class.java))
        handleIntent(intent)
        setContent { MitorrentTheme { Screen() } }
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handleIntent(i) }

    private fun handleIntent(i: Intent?) {
        val d = i?.data ?: return
        if (d.scheme == "magnet") TorrentEngine.addMagnet(d.toString())
        else contentResolver.openInputStream(d)?.use { s ->
            val f = File(cacheDir, "in.torrent"); f.outputStream().use { s.copyTo(it) }
            TorrentEngine.addFile(f)
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen() {
        val items by TorrentEngine.items.collectAsStateWithLifecycle()
        val err by TorrentEngine.error.collectAsStateWithLifecycle()
        var showAdd by remember { mutableStateOf(false) }
        var menuOpen by remember { mutableStateOf(false) }
        val version = remember { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" }
        val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            uri?.let { u -> contentResolver.openInputStream(u)?.use { s ->
                val f = File(cacheDir, "pick.torrent"); f.outputStream().use { s.copyTo(it) }
                TorrentEngine.addFile(f) } }
        }
        LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notif.launch(Manifest.permission.POST_NOTIFICATIONS) }

        Scaffold(
            topBar = { TopAppBar(
                title = { AppTitle() },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(painterResource(R.drawable.ic_settings), contentDescription = "Ajustes", tint = GreenMid)
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Column {
                                Text("Mitorrent", fontWeight = FontWeight.Bold)
                                Text("Versión $version", style = MaterialTheme.typography.bodySmall)
                            } }, onClick = { menuOpen = false })
                        }
                    }
                }
            ) },
            floatingActionButton = { FloatingActionButton(onClick = { showAdd = true }, containerColor = GreenMid, contentColor = Color.White) { Text("+") } }
        ) { pad ->
            LazyColumn(Modifier.padding(pad).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items, key = { it.hash }) { t -> Row(t) }
            }
        }
        if (showAdd) {
            var text by remember { mutableStateOf("") }
            AlertDialog(onDismissRequest = { showAdd = false },
                title = { Text("Añadir torrent") },
                text = { Column {
                    OutlinedTextField(text, { text = it }, label = { Text("Enlace magnet") })
                    TextButton({ pick.launch("*/*"); showAdd = false }) { Text("Elegir archivo .torrent") }
                } },
                confirmButton = { TextButton({ if (text.startsWith("magnet:")) TorrentEngine.addMagnet(text); showAdd = false }) { Text("Añadir") } })
        }
        err?.let { AlertDialog(onDismissRequest = { TorrentEngine.clearError() },
            confirmButton = { TextButton({ TorrentEngine.clearError() }) { Text("OK") } }, text = { Text(it) }) }
    }

    @Composable
    private fun Row(t: TorrentItem) = Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(t.name.ifBlank { "Obteniendo metadatos…" }, maxLines = 1)
            LinearProgressIndicator(progress = { t.progress }, color = GreenMid, trackColor = Color(0xFFD5F5E6), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            Text("${(t.progress * 100).toInt()}% · ↓${t.down / 1024} KB/s ↑${t.up / 1024} KB/s · ${t.peers} peers · ${t.state}",
                style = MaterialTheme.typography.bodySmall)
            androidx.compose.foundation.layout.Row {
                TextButton({ if (t.paused) TorrentEngine.resume(t.hash) else TorrentEngine.pause(t.hash) }) { Text(if (t.paused) "Reanudar" else "Pausar") }
                TextButton({ TorrentEngine.remove(t.hash, false) }) { Text("Quitar") }
                TextButton({ TorrentEngine.remove(t.hash, true) }) { Text("Quitar + borrar") }
            }
        }
    }
}

package dev.mitorrent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private var access by mutableStateOf(false)
    private var saveFolder by mutableStateOf(File("/"))
    private var noShare by mutableStateOf(true)
    private val prefs by lazy { getSharedPreferences("mitorrent", MODE_PRIVATE) }

    private fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun publicDownloads() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    private fun appDownloads() = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Mitorrent")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        TorrentEngine.start(appDownloads(), cacheDir)
        noShare = prefs.getBoolean("no_share", true)      // por defecto: solo descargar
        TorrentEngine.applyNoShare(noShare)
        startForegroundService(Intent(this, TorrentService::class.java))
        handleIntent(intent)
        setContent { MitorrentTheme { Screen() } }
    }

    override fun onResume() {
        super.onResume()
        // Se revisa al volver de la pantalla de permisos
        access = hasAccess()
        applySaveDir()
    }

    /** Carpeta elegida por el usuario (si hay permiso), Descargas, o la carpeta privada de la app. */
    private fun applySaveDir() {
        val custom = prefs.getString("save_dir", null)
        val dir = when {
            !access -> appDownloads()
            custom != null -> File(custom)
            else -> publicDownloads()
        }
        dir.mkdirs()
        TorrentEngine.saveDir = dir
        saveFolder = dir
    }

    /** Convierte el resultado del selector de carpetas (SAF) en una ruta real. */
    private fun treeToPath(uri: Uri): String? = try {
        val id = DocumentsContract.getTreeDocumentId(uri)          // p.ej. "primary:Download/Pelis"
        val vol = id.substringBefore(':')
        val rel = id.substringAfter(':', "")
        val base = if (vol == "primary") Environment.getExternalStorageDirectory().path else "/storage/$vol"
        if (rel.isEmpty()) base else "$base/$rel"
    } catch (e: Exception) { null }

    private fun toggleNoShare() {
        noShare = !noShare
        prefs.edit().putBoolean("no_share", noShare).apply()
        TorrentEngine.applyNoShare(noShare)
    }

    private fun openLink(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Exception) { Toast.makeText(this, "No hay app para abrir este enlace", Toast.LENGTH_SHORT).show() }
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
        var tab by remember { mutableIntStateOf(0) }
        var askedAccess by remember { mutableStateOf(false) }
        var confirmDelete by remember { mutableStateOf<TorrentItem?>(null) }
        var query by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val results = remember { mutableStateListOf<Lookup>() }
        val scope = rememberCoroutineScope()
        val doSearch: () -> Unit = {
            val q = query.trim()
            if (q.isNotEmpty() && !busy) {
                busy = true
                scope.launch {
                    val r = withContext(Dispatchers.IO) { CodeResolver.resolve(q) }
                    results.add(0, r); busy = false; query = ""
                }
            }
        }
        val version = remember { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" }

        val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        val writePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { access = hasAccess() }
        val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val path = uri?.let { treeToPath(it) }
            if (uri != null && path == null) Toast.makeText(this, "No pude usar esa carpeta", Toast.LENGTH_SHORT).show()
            if (path != null) {
                prefs.edit().putString("save_dir", path).apply()
                askedAccess = false            // si falta el permiso, se vuelve a pedir
                applySaveDir()
                if (access && !File(path).canWrite())
                    Toast.makeText(this, "Esa carpeta no es escribible", Toast.LENGTH_LONG).show()
            }
        }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            uri?.let { u -> contentResolver.openInputStream(u)?.use { s ->
                val f = File(cacheDir, "pick.torrent"); f.outputStream().use { s.copyTo(it) }
                TorrentEngine.addFile(f) } }
        }
        LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notif.launch(Manifest.permission.POST_NOTIFICATIONS) }

        val active = items.filter { !it.completed }   // incluye las pausadas
        val done = items.filter { it.completed }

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
                            DropdownMenuItem(text = { Column {
                                Text("Carpeta de descarga")
                                Text(saveFolder.path, style = MaterialTheme.typography.bodySmall)
                            } }, onClick = { menuOpen = false; pickFolder.launch(null) })
                            DropdownMenuItem(text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("No compartir (solo descargar)")
                                        Text(if (noShare) "Activado: subida limitada a 1 B/s" else "Desactivado: subida sin límite",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = noShare, onCheckedChange = null)
                                }
                            }, onClick = { toggleNoShare() })
                            if (prefs.getString("save_dir", null) != null) {
                                DropdownMenuItem(text = { Text("Restablecer a Descargas") }, onClick = {
                                    menuOpen = false; prefs.edit().remove("save_dir").apply(); applySaveDir()
                                })
                            }
                        }
                    }
                }
            ) },
            floatingActionButton = { if (tab != 2) FloatingActionButton(onClick = { showAdd = true }, containerColor = GreenMid, contentColor = Color.White) { Text("+") } }
        ) { pad ->
            Column(Modifier.padding(pad)) {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Descargas (${active.size})", maxLines = 1) })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Completados (${done.size})", maxLines = 1) })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Buscar", maxLines = 1) })
                }
                val list = if (tab == 0) active else done
                if (tab == 2) {
                    SearchTab(query, { query = it }, busy, results, doSearch)
                } else if (list.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(if (tab == 0) "No hay descargas en curso" else "Aún no hay descargas completadas")
                    }
                } else {
                    LazyColumn(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(list, key = { it.hash }) { t -> TorrentCard(t) { confirmDelete = t } }
                    }
                }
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
        if (!access && !askedAccess) {
            AlertDialog(onDismissRequest = { askedAccess = true },
                title = { Text("Guardar en Descargas") },
                text = { Text("Para guardar en la carpeta Descargas de Android, Mitorrent necesita acceso a los archivos. Si no lo das, se guardará en la carpeta privada de la app.") },
                confirmButton = { TextButton({
                    askedAccess = true
                    if (Build.VERSION.SDK_INT >= 30)
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                    else writePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }) { Text("Dar acceso") } },
                dismissButton = { TextButton({ askedAccess = true }) { Text("Ahora no") } })
        }
        confirmDelete?.let { t ->
            AlertDialog(onDismissRequest = { confirmDelete = null },
                title = { Text("Quitar y borrar") },
                text = { Text("Se borrarán los archivos descargados de «${t.name.ifBlank { "este torrent" }}». No se puede deshacer.") },
                confirmButton = { TextButton({ TorrentEngine.remove(t.hash, true); confirmDelete = null }) { Text("Borrar") } },
                dismissButton = { TextButton({ confirmDelete = null }) { Text("Cancelar") } })
        }
        err?.let { AlertDialog(onDismissRequest = { TorrentEngine.clearError() },
            confirmButton = { TextButton({ TorrentEngine.clearError() }) { Text("OK") } }, text = { Text(it) }) }
    }

    @Composable
    private fun SearchTab(query: String, onQuery: (String) -> Unit, busy: Boolean,
                          results: List<Lookup>, onSearch: () -> Unit) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            OutlinedTextField(
                value = query, onValueChange = onQuery, singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Código o dirección web") },
                placeholder = { Text("Ej. 3451222 o https://...") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                trailingIcon = { TextButton(onClick = onSearch, enabled = !busy) { Text(if (busy) "…" else "Buscar") } }
            )
            if (busy) LinearProgressIndicator(color = GreenMid, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Text("Los códigos numéricos se consultan en el acortador de AFTVnews (el de Downloader). " +
                "Aquí solo se muestra el enlace: no se descarga ni se instala nada.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
            if (results.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Aún no has buscado nada") }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(results) { r -> ResultCard(r) }
                }
            }
        }
    }

    @Composable
    private fun ResultCard(r: Lookup) = Card(Modifier.fillMaxWidth()) {
        when (r) {
            is Lookup.Ok -> Column(Modifier.clickable { openLink(r.url) }.padding(12.dp)) {
                Text(if (r.isCode) "Código ${r.input}" else "Dirección web", style = MaterialTheme.typography.labelMedium)
                Text(r.url, color = GreenMid, textDecoration = TextDecoration.Underline)
                Text("Toca para abrir en el navegador", style = MaterialTheme.typography.bodySmall)
            }
            is Lookup.Fail -> Column(Modifier.padding(12.dp)) {
                Text(r.input, style = MaterialTheme.typography.labelMedium)
                Text(r.reason, color = MaterialTheme.colorScheme.error)
                r.helpUrl?.let { u ->
                    Text("Ver la ficha del código en el navegador", color = GreenMid,
                        textDecoration = TextDecoration.Underline,
                        modifier = Modifier.clickable { openLink(u) }.padding(top = 6.dp))
                }
            }
        }
    }

    @Composable
    private fun TorrentCard(t: TorrentItem, onDelete: () -> Unit) = Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(t.name.ifBlank { "Obteniendo metadatos…" }, maxLines = 1)
            LinearProgressIndicator(progress = { t.progress }, color = GreenMid, trackColor = Color(0xFFD5F5E6),
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            val status = when {
                t.paused -> "Pausado"
                t.completed -> if (noShare) "Completado · subida limitada (1 B/s)" else "Completado · compartiendo"
                else -> t.state
            }
            Text("${(t.progress * 100).toInt()}% · ↓${t.down / 1024} KB/s ↑${t.up / 1024} KB/s · ${t.peers} peers · $status",
                style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton({ if (t.paused) TorrentEngine.resume(t.hash) else TorrentEngine.pause(t.hash) }) {
                    Text(if (t.paused) "Reanudar" else "Pausar")
                }
                TextButton({ TorrentEngine.remove(t.hash, false) }) { Text("Quitar") }
                TextButton(onDelete) { Text("Quitar + borrar") }
            }
        }
    }
}

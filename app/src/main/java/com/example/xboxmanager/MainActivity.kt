package com.example.xboxmanager

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.io.CopyStreamAdapter
import java.io.File
import kotlin.concurrent.thread

data class Dlc(val name: String, val url: String, val sha256: String)

data class CatalogItem(
    val name: String,
    val desc: String,
    val type: String,
    val url: String,
    val sha256: String,
    val status: String = "available",
    val dlc: List<Dlc> = emptyList()
)

val HELP_EN = """
SETUP
1. On your console, start Aurora (or FSD) and turn on its FTP server.
2. Put your phone on the same Wi-Fi as the console.
3. Type the console IP, user and password, then tap Connect.

BUTTONS
Connect - logs in to the console and shows its drives (Hdd1, Usb0, Usb1...).

Upload file - sends files from your phone to the folder you are viewing.

Upload folder - sends a whole folder (for example DLC or a game folder), subfolders included.

Convert ISO - converts an ISO from your phone to the Games on Demand (GOD) format and sends it to the folder you are viewing. You need free space on the phone about the size of the ISO. Turn on "All files access" when Android asks.

Catalog - a list of direct download links. Tap Source and paste the link to a catalog.json file, or add entries yourself with + Add. Tap an entry to download it, convert it if it is an ISO, unzip it if it is a .zip, and send it to the folder you are viewing. Entries marked not available are greyed out. If an entry has DLC, you pick from a list of DLC names. The SHA-256 hash is optional; if it does not match, the file is refused. Refresh reloads the catalog from its source.

Names - in a folder full of title ID folders (such as Content/0000000000000000), reads each game's real name and shows it next to the ID. Names are saved on the phone.

New - creates a folder or a text file in the current folder.

Search - looks for names inside the current folder and everything below it. Tap a result to jump to it.

TIPS
- Browse to the destination folder first, then tap the action button.
- Keep the app open and the screen on during big transfers.
- After sending a game, run a rescan in Aurora.
- Only use this app with files you own.
""".trimIndent()

val HELP_PT = """
CONFIGURAÇÃO
1. No console, abra o Aurora (ou FSD) e ative o servidor FTP.
2. Deixe o celular no mesmo Wi-Fi do console.
3. Digite o IP do console, usuário e senha e toque em Connect.

BOTÕES
Connect - entra no console e mostra os discos (Hdd1, Usb0, Usb1...).

Upload file - envia arquivos do celular para a pasta que você está vendo.

Upload folder - envia uma pasta inteira (por exemplo DLC ou pasta de jogo), com as subpastas.

Convert ISO - converte uma ISO do celular para o formato Games on Demand (GOD) e envia para a pasta que você está vendo. Você precisa de espaço livre no celular, mais ou menos o tamanho da ISO. Ative "Acesso a todos os arquivos" quando o Android pedir.

Catalog - uma lista de links diretos. Toque em Source e cole o link de um arquivo catalog.json, ou adicione entradas com + Add. Toque em uma entrada para baixar, converter se for ISO, descompactar se for .zip e enviar para a pasta que você está vendo. Entradas marcadas como not available ficam apagadas. Se a entrada tiver DLC, você escolhe numa lista de nomes. O hash SHA-256 é opcional; se não bater, o arquivo é recusado. Refresh recarrega o catálogo da fonte.

Names - em uma pasta cheia de pastas com title ID (como Content/0000000000000000), lê o nome real de cada jogo e mostra ao lado do ID. Os nomes ficam salvos no celular.

New - cria uma pasta ou um arquivo de texto na pasta atual.

Search - procura nomes dentro da pasta atual e de tudo que está abaixo dela. Toque em um resultado para ir até ele.

DICAS
- Entre primeiro na pasta de destino e depois toque no botão da ação.
- Deixe o app aberto e a tela ligada em transferências grandes.
- Depois de enviar um jogo, faça um rescan no Aurora.
- Use este app somente com arquivos que você possui.
""".trimIndent()

val ABOUT_TEXT = """
Xbox Manager
Version 1.0

Open-source components:
- iso2god-rs by iliazeus (MIT License), used for ISO to GOD conversion
- Apache Commons Net (Apache License 2.0), used for FTP
- Android Jetpack / Compose (Apache License 2.0)
""".trimIndent()

class MainActivity : ComponentActivity() {
    private val ftp = FTPClient()
    private val types = listOf("ISO", "GOD", "XEX", "DLC", "Homebrew")
    private val ROOT = "/storage/emulated/0"
    private val hexId = Regex("[0-9A-Fa-f]{8}")
    private val prefs by lazy { getSharedPreferences("xm", MODE_PRIVATE) }

    private var ip by mutableStateOf("")
    private var user by mutableStateOf("")
    private var pass by mutableStateOf("")
    private var status by mutableStateOf("Not connected")
    private var path by mutableStateOf("/")
    private var busy by mutableStateOf(false)
    private var connected by mutableStateOf(false)
    private var entries by mutableStateOf(listOf<Pair<String, Boolean>>())
    private var names by mutableStateOf(mapOf<String, String>())

    private var pickMode by mutableStateOf("")
    private var localDir by mutableStateOf(File(ROOT))
    private var localEntries by mutableStateOf(listOf<File>())

    private var showNew by mutableStateOf(false)
    private var newName by mutableStateOf("")
    private var newContent by mutableStateOf("")

    private var showSearch by mutableStateOf(false)
    private var searchText by mutableStateOf("")
    private var searchResults by mutableStateOf(listOf<String>())
    private var searching by mutableStateOf(false)
    private var cancelSearch = false

    private var catalog by mutableStateOf(listOf<CatalogItem>())
    private var showCatalog by mutableStateOf(false)
    private var showAdd by mutableStateOf(false)
    private var showImport by mutableStateOf(false)
    private var query by mutableStateOf("")
    private var importUrl by mutableStateOf("")
    private var addName by mutableStateOf("")
    private var addDesc by mutableStateOf("")
    private var addUrl by mutableStateOf("")
    private var addSha by mutableStateOf("")
    private var addType by mutableStateOf("ISO")
    private var filterType by mutableStateOf("All")
    private var dlcItem by mutableStateOf<CatalogItem?>(null)

    private var showMenu by mutableStateOf(false)
    private var showHelp by mutableStateOf(false)
    private var showAbout by mutableStateOf(false)
    private var helpLang by mutableStateOf("en")

    private var doneBytes = 0L
    private var allBytes = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs.getString("catalog", null)?.let {
            try { catalog = parseCatalog(it) } catch (e: Exception) { }
        }
        prefs.getString("titles", null)?.let {
            try {
                val o = org.json.JSONObject(it)
                val m = mutableMapOf<String, String>()
                o.keys().forEach { k -> m[k] = o.getString(k) }
                names = m
            } catch (e: Exception) { }
        }
        importUrl = prefs.getString("catalogUrl", "") ?: ""
        if (importUrl.isNotBlank()) importCatalog(importUrl, silent = true)
        setContent { MaterialTheme { Screen() } }
    }

    private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1048576.0)
    private fun join(dir: String, name: String) = if (dir == "/") "/$name" else "$dir/$name"
    private fun workRoot(): File = getExternalFilesDir(null) ?: filesDir
    private fun fileNameFromUrl(url: String) =
        java.net.URLDecoder.decode(url.substringBefore('?').substringAfterLast('/'), "UTF-8")
            .ifBlank { "download.bin" }

    // ---------- storage ----------

    private fun parseCatalog(text: String): List<CatalogItem> {
        val arr = org.json.JSONArray(text)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val d = o.optJSONArray("dlc")
            val dlcs = if (d == null) emptyList() else (0 until d.length()).map { i ->
                val x = d.getJSONObject(i)
                Dlc(x.getString("name"), x.optString("url"), x.optString("sha256").lowercase())
            }
            CatalogItem(
                o.getString("name"),
                o.optString("description"),
                o.optString("type", "Homebrew"),
                o.optString("url"),
                o.optString("sha256").lowercase(),
                o.optString("status", "available").lowercase(),
                dlcs
            )
        }
    }

    private fun saveCatalog() {
        val arr = org.json.JSONArray()
        catalog.forEach { c ->
            val dl = org.json.JSONArray()
            c.dlc.forEach {
                dl.put(
                    org.json.JSONObject()
                        .put("name", it.name).put("url", it.url).put("sha256", it.sha256)
                )
            }
            arr.put(
                org.json.JSONObject()
                    .put("name", c.name).put("description", c.desc).put("type", c.type)
                    .put("url", c.url).put("sha256", c.sha256).put("status", c.status)
                    .put("dlc", dl)
            )
        }
        prefs.edit().putString("catalog", arr.toString()).apply()
    }

    private fun saveNames() {
        val o = org.json.JSONObject()
        names.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString("titles", o.toString()).apply()
    }

    private fun importCatalog(url: String, silent: Boolean = false) {
        thread {
            try {
                if (!silent) status = "Loading catalog..."
                val items = parseCatalog(java.net.URL(url.trim()).readText())
                catalog = catalog.filter { c -> items.none { it.name == c.name } } + items
                saveCatalog()
                prefs.edit().putString("catalogUrl", url.trim()).apply()
                if (!silent) status = "Catalog loaded: ${items.size} items"
            } catch (e: Exception) {
                if (!silent) status = "Catalog error: ${e.message}"
            }
        }
    }

    // ---------- FTP basics ----------

    private fun doConnect(): Boolean {
        try {
            if (ftp.isConnected) {
                try { ftp.disconnect() } catch (e: Exception) { }
            }
            ftp.connectTimeout = 5000
            ftp.connect(ip.trim(), 21)
            if (!ftp.login(user.trim(), pass)) {
                status = "Login failed"
                connected = false
                return false
            }
            ftp.enterLocalPassiveMode()
            ftp.setFileType(FTP.BINARY_FILE_TYPE)
            ftp.bufferSize = 262144
            connected = true
            return true
        } catch (e: Exception) {
            status = "Error: ${e.message}"
            connected = false
            return false
        }
    }

    private fun connect() {
        status = "Connecting..."
        thread { if (doConnect()) load("/") }
    }

    private fun load(newPath: String, keep: Boolean = false) {
        thread {
            try {
                if (!ftp.changeWorkingDirectory(newPath)) {
                    status = "Can't open $newPath"
                    return@thread
                }
                val files = ftp.listFiles()
                entries = files
                    .filter { it.name != "." && it.name != ".." }
                    .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                    .map { Pair(it.name, it.isDirectory) }
                path = newPath
                if (!keep) status = "Connected: $newPath"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            }
        }
    }

    private fun ls(dir: String): List<FTPFile> {
        if (!ftp.changeWorkingDirectory(dir)) return emptyList()
        return ftp.listFiles().filter { it.name != "." && it.name != ".." }
    }

    private fun upload(uris: List<Uri>) {
        if (uris.isEmpty() || busy) return
        busy = true
        val targetDir = path
        thread {
            try {
                ftp.changeWorkingDirectory(targetDir)
                uris.forEachIndexed { index, uri ->
                    var name = "file_$index"
                    var size = 0L
                    contentResolver.query(uri, null, null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val s = c.getColumnIndex(OpenableColumns.SIZE)
                            if (n >= 0) name = c.getString(n)
                            if (s >= 0) size = c.getLong(s)
                        }
                    }
                    ftp.copyStreamListener = object : CopyStreamAdapter() {
                        override fun bytesTransferred(total: Long, chunk: Int, streamSize: Long) {
                            status = "Sending ${index + 1}/${uris.size}: $name\n${mb(total)} / ${mb(size)}"
                        }
                    }
                    val input = contentResolver.openInputStream(uri)
                    if (input == null) {
                        status = "Can't open $name"
                        return@forEachIndexed
                    }
                    input.use {
                        if (!ftp.storeFile(name, it)) {
                            status = "Failed: $name (${ftp.replyString.trim()})"
                            return@thread
                        }
                    }
                }
                ftp.copyStreamListener = null
                status = "Upload finished"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                busy = false
            }
            load(targetDir, keep = true)
        }
    }

    private fun sendTree(dir: File, remote: String, label: String): Boolean {
        for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
            ftp.changeWorkingDirectory(remote)
            if (f.isDirectory) {
                ftp.makeDirectory(f.name)
                if (!sendTree(f, join(remote, f.name), label)) return false
            } else {
                val base = doneBytes
                ftp.copyStreamListener = object : CopyStreamAdapter() {
                    override fun bytesTransferred(total: Long, chunk: Int, streamSize: Long) {
                        status = "$label\n${f.name}\n${mb(base + total)} / ${mb(allBytes)}"
                    }
                }
                val ok = f.inputStream().use { ftp.storeFile(f.name, it) }
                if (!ok) {
                    status = "Failed: ${f.name} (${ftp.replyString.trim()})"
                    return false
                }
                doneBytes = base + f.length()
            }
        }
        return true
    }

    private fun sendToConsole(dir: File, target: String, label: String): Boolean {
        status = "Reconnecting to console..."
        if (!doConnect()) return false
        if (!ftp.changeWorkingDirectory(target)) {
            status = "Can't open $target on the console"
            return false
        }
        allBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        doneBytes = 0L
        val ok = sendTree(dir, target, label)
        ftp.copyStreamListener = null
        return ok
    }

    // ---------- upload a whole folder ----------

    private fun sendFolder(dir: File) {
        if (busy) return
        busy = true
        val target = path
        thread {
            try {
                status = "Reconnecting to console..."
                if (!doConnect()) return@thread
                if (!ftp.changeWorkingDirectory(target)) {
                    status = "Can't open $target on the console"
                    return@thread
                }
                ftp.makeDirectory(dir.name)
                allBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                doneBytes = 0L
                val ok = sendTree(dir, join(target, dir.name), "Sending folder ${dir.name}")
                ftp.copyStreamListener = null
                if (ok) status = "Done! Folder ${dir.name} sent to $target"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                busy = false
            }
            load(target, keep = true)
        }
    }

    // ---------- title names ----------

    private fun decodeName(b: ByteArray, off: Int, len: Int): String {
        val utf16 = b[off].toInt() == 0 && b[off + 1].toInt() != 0
        val s = if (utf16) String(b, off, len, Charsets.UTF_16BE) else String(b, off, len, Charsets.UTF_8)
        return s.substringBefore('\u0000').trim()
    }

    private fun readHeaderName(dir: String, file: String): String? {
        var result: String? = null
        try {
            if (!ftp.changeWorkingDirectory(dir)) return null
            val s = ftp.retrieveFileStream(file) ?: return null
            val buf = ByteArray(0x1711)
            var got = 0
            while (got < buf.size) {
                val n = s.read(buf, got, buf.size - got)
                if (n < 0) break
                got += n
            }
            s.close()
            if (got >= buf.size) {
                val magic = String(buf, 0, 4, Charsets.ISO_8859_1)
                if (magic == "LIVE" || magic == "PIRS" || magic == "CON ") {
                    val t = decodeName(buf, 0x1691, 0x80)
                    result = if (t.isNotBlank()) t else decodeName(buf, 0x411, 0x80)
                }
            }
        } catch (e: Exception) { }
        doConnect()
        return result
    }

    private fun readTitleName(titleDir: String): String? {
        val top = ls(titleDir)
        val candidates = mutableListOf<Pair<String, String>>()
        top.firstOrNull { !it.isDirectory }?.let { candidates.add(titleDir to it.name) }
        for (sub in top.filter { it.isDirectory }.take(4)) {
            val d = join(titleDir, sub.name)
            val f = ls(d).firstOrNull { !it.isDirectory }
            if (f != null) candidates.add(d to f.name)
        }
        for ((dir, file) in candidates) {
            val n = readHeaderName(dir, file)
            if (!n.isNullOrBlank()) return n
        }
        return null
    }

    private fun resolveNames() {
        if (busy) return
        val here = path
        val todo = entries
            .filter { it.second && hexId.matches(it.first) && !names.containsKey(it.first.uppercase()) }
            .map { it.first }
        if (todo.isEmpty()) {
            status = "No unnamed title-ID folders here"
            return
        }
        busy = true
        thread {
            try {
                var found = 0
                todo.forEachIndexed { i, folder ->
                    status = "Reading names ${i + 1}/${todo.size}..."
                    val n = try { readTitleName(join(here, folder)) } catch (e: Exception) { null }
                    if (!n.isNullOrBlank()) {
                        names = names + (folder.uppercase() to n)
                        found++
                    }
                }
                saveNames()
                status = "Names found: $found of ${todo.size}"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                busy = false
            }
            load(here, keep = true)
        }
    }

    // ---------- create folder / file ----------

    private fun createFolder(name: String) {
        if (busy || name.isBlank()) return
        busy = true
        val t = path
        thread {
            try {
                ftp.changeWorkingDirectory(t)
                status = if (ftp.makeDirectory(name.trim())) "Folder created: ${name.trim()}"
                else "Failed: ${ftp.replyString.trim()}"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                busy = false
            }
            load(t, keep = true)
        }
    }

    private fun createFile(name: String, content: String) {
        if (busy || name.isBlank()) return
        busy = true
        val t = path
        thread {
            try {
                ftp.changeWorkingDirectory(t)
                val ok = ftp.storeFile(name.trim(), content.byteInputStream())
                status = if (ok) "File created: ${name.trim()}" else "Failed: ${ftp.replyString.trim()}"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                busy = false
            }
            load(t, keep = true)
        }
    }

    // ---------- search ----------

    private fun searchFiles(term: String) {
        if (busy || term.isBlank()) return
        busy = true
        searching = true
        cancelSearch = false
        searchResults = emptyList()
        val root = path
        thread {
            val found = mutableListOf<String>()
            fun walk(dir: String, depth: Int) {
                if (cancelSearch || found.size >= 200 || depth > 6) return
                val list = ls(dir)
                status = "Searching... ${found.size} found\n$dir"
                val subs = mutableListOf<String>()
                for (f in list) {
                    val p = join(dir, f.name)
                    val titleMatch = f.isDirectory &&
                        (names[f.name.uppercase()]?.contains(term, true) == true)
                    if (f.name.contains(term, true) || titleMatch) {
                        found.add(if (f.isDirectory) "$p/" else p)
                    }
                    if (f.isDirectory) subs.add(p)
                }
                searchResults = found.toList()
                for (s in subs) walk(s, depth + 1)
            }
            try {
                walk(root, 0)
                status = if (cancelSearch) "Search stopped: ${found.size} found"
                else "Search done: ${found.size} found"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                searching = false
                busy = false
            }
        }
    }

    private fun openResult(p: String) {
        val dir = if (p.endsWith("/")) p.trimEnd('/') else p.substringBeforeLast('/').ifEmpty { "/" }
        load(dir)
    }

    // ---------- ISO conversion ----------

    private fun hasAllFilesAccess() =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    private fun startPicking(mode: String) {
        if (!hasAllFilesAccess()) {
            status = "Turn on 'All files access' for this app, then come back and try again"
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        pickMode = mode
        openLocal(File(ROOT))
    }

    private fun openLocal(dir: File) {
        localDir = dir
        localEntries = dir.listFiles().orEmpty()
            .filter {
                it.isDirectory || (pickMode == "iso" && it.name.lowercase().endsWith(".iso"))
            }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }

    private fun convertIso(iso: File, outDir: File): Boolean {
        val exe = File(applicationInfo.nativeLibraryDir, "libiso2god.so")
        status = "Converting ${iso.name}..."
        val pb = ProcessBuilder(exe.absolutePath, iso.absolutePath, outDir.absolutePath)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val sb = StringBuilder()
        var lastLine = ""
        val reader = proc.inputStream.bufferedReader()
        while (true) {
            val c = reader.read()
            if (c < 0) break
            if (c == '\n'.code || c == '\r'.code) {
                val line = sb.toString().trim()
                if (line.isNotEmpty()) {
                    lastLine = line
                    status = "Converting ${iso.name}\n$line"
                }
                sb.setLength(0)
            } else {
                sb.append(c.toChar())
            }
        }
        val code = proc.waitFor()
        if (code != 0) {
            status = "Conversion failed (code $code)\n$lastLine"
            return false
        }
        return true
    }

    private fun convertAndSend(iso: File) {
        if (busy) return
        busy = true
        val target = path
        thread {
            val outDir = File(workRoot(), "god_tmp")
            try {
                outDir.deleteRecursively()
                outDir.mkdirs()
                if (!convertIso(iso, outDir)) return@thread
                if (!sendToConsole(outDir, target, "Sending ${iso.name}")) return@thread
                status = "Done! ${iso.name} sent to $target"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                outDir.deleteRecursively()
                busy = false
            }
            load(target, keep = true)
        }
    }

        // ---------- catalog download ----------

    private fun downloadFile(url: String, dest: File, sha256: String): Boolean {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 30000
        if (conn.responseCode !in 200..299) {
            status = "Link error: HTTP ${conn.responseCode}"
            return false
        }
        val total = conn.contentLengthLong
        val md = java.security.MessageDigest.getInstance("SHA-256")
        var got = 0L
        conn.inputStream.use { input ->
            dest.outputStream().use { out ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    md.update(buf, 0, n)
                    got += n
                    status = "Downloading ${dest.name}\n${mb(got)} / ${if (total > 0) mb(total) else "?"}"
                }
            }
        }
        val hash = md.digest().joinToString("") { "%02x".format(it) }
        if (sha256.isNotBlank() && hash != sha256.lowercase()) {
            status = "Hash mismatch, file refused"
            return false
        }
        return true
    }

    private fun unzip(zip: File, outDir: File) {
        val base = outDir.canonicalPath + File.separator
        java.util.zip.ZipInputStream(zip.inputStream()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val f = File(outDir, e.name)
                if (!f.canonicalPath.startsWith(base)) continue
                if (e.isDirectory) {
                    f.mkdirs()
                } else {
                    f.parentFile?.mkdirs()
                    f.outputStream().use { zin.copyTo(it) }
                }
            }
        }
    }

    private fun fetchItem(item: CatalogItem) {
        if (busy) return
        busy = true
        val target = path
        thread {
            val work = File(workRoot(), "dl_tmp")
            try {
                work.deleteRecursively()
                work.mkdirs()
                val file = File(work, fileNameFromUrl(item.url))
                if (!downloadFile(item.url, file, item.sha256)) return@thread
                val send = File(work, "send")
                send.mkdirs()
                if (item.type == "ISO") {
                    if (!convertIso(file, send)) return@thread
                    file.delete()
                } else if (file.name.lowercase().endsWith(".zip")) {
                    status = "Unzipping ${file.name}..."
                    unzip(file, send)
                    file.delete()
                } else {
                    file.renameTo(File(send, file.name))
                }
                if (!sendToConsole(send, target, "Sending ${item.name}")) return@thread
                status = "Done! ${item.name} sent to $target"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                work.deleteRecursively()
                busy = false
            }
            load(target, keep = true)
        }
    }

    // ---------- UI ----------

    @Composable
    fun Btn(text: String, enabled: Boolean = true, onClick: () -> Unit) {
        Button(
            enabled = enabled,
            onClick = onClick,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
        ) { Text(text) }
    }

    @Composable
    fun Screen() {
        val picker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments()
        ) { uris -> upload(uris) }

        Column(Modifier.systemBarsPadding().padding(16.dp)) {
            if (pickMode != "") {
                Text(
                    if (pickMode == "iso") "Choose an ISO" else "Choose a folder to upload",
                    style = MaterialTheme.typography.titleMedium
                )
                Text("Destination on console: $path")
                Text(localDir.absolutePath, Modifier.padding(vertical = 4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { pickMode = "" }) { Text("Cancel") }
                    if (localDir.absolutePath != ROOT) {
                        TextButton(onClick = { localDir.parentFile?.let { openLocal(it) } }) {
                            Text("⬆ Up")
                        }
                    }
                    if (pickMode == "folder" && localDir.absolutePath != ROOT) {
                        Btn("Send this folder") {
                            val d = localDir
                            pickMode = ""
                            sendFolder(d)
                        }
                    }
                }
                LazyColumn {
                    items(localEntries) { f ->
                        Text(
                            (if (f.isDirectory) "📁 " else "💿 ") + f.name,
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (f.isDirectory) {
                                        openLocal(f)
                                    } else {
                                        pickMode = ""
                                        convertAndSend(f)
                                    }
                                }
                                .padding(vertical = 10.dp)
                        )
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Xbox Manager", style = MaterialTheme.typography.titleLarge)
                    Box {
                        TextButton(onClick = { showMenu = true }) {
                            Text("☰", style = MaterialTheme.typography.titleLarge)
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Help") },
                                onClick = { showMenu = false; showHelp = true }
                            )
                            DropdownMenuItem(
                                text = { Text("About & licenses") },
                                onClick = { showMenu = false; showAbout = true }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    ip, { ip = it },
                    label = { Text("Console IP") },
                    placeholder = { Text("Paste your console IP here") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        user, { user = it },
                        label = { Text("User") },
                        placeholder = { Text("Your FTP user") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        pass, { pass = it },
                        label = { Text("Password") },
                        placeholder = { Text("Your FTP password") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Btn("Connect", !busy) { connect() }
                    Btn("Upload file", !busy && connected) { picker.launch(arrayOf("*/*")) }
                    Btn("Upload folder", !busy && connected) { startPicking("folder") }
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Btn("Convert ISO", !busy && connected) { startPicking("iso") }
                    Btn("Catalog", !busy && connected) { showCatalog = true }
                    Btn("Names", !busy && connected) { resolveNames() }
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Btn("New", !busy && connected) { showNew = true }
                    Btn("Search", !busy && connected) { showSearch = true }
                }
                Text(status, Modifier.padding(vertical = 8.dp))
                if (path != "/") {
                    TextButton(enabled = !busy, onClick = {
                        load(path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" })
                    }) { Text("⬆ Up   ($path)") }
                }
                LazyColumn {
                    items(entries) { (name, isDir) ->
                        val title = if (isDir) names[name.uppercase()] else null
                        Text(
                            (if (isDir) "📁 " else "📄 ") + name + (if (title != null) "  —  $title" else ""),
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = isDir && !busy) { load(join(path, name)) }
                                .padding(vertical = 10.dp)
                        )
                    }
                }
            }
        }

        if (showHelp) {
            AlertDialog(
                onDismissRequest = { showHelp = false },
                title = { Text(if (helpLang == "pt") "Ajuda" else "Help") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(if (helpLang == "pt") HELP_PT else HELP_EN)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showHelp = false }) {
                        Text(if (helpLang == "pt") "Fechar" else "Close")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { helpLang = if (helpLang == "pt") "en" else "pt" }) {
                        Text(if (helpLang == "pt") "English" else "Português")
                    }
                }
            )
        }

        if (showAbout) {
            AlertDialog(
                onDismissRequest = { showAbout = false },
                title = { Text("About") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) { Text(ABOUT_TEXT) }
                },
                confirmButton = { TextButton(onClick = { showAbout = false }) { Text("Close") } }
            )
        }

        if (showNew) {
            AlertDialog(
                onDismissRequest = { showNew = false },
                title = { Text("Create in $path") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        OutlinedTextField(newName, { newName = it }, label = { Text("Name") })
                        OutlinedTextField(
                            newContent, { newContent = it },
                            label = { Text("File text (optional)") }
                        )
                        Row {
                            TextButton(onClick = {
                                showNew = false
                                createFolder(newName)
                                newName = ""; newContent = ""
                            }) { Text("Create folder") }
                            TextButton(onClick = {
                                showNew = false
                                createFile(newName, newContent)
                                newName = ""; newContent = ""
                            }) { Text("Create file") }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showNew = false }) { Text("Close") } }
            )
        }

        if (showSearch) {
            AlertDialog(
                onDismissRequest = { cancelSearch = true; showSearch = false },
                title = { Text("Search in $path") },
                text = {
                    Column {
                        OutlinedTextField(searchText, { searchText = it }, label = { Text("Name contains") })
                        Row {
                            TextButton(enabled = !busy, onClick = { searchFiles(searchText) }) { Text("Search") }
                            TextButton(enabled = searching, onClick = { cancelSearch = true }) { Text("Stop") }
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.heightIn(max = 300.dp)) {
                            items(searchResults) { p ->
                                Text(
                                    (if (p.endsWith("/")) "📁 " else "📄 ") + p,
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !searching) {
                                            showSearch = false
                                            openResult(p)
                                        }
                                        .padding(vertical = 8.dp)
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { cancelSearch = true; showSearch = false }) { Text("Close") }
                }
            )
        }

        if (showCatalog) {
            AlertDialog(
                onDismissRequest = { showCatalog = false },
                title = { Text("Catalog") },
                text = {
                    Column {
                        Text("Sends to: $path", style = MaterialTheme.typography.bodySmall)
                        Row {
                            TextButton(onClick = { showAdd = true }) { Text("+ Add") }
                            TextButton(onClick = { showImport = true }) { Text("Source") }
                            TextButton(onClick = {
                                if (importUrl.isNotBlank()) importCatalog(importUrl)
                            }) { Text("Refresh") }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            listOf("All", "ISO", "GOD", "XEX", "DLC", "Homebrew").forEach { t ->
                                TextButton(onClick = { filterType = t }) {
                                    Text(if (filterType == t) "[$t]" else t)
                                }
                            }
                        }
                        OutlinedTextField(query, { query = it }, label = { Text("Search") })
                        LazyColumn(Modifier.heightIn(max = 300.dp)) {
                            items(catalog.filter {
                                (filterType == "All" || it.type.equals(filterType, true)) &&
                                    it.name.contains(query, true)
                            }) { item ->
                                val ok = item.status == "available"
                                val c = if (ok) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.outline
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = ok) {
                                            showCatalog = false
                                            if (item.dlc.isNotEmpty()) dlcItem = item else fetchItem(item)
                                        }
                                        .padding(vertical = 8.dp)
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${item.name}  [${item.type}]", color = c)
                                        if (item.desc.isNotBlank()) {
                                            Text(item.desc, style = MaterialTheme.typography.bodySmall, color = c)
                                        }
                                        Text(
                                            (if (ok) "Available" else "Not available") + "  •  " +
                                                (if (item.dlc.isEmpty()) "DLC: none"
                                                else "DLC available (${item.dlc.size})"),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = c
                                        )
                                    }
                                    TextButton(onClick = {
                                        catalog = catalog.filter { it !== item }
                                        saveCatalog()
                                    }) { Text("✕") }
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showCatalog = false }) { Text("Close") } }
            )
        }

        dlcItem?.let { item ->
            AlertDialog(
                onDismissRequest = { dlcItem = null },
                title = { Text(item.name) },
                text = {
                    Column {
                        if (item.url.isNotBlank()) {
                            TextButton(onClick = { dlcItem = null; fetchItem(item) }) { Text("Send game") }
                        }
                        Text("DLC", style = MaterialTheme.typography.titleSmall)
                        item.dlc.forEach { d ->
                            TextButton(
                                enabled = d.url.isNotBlank(),
                                onClick = {
                                    dlcItem = null
                                    fetchItem(CatalogItem(d.name, "", "DLC", d.url, d.sha256))
                                }
                            ) { Text(d.name) }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { dlcItem = null }) { Text("Close") } }
            )
        }

        if (showAdd) {
            AlertDialog(
                onDismissRequest = { showAdd = false },
                title = { Text("Add entry") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        OutlinedTextField(addName, { addName = it }, label = { Text("Name") })
                        OutlinedTextField(addDesc, { addDesc = it }, label = { Text("Description") })
                        OutlinedTextField(addUrl, { addUrl = it }, label = { Text("Direct link (https)") })
                        OutlinedTextField(addSha, { addSha = it }, label = { Text("SHA-256 (optional)") })
                        Row {
                            types.take(3).forEach { t ->
                                TextButton(onClick = { addType = t }) {
                                    Text(if (addType == t) "[$t]" else t)
                                }
                            }
                        }
                        Row {
                                                        types.drop(3).forEach { t ->
                                TextButton(onClick = { addType = t }) {
                                    Text(if (addType == t) "[$t]" else t)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (addName.isNotBlank() && addUrl.isNotBlank()) {
                            catalog = catalog + CatalogItem(
                                addName.trim(), addDesc.trim(), addType,
                                addUrl.trim(), addSha.trim().lowercase()
                            )
                            saveCatalog()
                            addName = ""; addDesc = ""; addUrl = ""; addSha = ""
                            showAdd = false
                        }
                    }) { Text("Save") }
                },
                dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Cancel") } }
            )
        }

        if (showImport) {
            AlertDialog(
                onDismissRequest = { showImport = false },
                title = { Text("Catalog source") },
                text = {
                    OutlinedTextField(importUrl, { importUrl = it }, label = { Text("Link to catalog.json") })
                },
                confirmButton = {
                    TextButton(onClick = {
                        showImport = false
                        importCatalog(importUrl)
                    }) { Text("Import") }
                },
                dismissButton = { TextButton(onClick = { showImport = false }) { Text("Cancel") } }
            )
        }
    }
}

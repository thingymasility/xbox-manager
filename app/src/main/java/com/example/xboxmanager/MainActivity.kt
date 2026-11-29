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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.io.CopyStreamAdapter
import java.io.File
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private val ftp = FTPClient()

    private var ip by mutableStateOf("192.168.1.110")
    private var user by mutableStateOf("xbox")
    private var pass by mutableStateOf("xbox")
    private var status by mutableStateOf("Not connected")
    private var path by mutableStateOf("/")
    private var busy by mutableStateOf(false)
    private var connected by mutableStateOf(false)
    private var entries by mutableStateOf(listOf<Pair<String, Boolean>>())
    private var pickingIso by mutableStateOf(false)
    private var localDir by mutableStateOf(File("/storage/emulated/0"))
    private var localEntries by mutableStateOf(listOf<File>())

    private var doneBytes = 0L
    private var allBytes = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { MaterialTheme { Screen() } }
    }

    private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1048576.0)

    private fun join(dir: String, name: String) = if (dir == "/") "/$name" else "$dir/$name"

    private fun doConnect(): Boolean {
        try {
            if (ftp.isConnected) {
                try { ftp.disconnect() } catch (e: Exception) { }
            }
            ftp.connectTimeout = 5000
            ftp.connect(ip, 21)
            if (!ftp.login(user, pass)) {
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

    private fun load(newPath: String) {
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
                status = "Connected: $newPath"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            }
        }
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
            load(targetDir)
        }
    }

    // ---------- ISO conversion ----------

    private fun hasAllFilesAccess() =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    private fun startPicking() {
        if (!hasAllFilesAccess()) {
            status = "Turn on 'All files access' for this app, then come back and tap Convert ISO again"
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        openLocal(File("/storage/emulated/0"))
        pickingIso = true
    }

    private fun openLocal(dir: File) {
        localDir = dir
        localEntries = dir.listFiles().orEmpty()
            .filter { it.isDirectory || it.name.lowercase().endsWith(".iso") }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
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

    private fun convertAndSend(iso: File) {
        if (busy) return
        busy = true
        val target = path
        thread {
            val outDir = File(getExternalFilesDir(null) ?: filesDir, "god_tmp")
            try {
                outDir.deleteRecursively()
                outDir.mkdirs()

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
                    return@thread
                }

                status = "Reconnecting to console..."
                if (!doConnect()) return@thread
                if (!ftp.changeWorkingDirectory(target)) {
                    status = "Can't open $target on the console"
                    return@thread
                }

                allBytes = outDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                doneBytes = 0L
                val ok = sendTree(outDir, target, "Sending ${iso.name}")
                ftp.copyStreamListener = null
                if (!ok) return@thread

                outDir.deleteRecursively()
                status = "Done! ${iso.name} sent to $target"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                busy = false
            }
            load(target)
        }
    }

    // ---------- UI ----------

    @Composable
    fun Screen() {
        val picker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments()
        ) { uris -> upload(uris) }

        Column(Modifier.systemBarsPadding().padding(16.dp)) {
            if (pickingIso) {
                Text("Choose an ISO", style = MaterialTheme.typography.titleMedium)
                Text("It will be sent to console folder: $path")
                Text(localDir.absolutePath, Modifier.padding(vertical = 4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { pickingIso = false }) { Text("Cancel") }
                    if (localDir.absolutePath != "/storage/emulated/0") {
                        TextButton(onClick = { localDir.parentFile?.let { openLocal(it) } }) {
                            Text("⬆ Up")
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
                                        pickingIso = false
                                        convertAndSend(f)
                                    }
                                }
                                .padding(vertical = 10.dp)
                        )
                    }
                }
            } else {
                OutlinedTextField(ip, { ip = it }, label = { Text("Console IP") }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(user, { user = it }, label = { Text("User") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = { connect() }) { Text("Connect") }
                    Button(enabled = !busy && connected, onClick = { picker.launch(arrayOf("*/*")) }) {
                        Text("Upload here")
                    }
                    Button(enabled = !busy && connected, onClick = { startPicking() }) {
                        Text("Convert ISO")
                    }
                }
                Text(status, Modifier.padding(vertical = 8.dp))
                if (path != "/") {
                    TextButton(enabled = !busy, onClick = {
                        load(path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" })
                    }) { Text("⬆ Up   ($path)") }
                }
                LazyColumn {
                    items(entries) { (name, isDir) ->
                        Text(
                            (if (isDir) "📁 " else "📄 ") + name,
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = isDir && !busy) { load(join(path, name)) }
                                .padding(vertical = 10.dp)
                        )
                    }
                }
            }
        }
    }
}

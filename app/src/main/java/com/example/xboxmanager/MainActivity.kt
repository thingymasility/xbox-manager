package com.example.xboxmanager

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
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
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private val ftp = FTPClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Screen() } }
    }

    private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1048576.0)

    @Composable
    fun Screen() {
        var ip by remember { mutableStateOf("192.168.1.110") }
        var user by remember { mutableStateOf("xbox") }
        var pass by remember { mutableStateOf("xbox") }
        var status by remember { mutableStateOf("Not connected") }
        var path by remember { mutableStateOf("/") }
        var busy by remember { mutableStateOf(false) }
        var entries by remember { mutableStateOf(listOf<Pair<String, Boolean>>()) }

        fun load(newPath: String) {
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

        fun connect() {
            status = "Connecting..."
            thread {
                try {
                    if (ftp.isConnected) ftp.disconnect()
                    ftp.connectTimeout = 5000
                    ftp.connect(ip, 21)
                    if (!ftp.login(user, pass)) {
                        status = "Login failed"
                        return@thread
                    }
                    ftp.enterLocalPassiveMode()
                    ftp.setFileType(FTP.BINARY_FILE_TYPE)
                    ftp.bufferSize = 262144
                    load("/")
                } catch (e: Exception) {
                    status = "Error: ${e.message}"
                }
            }
        }

        fun upload(uris: List<Uri>) {
            if (uris.isEmpty() || busy) return
            busy = true
            val targetDir = path
            thread {
                try {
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
                        ftp.changeWorkingDirectory(targetDir)
val remote = name else "$targetDir/$name"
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
                            if (!ftp.storeFile(remote, it)) {
                                status = "Failed: $name (${ftp.replyString.trim()})"
                                busy = false
                                return@thread
                            }
                        }
                    }
                    ftp.copyStreamListener = null
                    status = "Upload finished"
                } catch (e: Exception) {
                    status = "Error: ${e.message}"
                }
                busy = false
                load(targetDir)
            }
        }

        val picker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments()
        ) { uris -> upload(uris) }

        Column(Modifier.systemBarsPadding().padding(16.dp)) {
            OutlinedTextField(ip, { ip = it }, label = { Text("Console IP") }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(user, { user = it }, label = { Text("User") }, modifier = Modifier.weight(1f))
                OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = { connect() }) { Text("Connect") }
                Button(enabled = !busy && ftp.isConnected, onClick = { picker.launch(arrayOf("*/*")) }) {
                    Text("Upload here")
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
                            .clickable(enabled = isDir && !busy) {
                                load(if (path == "/") "/$name" else "$path/$name")
                            }
                            .padding(vertical = 10.dp)
                    )
                }
            }
        }
    }
}

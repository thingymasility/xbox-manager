package com.example.xboxmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private val ftp = FTPClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Screen() } }
    }

    @Composable
    fun Screen() {
        var ip by remember { mutableStateOf("192.168.1.110") }
        var user by remember { mutableStateOf("xbox") }
        var pass by remember { mutableStateOf("xbox") }
        var status by remember { mutableStateOf("Not connected") }
        var path by remember { mutableStateOf("/") }
        var entries by remember { mutableStateOf(listOf<Pair<String, Boolean>>()) }

        fun load(newPath: String) {
            thread {
                try {
                    val files = ftp.listFiles(newPath)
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
                    load("/")
                } catch (e: Exception) {
                    status = "Error: ${e.message}"
                }
            }
        }

        Column(Modifier.systemBarsPadding().padding(16.dp)) {
            OutlinedTextField(ip, { ip = it }, label = { Text("Console IP") }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(user, { user = it }, label = { Text("User") }, modifier = Modifier.weight(1f))
                OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { connect() }) { Text("Connect") }
            Text(status, Modifier.padding(vertical = 8.dp))
            if (path != "/") {
                TextButton(onClick = {
                    load(path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" })
                }) { Text("⬆ Up") }
            }
            LazyColumn {
                items(entries) { (name, isDir) ->
                    Text(
                        (if (isDir) "📁 " else "📄 ") + name,
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = isDir) {
                                load(if (path == "/") "/$name" else "$path/$name")
                            }
                            .padding(vertical = 10.dp)
                    )
                }
            }
        }
    }
}

package com.motcap.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motcap.results.RecipeStore
import com.motcap.upload.ClipUpload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The receiver this phone sends to (a Tailscale host name such as `homeserver`, or an
 * address), whether it knows this phone, New exercise clips over mobile data, and fetching
 * its form recipes.
 */
@Composable
fun ReceiverDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(ClipUpload.server(context)) }
    var mobile by remember { mutableStateOf(ClipUpload.newOnMobile(context)) }
    var busy by remember { mutableStateOf(false) }
    var line by remember { mutableStateOf<Pair<String, Color>?>(null) }
    val key = remember { ClipUpload.phoneKey(context) }
    val base = ClipUpload.baseUrl(server)

    fun run(what: String, block: (String) -> String) {
        val b = base ?: return
        ClipUpload.setServer(context, server)
        busy = true
        line = "$what…" to Color.Gray
        scope.launch {
            line = try {
                withContext(Dispatchers.IO) { block(b) } to Color(0xFF2E7D32)
            } catch (e: IOException) {
                (e.message ?: e.javaClass.simpleName) to Color(0xFFD32F2F)
            } catch (e: Exception) {
                "Failed: ${e.message}" to Color(0xFFD32F2F)
            }
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Receiver") },
        text = {
            Column {
                Text("Clips you send (only when you tap Send) go to the motcap receiver " +
                    "(tools/motcap_receiver.py). Over Tailscale use the server's name: homeserver, always on.")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = server,
                    onValueChange = { server = it; line = null },
                    label = { Text("Receiver, e.g. homeserver or 192.168.1.20:8765") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Spacer(Modifier.height(6.dp))
                Text("This phone's key ends …${key.takeLast(8)}; pair it with --pair NAME on the receiver, then Check.",
                    color = Color.Gray, fontSize = 12.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("New exercise clips you send may use mobile data", modifier = Modifier.weight(1f))
                    Switch(checked = mobile, onCheckedChange = { mobile = it; ClipUpload.setNewOnMobile(context, it) })
                }
                Text("${RecipeStore.all().size} form recipes on this phone", color = Color.Gray, fontSize = 12.sp)
                line?.let { (t, c) -> Spacer(Modifier.height(6.dp)); Text(t, color = c) }
            }
        },
        confirmButton = {
            Row {
                TextButton(enabled = !busy && base != null, onClick = {
                    run("Checking") { b -> ClipUpload.ping(context, b)?.let { throw IOException(it) } ?: "Reachable, and this phone is paired" }
                }) { Text("Check") }
                TextButton(enabled = !busy && base != null, onClick = {
                    run("Updating recipes") { b -> ClipUpload.syncRecipes(context, b) }
                }) { Text("Update recipes") }
            }
        },
        dismissButton = {
            TextButton(onClick = { ClipUpload.setServer(context, server); onClose() }) { Text("Close") }
        },
    )
}

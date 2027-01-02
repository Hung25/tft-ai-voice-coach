package com.tftcoach.app.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tftcoach.app.data.research.RemoteProfile
import com.tftcoach.app.data.research.RemoteProfileStore
import com.tftcoach.app.data.research.RemoteResearchApi
import com.tftcoach.app.data.research.ResearchApiException
import com.tftcoach.app.data.research.SavedRemoteProfiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

private fun JSONArray.objects(): List<JSONObject> =
    (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONObject.value(key: String, suffix: String = ""): String =
    if (isNull(key) || !has(key)) "—" else optString(key) + suffix

private fun failure(e: Exception): String = when (e) {
    is ResearchApiException -> when (e.code) {
        401 -> "Token không hợp lệ hoặc đã bị thu hồi"
        409 -> "Trạng thái đã thay đổi; hãy kiểm tra lại"
        429 -> "Server đang bận, thử lại sau"
        else -> "Server trả HTTP ${e.code}"
    }
    is javax.net.ssl.SSLException -> "Không xác minh được HTTPS/chứng chỉ"
    else -> "Không kết nối được; kiểm tra Tailscale, IP và port"
}

@Composable
fun ResearchServerScreen() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var store by remember { mutableStateOf<RemoteProfileStore?>(null) }
    var saved by remember { mutableStateOf(SavedRemoteProfiles(emptyList(), null)) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var editor by remember { mutableStateOf<RemoteProfile?>(null) }
    var editing by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf<RemoteProfile?>(null) }
    LaunchedEffect(context) {
        try {
            val loaded = withContext(Dispatchers.IO) {
                RemoteProfileStore(context).let { it to it.read() }
            }
            store = loaded.first
            saved = loaded.second
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Không mở được kho cấu hình Android Keystore." }
    }
    fun persist(next: SavedRemoteProfiles) {
        val target = store ?: return
        if (saving) return
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { target.write(next) }
                saved = next
                error = null
                editing = false
                delete = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Không lưu được cấu hình mã hóa." }
            finally { saving = false }
        }
    }
    val active = saved.profiles.firstOrNull { it.id == saved.activeId }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text("AI Server", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 16.dp, bottom = 3.dp))
        Text("Research Lab • Tailscale / HTTPS", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            var menu by remember { mutableStateOf(false) }
            Box(Modifier.weight(1f)) {
                OutlinedButton({ menu = true }, Modifier.fillMaxWidth(), enabled = saved.profiles.isNotEmpty() && !saving) {
                    Text(active?.label ?: "Chọn server")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    saved.profiles.forEach { profile ->
                        DropdownMenuItem(text = { Text(profile.label) }, onClick = {
                            menu = false
                            persist(saved.copy(activeId = profile.id))
                        })
                    }
                }
            }
            OutlinedButton(onClick = { editor = null; editing = true }, enabled = store != null && !saving && saved.profiles.size < 20) {
                Text("Thêm")
            }
            if (active != null) {
                TextButton(onClick = { editor = active; editing = true }, enabled = !saving) { Text("Sửa") }
                TextButton(onClick = { delete = active }, enabled = !saving) { Text("Xóa") }
            }
        }
        if (active == null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Chưa có server", style = MaterialTheme.typography.titleMedium)
                    Text("Thêm cấu hình A90, Mini PC hoặc VPS: IP/hostname Tailscale, port HTTPS và token riêng của thiết bị.")
                }
            }
        } else {
            key(active) { ServerDashboard(active) }
        }
    }
    if (editing) {
        ProfileEditor(editor, saving, onDismiss = { if (!saving) editing = false }, onSave = { profile ->
            val list = saved.profiles.filterNot { it.id == profile.id } + profile
            persist(SavedRemoteProfiles(list, profile.id))
        })
    }
    delete?.let { profile ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("Xóa cấu hình?") },
            text = { Text("Chỉ xóa cấu hình và token trên điện thoại, không xóa dữ liệu server.") },
            confirmButton = {
                TextButton(onClick = {
                    val list = saved.profiles.filterNot { it.id == profile.id }
                    persist(SavedRemoteProfiles(list, list.firstOrNull()?.id))
                }, enabled = !saving) { Text("Xóa") }
            }, dismissButton = { TextButton(onClick = { delete = null }) { Text("Hủy") } })
    }
}

@Composable
private fun ProfileEditor(profile: RemoteProfile?, saving: Boolean, onDismiss: () -> Unit,
                          onSave: (RemoteProfile) -> Unit) {
    var label by remember { mutableStateOf(profile?.label ?: "") }
    var host by remember { mutableStateOf(profile?.host ?: "") }
    var port by remember { mutableStateOf(profile?.port?.toString() ?: "8766") }
    var token by remember { mutableStateOf(profile?.token ?: "") }
    var tls by remember { mutableStateOf(profile?.tls ?: true) }
    var fingerprint by remember { mutableStateOf(profile?.certificateSha256 ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Kết nối server") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(label, { label = it }, label = { Text("Tên (A90 / Mini PC / VPS)") }, singleLine = true)
                OutlinedTextField(host, { host = it }, label = { Text("IP hoặc hostname") }, singleLine = true)
                OutlinedTextField(port, { port = it }, label = { Text("Port") }, singleLine = true)
                OutlinedTextField(token, { token = it }, label = { Text("API token") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("HTTPS", Modifier.weight(1f))
                    Switch(checked = tls, onCheckedChange = { tls = it })
                }
                if (tls) {
                    OutlinedTextField(fingerprint, { fingerprint = it },
                        label = { Text("SHA-256 chứng chỉ (nếu tự ký)") })
                    Text("Để trống nếu dùng HTTPS của Tailscale Serve. Với chứng chỉ tự ký, nhập fingerprint đã xác minh trên server.",
                        style = MaterialTheme.typography.bodySmall)
                } else Text("HTTP chỉ cho localhost qua SSH tunnel, không gửi token qua LAN công khai.",
                    style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            Button(onClick = {
                try {
                    val value = RemoteProfile(id = profile?.id ?: java.util.UUID.randomUUID().toString(),
                        label = label.trim(), host = host.trim(), port = port.toIntOrNull() ?: 0,
                        token = token.trim(), tls = tls, certificateSha256 = if (tls) fingerprint else "")
                    value.endpoint()
                    onSave(value)
                } catch (_: IllegalArgumentException) {
                    error = "Kiểm tra tên, IP/hostname, port, token URL-safe và fingerprint."
                }
            }, enabled = !saving) { Text("Lưu & kết nối") }
        }, dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("Hủy") } })
}

@Composable
private fun ServerDashboard(profile: RemoteProfile) {
    val api = remember(profile) { RemoteResearchApi(profile) }
    DisposableEffect(api) { onDispose { api.close() } }
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var models by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var history by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var logs by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var online by remember { mutableStateOf(false) }
    var rtt by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var episodes by remember { mutableStateOf("1000") }
    var decision by remember { mutableStateOf<JSONObject?>(null) }
    var inferDialog by remember { mutableStateOf(false) }

    suspend fun refreshDetails() {
        models = api.get("v1", "models").getJSONArray("models").objects()
        history = api.get("v1", "history").getJSONArray("experiments").objects()
        logs = api.get("v1", "logs").getJSONArray("logs").objects()
    }

    suspend fun refreshStatus() {
        val start = SystemClock.elapsedRealtime()
        status = api.get("v1", "status")
        rtt = SystemClock.elapsedRealtime() - start
        online = true
    }

    LaunchedEffect(api, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                var backoff = 1000L
                var lastDetails = -30_000L
                while (isActive) {
                    try {
                        refreshStatus()
                        message = null
                        backoff = 1000L
                        if (SystemClock.elapsedRealtime() - lastDetails > 15_000L) {
                            refreshDetails()
                            lastDetails = SystemClock.elapsedRealtime()
                        }
                        delay(5000)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        online = false
                        rtt = null
                        message = failure(e)
                        delay(backoff)
                        backoff = (backoff * 2).coerceAtMost(15000)
                    }
                }
            }
            launch {
                var backoff = 1000L
                while (isActive) {
                    try {
                        api.stream().collect {
                            status = it
                            online = true
                            backoff = 1000L
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* REST polling is the fallback. */ }
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(15000)
                }
            }
        }
    }

    fun command(block: suspend () -> Unit) {
        if (busy || !online) return
        busy = true
        scope.launch {
            try {
                block()
                refreshStatus()
                refreshDetails()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = failure(e) + ". Nếu lệnh đã gửi, kiểm tra trạng thái trước khi thử lại."
            } finally { busy = false }
        }
    }

    val system = status?.optJSONObject("system")
    val training = status?.optJSONObject("training")
    val model = status?.optJSONObject("model")
    val inference = status?.optJSONObject("inference")
    val jobState = training?.optString("state") ?: "idle"
    val jobPhase = training?.optString("phase") ?: "idle"
    val start = training?.optLong("start_episodes") ?: 0
    val target = training?.optLong("target_episodes") ?: 0
    val current = training?.optLong("episodes") ?: 0
    val progress = if (target > start) ((current - start).toFloat() / (target - start)).coerceIn(0f, 1f) else 0f
    val canStart = jobState !in setOf("running", "paused", "pausing", "stopping")

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (online) "● Online" else "● Offline",
                            color = if (online) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(rtt?.let { "$it ms" } ?: "— ms", fontWeight = FontWeight.SemiBold)
                    }
                    Text("${profile.host}:${profile.port}", style = MaterialTheme.typography.bodySmall)
                    Text("API ${status?.value("api_version") ?: "—"} • " +
                        if (profile.tls) "HTTPS" else "SSH tunnel loopback",
                        style = MaterialTheme.typography.bodySmall)
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (!online && status != null) Text("Đang hiển thị dữ liệu lần kết nối cuối.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Tài nguyên", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Metric("CPU", system?.value("cpu_percent", "%") ?: "—", Modifier.weight(1f))
                        Metric("Nhiệt độ", system?.value("temperature_c", " °C") ?: "—", Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Metric("RAM còn trống", system?.value("ram_available_mb", " MB") ?: "—", Modifier.weight(1f))
                        Metric("Ổ đĩa còn", system?.value("disk_free_mb", " MB") ?: "—", Modifier.weight(1f))
                    }
                    Text("Luồng CPU: ${system?.value("cpu_threads") ?: "—"} • RAM tổng: ${system?.value("ram_total_mb", " MB") ?: "—"}",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Model & inference", style = MaterialTheme.typography.titleMedium)
                    Text("${model?.value("algorithm") ?: "—"} • ${model?.value("episodes") ?: "—"} trận")
                    Text("Model: ${model?.value("id") ?: "—"}", style = MaterialTheme.typography.bodySmall)
                    Text("Suy luận gần nhất: ${inference?.value("last_ms", " ms") ?: "—"} · ${inference?.value("count") ?: "—"} lượt")
                    var modelMenu by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { modelMenu = true }, enabled = online && !busy && models.isNotEmpty()) {
                            Text("Chuyển model")
                        }
                        DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                            models.forEach { entry ->
                                DropdownMenuItem(text = { Text("${entry.optString("id").take(22)} • ${entry.optLong("episodes")} trận") },
                                    onClick = {
                                        modelMenu = false
                                        command { api.post("v1", "models", entry.getString("id"), "activate") }
                                    })
                            }
                        }
                    }
                    Button(onClick = { inferDialog = true }, enabled = online && !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Gửi trạng thái mô phỏng để suy luận")
                    }
                    decision?.let {
                        Text("Kết quả: ${it.value("action")} • ${it.value("source")}", fontWeight = FontWeight.SemiBold)
                        Text("Thời gian AI: ${it.value("inference_ms", " ms")}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Training", style = MaterialTheme.typography.titleMedium)
                    Text("$jobState / $jobPhase")
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text("$current / $target trận • Checkpoint ${training?.value("checkpoint_episodes") ?: "—"}")
                    OutlinedTextField(episodes, { episodes = it.filter(Char::isDigit).take(6) },
                        label = { Text("Số trận huấn luyện thêm") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { command {
                            api.post("v1", "training", "start",
                                body = JSONObject().put("episodes", episodes.toInt()).put("evaluation_seed", 2027))
                        } }, enabled = online && !busy && canStart &&
                            (episodes.toIntOrNull() ?: 0) in 1..100000, modifier = Modifier.weight(1f)) { Text("Start") }
                        OutlinedButton(onClick = { command { api.post("v1", "training", "pause") } },
                            enabled = online && !busy && jobState == "running", modifier = Modifier.weight(1f)) { Text("Pause") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { command { api.post("v1", "training", "resume") } },
                            enabled = online && !busy && jobState == "paused", modifier = Modifier.weight(1f)) { Text("Resume") }
                        OutlinedButton(onClick = { command { api.post("v1", "training", "stop") } },
                            enabled = online && !busy && jobState in setOf("running", "paused", "pausing"),
                            modifier = Modifier.weight(1f)) { Text("Stop") }
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Lịch sử đánh giá · Top 4", style = MaterialTheme.typography.titleMedium)
                    if (history.isEmpty()) Text("Chưa có lượt đánh giá hoàn tất.")
                    history.take(8).reversed().forEach { row ->
                        val learned = row.optJSONObject("results")?.optJSONObject("learned")
                        val top4 = learned?.optDouble("top4_rate", 0.0)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                        Text("${row.value("training_episodes")} trận • ${(top4 * 100).toInt()}% • Hạng TB ${learned?.value("mean_placement") ?: "—"}",
                            style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(progress = { top4 }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        item { Text("Nhật ký hệ thống", style = MaterialTheme.typography.titleMedium) }
        if (logs.isEmpty()) item { Text("Chưa có nhật ký.") }
        items(logs.take(20)) { log ->
            val timestamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date((log.optDouble("timestamp", 0.0) * 1000).toLong()))
            Text("$timestamp · ${log.value("event")} · ${log.value("message")}",
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (inferDialog) InferenceDialog(onDismiss = { inferDialog = false }, onSend = { payload ->
        inferDialog = false
        command { decision = api.post("v1", "infer", body = payload) }
    })
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(10.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun InferenceDialog(onDismiss: () -> Unit, onSend: (JSONObject) -> Unit) {
    val keys = listOf("round", "hp", "credits", "units", "capacity", "power", "offer", "relative_power", "alive")
    val labels = listOf("Vòng", "HP", "Tín dụng", "Đơn vị", "Giới hạn", "Sức mạnh", "Chất lượng đề nghị", "Sức mạnh tương đối", "Còn sống")
    val values = remember { mutableStateListOf("3", "40", "8", "2", "3", "10", "4", "0.0", "8") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Trạng thái nghiên cứu") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Dữ liệu mô phỏng độc lập, không điều khiển trận TFT thật.", style = MaterialTheme.typography.bodySmall)
                labels.forEachIndexed { index, label ->
                    OutlinedTextField(values[index], { values[index] = it.take(10) }, label = { Text(label) }, singleLine = true)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            Button(onClick = {
                try {
                    val state = JSONObject()
                    keys.forEachIndexed { index, key ->
                        if (key == "relative_power") state.put(key, values[index].toDouble())
                        else state.put(key, values[index].toInt())
                    }
                    onSend(JSONObject().put("state", state).put("seed", 0))
                } catch (_: Exception) { error = "Hãy nhập các giá trị số hợp lệ." }
            }) { Text("Suy luận") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy") } })
}

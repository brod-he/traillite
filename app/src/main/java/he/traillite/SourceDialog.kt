package he.traillite

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import kotlinx.coroutines.launch
import java.security.MessageDigest

@Suppress("DEPRECATION")
private fun fingerprint(context: Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
    val cert = requireNotNull(info.signatures).first().toByteArray()
    return MessageDigest.getInstance("SHA-1").digest(cert).joinToString(":") { "%02X".format(it) }
}

@Composable
fun SourceDialog(sources: MapSources, close: () -> Unit, manage: (() -> Unit)? = null) {
    var editing by remember { mutableStateOf<MapSource?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    Dialog(onDismissRequest = { if (!busy) close() }, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = if (editing == null) SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn
    )) {
        Surface(Modifier.padding(16.dp).widthIn(max = 410.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge) {
            val target = editing
            key(target) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (target == null) {
                        Text("选择地图", style = MaterialTheme.typography.headlineSmall)
                        Text("仅影响首页地图，切换时保留记录和路线。", style = MaterialTheme.typography.bodySmall)
                        for (provider in Provider.entries) {
                            val group = MapSource.entries.filter { it.provider == provider }
                            val approved = sources.permitted(provider)
                            if (provider != Provider.LOCAL) {
                                HorizontalDivider()
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (provider == Provider.OSM) "其他" else provider.title,
                                        Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                    if (approved) {
                                        TextButton({ editing = group.firstOrNull { it == sources.source } ?: group.first() }) {
                                            Text("管理授权")
                                        }
                                    } else Text(if (provider == Provider.OSM) "需联网" else "需配置 Key",
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (source in group) {
                                    val active = source == sources.source
                                    FilterChip(selected = active, enabled = sources.ready,
                                        modifier = Modifier.weight(1f), onClick = {
                                            if (approved) { sources.select(source); close() } else editing = source
                                        }, label = {
                                            Box(Modifier.fillMaxWidth().heightIn(min = 42.dp), contentAlignment = Alignment.Center) {
                                                Text(source.title.substringAfter(" · "))
                                            }
                                        })
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (manage != null) TextButton({ close(); manage() }) { Text("管理离线包") }
                            TextButton(close) { Text("关闭") }
                        }
                    } else {
                        val p = target.provider
                        var token by remember { mutableStateOf("") }
                        var error by remember { mutableStateOf("") }
                        fun open(url: String) {
                            runCatching { uri.openUri(url) }.onFailure { error = "无法打开链接，请在浏览器访问 " + url }
                        }
                        Text(target.title, style = MaterialTheme.typography.headlineSmall)
                        Text(when (p) {
                            Provider.AMAP -> "同意后加载高德地图 SDK。高德将处理应用及设备信息、IP、地图视野和显示路线所需的坐标。定位和记录仍使用系统 GPS。"
                            Provider.TDT -> "向天地图发送 Key 和当前视野的底图、中文注记请求。服务方可通过 IP 和瓦片编号推断大致位置。请使用允许移动端调用地图服务的授权。"
                            else -> "向 OpenStreetMap 请求当前视野的地图。对方可获知 IP、视野和缩放级别，可能推断位置。仅供交互浏览。"
                        }, style = MaterialTheme.typography.bodyMedium)
                        if (p == Provider.AMAP) {
                            TextButton({ open("https://lbs.amap.com/pages/privacy/") }) { Text("阅读高德隐私政策") }
                            SelectionContainer {
                                Text("Android SDK · 包名 " + context.packageName + "\nSHA-1  " +
                                    remember { runCatching { fingerprint(context) }.getOrDefault("请查看签名证书") },
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (p.registration.isNotEmpty()) {
                            TextButton({ open(p.registration) }) { Text("申请" + p.title + " Key") }
                            OutlinedTextField(token, { token = it.trim().take(80) }, Modifier.fillMaxWidth(),
                                enabled = !busy, singleLine = true, label = { Text(if (sources.configured(p)) "更换 Key（留空沿用）" else "输入 32 位 Key") },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                            Text("本机加密保存，同一服务的图层共用授权。请勿填写服务端密钥。", style = MaterialTheme.typography.bodySmall)
                        }
                        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                        Button({
                            if (p.registration.isNotEmpty() && !sources.valid(token) && !(token.isBlank() && sources.configured(p))) {
                                error = "请填写 32 位有效 Key"
                            } else {
                                busy = true
                                scope.launch {
                                    try {
                                        sources.authorize(target, token)
                                        close()
                                    } catch (e: Exception) {
                                        error = "无法安全保存授权，请检查设备密钥库后重试"
                                    } finally { busy = false }
                                }
                            }
                        }, Modifier.fillMaxWidth(), enabled = !busy) { Text("同意并切换") }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton({ editing = null }, enabled = !busy) { Text("返回") }
                            if (sources.permitted(p)) TextButton({ sources.forget(p); editing = null }, enabled = !busy) {
                                Text("撤销授权", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

package he.traillite

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.*
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Provider(val title: String, val registration: String = "") {
    LOCAL("离线地图"), AMAP_WEB("高德 · 试验"), GEOQ("智图 · 试验"),
    OSM("OpenStreetMap"), AMAP("高德", "https://console.amap.com/dev/key/app"),
    TDT("天地图", "https://lbs.tianditu.gov.cn/")
}

enum class MapSource(val title: String, val provider: Provider, val levels: IntRange,
                     val baseLayer: String = "", val labels: String = "") {
    LOCAL("离线地图", Provider.LOCAL, 0..22),
    ROADS("高德 · 街道", Provider.AMAP_WEB, 3..18),
    AERIAL("高德 · 卫星", Provider.AMAP_WEB, 3..18),
    HYBRID("高德 · 混合", Provider.AMAP_WEB, 3..18),
    GEOQ("智图 · 社区地图", Provider.GEOQ, 3..18),
    AMAP("高德地图", Provider.AMAP, 3..19),
    SATELLITE("高德卫星", Provider.AMAP, 3..18),
    VECTOR("天地图 · 矢量", Provider.TDT, 1..18, "vec", "cva"),
    IMAGE("天地图 · 影像", Provider.TDT, 1..18, "img", "cia"),
    TERRAIN("天地图 · 地形", Provider.TDT, 1..14, "ter", "cta"),
    OSM("OpenStreetMap", Provider.OSM, 0..19);

    val community get() = provider == Provider.AMAP_WEB || provider == Provider.GEOQ
}

interface MapVault {
    fun seal(provider: Provider, text: String): String
    fun open(provider: Provider, text: String): String
}

private class DeviceVault : MapVault {
    private fun secret(): SecretKey {
        val alias = "traillite.maps.v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    override fun seal(provider: Provider, text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret())
        cipher.updateAAD(provider.name.toByteArray())
        check(cipher.iv.size == 12)
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }
    override fun open(provider: Provider, text: String): String {
        val data = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(provider.name.toByteArray())
        return String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
    }
}

// Each selection has a distinct identity. A response for an old selection cannot repaint the new one.
class Selection(val source: MapSource, val token: String = "")

class MapSources(context: Context, private val vault: MapVault = DeviceVault(), private val cancel: () -> Unit) {
    private val prefs = context.getSharedPreferences("options", 0)
    private val saved = mutableStateMapOf<Provider, String>()
    private val consent = mutableStateMapOf<Provider, Boolean>()
    var current by mutableStateOf(Selection(MapSource.LOCAL))
        private set
    var ready by mutableStateOf(false)
        private set
    val source get() = current.source
    fun configured(p: Provider) = saved.containsKey(p)
    fun permitted(p: Provider) = p == Provider.LOCAL ||
        (consent[p] == true && (p.registration.isEmpty() || configured(p)))

    suspend fun restore(): Boolean {
        if (ready) return true
        var ok = true
        val legacy = prefs.getBoolean("osm", false)
        for (p in Provider.entries) {
            val encoded = prefs.getString("key.${p.name}", null)
            if (encoded != null) {
                val plain = withContext(Dispatchers.IO) { runCatching { vault.open(p, encoded) }.getOrNull() }
                if (plain != null && valid(plain)) saved[p] = plain else ok = false
            }
            consent[p] = prefs.getBoolean("consent.${p.name}", p == Provider.OSM && legacy)
        }
        val name = prefs.getString("mapSource", if (legacy) "OSM" else "LOCAL")
        val previous = MapSource.entries.find { it.name == name } ?: MapSource.LOCAL
        ready = true
        if (permitted(previous.provider)) select(previous)
        return ok
    }

    fun valid(text: String) = text.matches(Regex("[A-Za-z0-9_-]{32}"))

    suspend fun authorize(source: MapSource, token: String) {
        val p = source.provider
        require(ready && p != Provider.LOCAL)
        require(p.registration.isNotEmpty() || token.isEmpty())
        val encoded = if (p.registration.isNotEmpty() && token.isNotEmpty()) {
            require(valid(token))
            withContext(Dispatchers.IO) { vault.seal(p, token) }
        } else null
        require(p.registration.isEmpty() || encoded != null || configured(p))
        prefs.edit {
            if (encoded != null) putString("key.${p.name}", encoded)
            putBoolean("consent.${p.name}", true)
        }
        if (encoded != null) saved[p] = token
        consent[p] = true
        select(source)
    }

    fun select(source: MapSource) {
        val p = source.provider
        require(permitted(p))
        if (current.source != MapSource.LOCAL) cancel()
        current = Selection(source, saved[p].orEmpty())
        prefs.edit { putString("mapSource", source.name); remove("osm") }
    }

    fun forget(p: Provider) {
        if (source.provider == p) {
            select(MapSource.LOCAL)
        }
        saved.remove(p)
        consent.remove(p)
        prefs.edit {
            remove("key.${p.name}")
            remove("consent.${p.name}")
        }
    }
}

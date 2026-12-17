package he.traillite

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import java.nio.ByteBuffer

// A small indexed bundle of 512px WebP images in z7 Web Mercator, not a routing graph.
internal class RegionalMap(context: Context) {
    private val bytes = context.resources.openRawResource(R.raw.regional).use { it.readBytes() }
    private val input = ByteBuffer.wrap(bytes)
    private val left = input.int
    private val top = input.int
    private val right = input.int
    private val bottom = input.int
    private val offsets = IntArray((right-left)*(bottom-top)) {
        val start = input.position()
        val length = input.int
        input.position(start + 4 + length)
        start
    }
    private val images = LruCache<Int, ImageBitmap>(10)

    @Synchronized fun read(tile: Tile, sampled: Boolean = false): ImageBitmap? {
        require(tile.z == 7)
        val x = tile.normalized().x
        if (x !in left until right || tile.y !in top until bottom) return null
        val index = (tile.y-top)*(right-left) + x-left
        val key = if (sampled) index + offsets.size else index
        images.get(key)?.let { return it }
        val pos = offsets[index]
        val options = BitmapFactory.Options().apply { inSampleSize = if (sampled) 2 else 1 }
        return BitmapFactory.decodeByteArray(bytes, pos+4, input.getInt(pos), options)
            ?.asImageBitmap()?.also { images.put(key,it) }
    }

    fun visible(columns: IntRange, rows: IntRange, sampled: Boolean): Map<Tile, ImageBitmap> = buildMap {
        for (x in columns) {
            for (y in rows) {
                val tile = Tile(7,x,y)
                read(tile, sampled)?.let { put(tile,it) }
            }
        }
    }
}

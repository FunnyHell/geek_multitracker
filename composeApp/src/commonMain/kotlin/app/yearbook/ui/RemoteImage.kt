package app.yearbook.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.MaterialTheme
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

/** Простой загрузчик обложек: память на ~80 картинок, без дисковых кэшей и сторонних библиотек. */
object ImageCache {
    private val map = LinkedHashMap<String, ImageBitmap>(16, 0.75f, true)
    private const val MAX = 80

    fun get(url: String): ImageBitmap? = map[url]

    suspend fun load(http: HttpClient, url: String): ImageBitmap? {
        map[url]?.let { return it }
        val bmp = withContext(Dispatchers.Default) {
            runCatching { http.get(url).readRawBytes().decodeToImageBitmap() }.getOrNull()
        } ?: return null
        map[url] = bmp
        while (map.size > MAX) map.remove(map.keys.first())
        return bmp
    }
}

@Composable
fun RemoteImage(
    vm: AppViewModel,
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    contentScale: ContentScale = ContentScale.Crop,
    /** Что показать, пока картинки нет: не загрузилась, ещё грузится или её не бывает. */
    placeholder: @Composable BoxScope.() -> Unit = {},
) {
    var bmp by remember(url) { mutableStateOf(url?.let(ImageCache::get)) }
    LaunchedEffect(url) { if (url != null && bmp == null) bmp = ImageCache.load(vm.graph.http, url) }
    val b = bmp
    if (b != null) {
        Image(b, contentDescription, modifier.clip(shape), contentScale = contentScale)
    } else {
        Box(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh), content = placeholder)
    }
}

package nu.fourz.plinket

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.util.BitmapLoader
import coil.request.ImageRequest
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.IOException
import kotlinx.coroutines.*

internal fun Session.artwork(id: String) = ImageRequest.Builder(app).data(client.cover(id).toString())
    .diskCacheKey(id).memoryCacheKey(id)

internal fun artUri(id: String?): Uri? = id?.let {
    Uri.Builder().scheme("plinket").authority("art").appendQueryParameter("id", it).build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ArtworkLoader(private val app: Plinket, private val scope: CoroutineScope) : BitmapLoader {
    override fun supportsMimeType(mimeType: String) = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray) = load {
        withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(data, 0, data.size) }
    }

    override fun loadBitmap(uri: Uri) = load {
        val active = app.music.session ?: return@load null
        if (uri.scheme != "plinket" || uri.authority != "art") return@load null
        val id = uri.getQueryParameter("id") ?: return@load null
        val request = active.artwork(id).size(384).allowHardware(false).build()
        val result = active.images.execute(request)
        result.drawable?.toBitmap()?.takeIf { active === app.music.session }
    }

    private fun load(block: suspend () -> Bitmap?): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        scope.launch {
            val bitmap = block()
            if (bitmap == null) future.setException(IOException("Artwork unavailable"))
            else future.set(bitmap)
        }.invokeOnCompletion { error -> if (error != null) future.setException(error) }
        return future
    }
}

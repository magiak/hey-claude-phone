package cz.magiak.asistent.mcp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.util.Size
import android.view.Display
import android.view.View
import cz.magiak.asistent.Config
import cz.magiak.asistent.CustomScreen
import cz.magiak.asistent.R
import cz.magiak.asistent.ScreenView
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** The home page drawn off the display, as it will look once the call ends. */
object ScreenImage {

    // Long enough for a live-data fetch through the bridge to land on a normal connection.
    private const val SETTLE_MS = 2_500L
    private const val TIMEOUT_S = 12L
    // Half of the phone's pixels is still sharp for Claude and keeps the relay message small.
    private const val SCALE = 0.5f
    private const val JPEG_QUALITY = 80

    private val main = Handler(Looper.getMainLooper())

    class Shot(val jpeg: ByteArray, val custom: Boolean, val width: Int, val height: Int)

    fun capture(context: Context): Shot {
        val custom = CustomScreen.load(context)
        val html = custom ?: CustomScreen.original(context)
        val size = visibleSize(context)
        val result = CompletableFuture<Bitmap>()
        main.post { render(context, html, size, result) }
        val bitmap = result.get(TIMEOUT_S, TimeUnit.SECONDS)
        val jpeg = ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)
            it.toByteArray()
        }
        Log.i(Config.TAG, "Screen image ${bitmap.width} × ${bitmap.height}, ${jpeg.size / 1024} kB.")
        return Shot(jpeg, custom != null, bitmap.width, bitmap.height).also { bitmap.recycle() }
    }

    // The page fills the holder's window, which hides the notch strip and a thin edge (dimens.xml).
    fun visibleSize(context: Context): Size {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        val res = context.resources
        val edge = res.getDimensionPixelSize(R.dimen.hidden_edge)
        // During a call the Claude app may hold the display in portrait.
        return Size(
            maxOf(metrics.widthPixels, metrics.heightPixels) - res.getDimensionPixelSize(R.dimen.hidden_start) - edge,
            minOf(metrics.widthPixels, metrics.heightPixels) - 2 * edge,
        )
    }

    private fun render(context: Context, html: String, size: Size, result: CompletableFuture<Bitmap>) {
        val view = ScreenView(context) { result.completeExceptionally(IllegalStateException("The page crashed while drawing.")) }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(size.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(size.height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, size.width, size.height)
        view.show(html)
        main.postDelayed({
            try {
                if (!result.isDone) {
                    val bitmap = Bitmap.createBitmap((size.width * SCALE).roundToInt(), (size.height * SCALE).roundToInt(), Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.scale(SCALE, SCALE)
                    view.draw(canvas)
                    result.complete(bitmap)
                }
            } catch (e: Exception) {
                result.completeExceptionally(e)
            } finally {
                view.destroy()
            }
        }, SETTLE_MS)
    }
}

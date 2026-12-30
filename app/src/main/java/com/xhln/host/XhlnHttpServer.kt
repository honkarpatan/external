package com.xhln.host

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.GravityCompat
import androidx.core.widget.NestedScrollView
import androidx.drawerlayout.widget.DrawerLayout
import com.google.android.material.appbar.AppBarLayout
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Localhost-only HTTP rendering server (`127.0.0.1:<port>`) powered by NanoHTTPD.
 *
 * Endpoints:
 *  - `GET  /v1/health`  → server version, Android API level, status
 *  - `POST /v1/render`  → inflate, measure, layout, extract boundsDp, render PNG/WebP base64
 *  - `POST /v1/measure` → inflate, measure, layout, extract boundsDp (skips bitmap encoding)
 *  - `POST /v1/clear`   → clears cached bitmaps
 */
class XhlnHttpServer(
    private val context: Context,
    port: Int,
    private val tokenProvider: () -> String,
    private val onStatsUpdate: (renders: Long, lastMs: Long, lastError: String?) -> Unit
) : NanoHTTPD("127.0.0.1", port) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val drawableFactory = DrawableFactory(context)
    @Volatile private var totalRenders: Long = 0

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            return addCors(newFixedLengthResponse(Response.Status.OK, "text/plain", ""))
        }

        val uri = session.uri ?: "/"
        if (uri == "/v1/health" && session.method == Method.GET) {
            val obj = JSONObject().apply {
                put("ok", true)
                put("server", "xhln-companion-host")
                put("version", "1.0.0")
                put("protocol", 1)
                put("apiLevel", Build.VERSION.SDK_INT)
                put("totalRenders", totalRenders)
            }
            return addCors(jsonResponse(Response.Status.OK, obj))
        }

        // Authenticate mutating/render endpoints via X-XHLN-Token
        val expectedToken = tokenProvider().trim()
        val providedToken = session.headers["x-xhln-token"]?.trim().orEmpty()
        if (expectedToken.isNotEmpty() && providedToken != expectedToken) {
            return addCors(jsonResponse(Response.Status.UNAUTHORIZED, JSONObject().apply {
                put("error", "Invalid or missing X-XHLN-Token header")
                put("code", "UNAUTHORIZED")
            }))
        }

        return when {
            uri == "/v1/clear" && session.method == Method.POST -> {
                drawableFactory.clear()
                addCors(jsonResponse(Response.Status.OK, JSONObject().apply { put("ok", true) }))
            }
            (uri == "/v1/render" || uri == "/v1/measure") && session.method == Method.POST -> {
                handleLayoutRequest(session, includeBitmap = uri == "/v1/render")
            }
            else -> addCors(jsonResponse(Response.Status.NOT_FOUND, JSONObject().apply {
                put("error", "Unknown endpoint: $uri")
            }))
        }
    }

    private fun handleLayoutRequest(session: IHTTPSession, includeBitmap: Boolean): Response {
        val startMs = System.currentTimeMillis()
        val bodyStr = try {
            val files = HashMap<String, String>()
            session.parseBody(files)
            files["postData"].orEmpty()
        } catch (e: Exception) {
            onStatsUpdate(totalRenders, 0, e.message)
            return addCors(jsonResponse(Response.Status.BAD_REQUEST, JSONObject().apply {
                put("error", "Failed reading request body: ${e.message}")
            }))
        }

        val req = try {
            JSONObject(bodyStr)
        } catch (e: Exception) {
            onStatsUpdate(totalRenders, 0, "Invalid JSON payload")
            return addCors(jsonResponse(Response.Status.BAD_REQUEST, JSONObject().apply {
                put("error", "Invalid JSON payload: ${e.message}")
            }))
        }

        val rootJson = req.optJSONObject("root") ?: return addCors(
            jsonResponse(Response.Status.BAD_REQUEST, JSONObject().apply {
                put("error", "Missing 'root' node in payload")
            })
        )

        val revision = req.optInt("revision", 0)
        val viewport = req.optJSONObject("viewport") ?: JSONObject()
        val widthDp = viewport.optDouble("widthDp", 380.0).toFloat().coerceAtLeast(1f)
        val heightDp = viewport.optDouble("heightDp", 720.0).toFloat().coerceAtLeast(1f)
        val density = viewport.optDouble("density", 2.0)
            .toFloat().coerceIn(0.75f, 4.0f)
        val fontScale = viewport.optDouble("fontScale", 1.0)
            .toFloat().coerceIn(0.5f, 3.0f)
        val nightMode = viewport.optBoolean("nightMode", false)
        val drawerOpen = viewport.optString("drawerOpen", "none").trim().lowercase()
        val bitmapFormat = req.optString("bitmapFormat", "png")
        val drawablesMap = req.optJSONObject("drawables")

        val widthPx = (widthDp * density).roundToInt().coerceAtLeast(1)
        val heightPx = (heightDp * density).roundToInt().coerceAtLeast(1)
        val maxScrollPx = (4800f * density).roundToInt().coerceAtMost(8192)

        var nodesJson = JSONArray()
        var diagnostics = emptyList<JSONObject>()
        var bitmap: Bitmap? = null
        var uiError: Throwable? = null
        var contentHeightPx = heightPx
        var hasDrawer = false
        val latch = CountDownLatch(1)

        // Inflate, measure, layout, extract geometry, and snapshot Bitmap strictly on Android UI thread
        mainHandler.post {
            try {
                // Build a virtual Configuration context so dp/sp defaults match the plugin's virtual screen size (NOT host phone density!)
                val virtualConfig = Configuration(context.resources.configuration).apply {
                    densityDpi = (density * 160f).roundToInt().coerceAtLeast(120)
                    this.fontScale = fontScale
                    screenWidthDp = widthDp.roundToInt().coerceAtLeast(1)
                    screenHeightDp = heightDp.roundToInt().coerceAtLeast(1)
                    smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (nightMode) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                }
                val configCtx = context.createConfigurationContext(virtualConfig)
                val themeRes = if (nightMode) R.style.Theme_XhlnHost_Dark else R.style.Theme_XhlnHost_Light
                val themedCtx = ContextThemeWrapper(configCtx, themeRes)
                val reqInflator = NativeViewInflator(themedCtx, drawableFactory)

                val result = reqInflator.inflate(rootJson, drawablesMap, density, fontScale)
                val rootView = result.rootView
                val wSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
                val hSpec = View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
                // Measure & layout at virtual screen viewport first
                rootView.measure(wSpec, hSpec)
                rootView.layout(0, 0, widthPx, heightPx)

                // Detect DrawerLayout (at root or direct child) so toolbar toggle can open/close real native drawer
                val drawerLayout = findDrawerLayout(rootView)
                hasDrawer = drawerLayout != null

                // Expand scrollable content height when drawer is closed so editor scrolls natively with zero overlap
                if (drawerOpen == "none" || drawerOpen.isBlank() || drawerLayout == null) {
                    val scrollRoot = findScrollableHost(rootView)
                    val desiredH = computeFullContentHeight(scrollRoot, widthPx, heightPx, maxScrollPx)
                    if (desiredH > heightPx) {
                        contentHeightPx = desiredH
                        val fullHSpec = View.MeasureSpec.makeMeasureSpec(desiredH, View.MeasureSpec.EXACTLY)
                        rootView.measure(wSpec, fullHSpec)
                        rootView.layout(0, 0, widthPx, desiredH)
                    }
                } else {
                    val targetGravity = if (drawerOpen == "end" || drawerOpen == "right") GravityCompat.END else GravityCompat.START
                    positionOpenDrawer(drawerLayout, targetGravity, widthPx, heightPx)
                }

                nodesJson = GeometryExtractor.extract(rootView, result.nodeMetaMap, density)
                diagnostics = result.diagnostics
                if (includeBitmap) {
                    bitmap = BitmapRenderer.drawToBitmap(rootView, widthPx, contentHeightPx)
                }
            } catch (t: Throwable) {
                uiError = t
            } finally {
                latch.countDown()
            }
        }

        val finished = latch.await(8, TimeUnit.SECONDS)
        if (!finished) {
            onStatsUpdate(totalRenders, 0, "UI thread render timed out")
            return addCors(jsonResponse(Response.Status.INTERNAL_ERROR, JSONObject().apply {
                put("error", "Native layout pass timed out")
            }))
        }

        uiError?.let { err ->
            onStatsUpdate(totalRenders, 0, err.message)
            return addCors(jsonResponse(Response.Status.INTERNAL_ERROR, JSONObject().apply {
                put("error", err.message ?: err.javaClass.simpleName)
            }))
        }

        // Encode PNG/WebP safely off the UI thread
        var bitmapBase64: String? = null
        var bitmapMime = "image/png"
        bitmap?.let { bmp ->
            val (b64, mime) = BitmapRenderer.encode(bmp, bitmapFormat)
            bitmapBase64 = b64
            bitmapMime = mime
        }

        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0)
        totalRenders += 1
        onStatsUpdate(totalRenders, elapsedMs, null)

        val responseObj = JSONObject().apply {
            put("revision", revision)
            put("renderTimeMs", elapsedMs)
            put("contentHeightDp", kotlin.math.round((contentHeightPx / density) * 100.0) / 100.0)
            put("hasDrawer", hasDrawer)
            put("viewport", JSONObject().apply {
                put("widthDp", widthDp.toDouble())
                put("heightDp", heightDp.toDouble())
                put("density", density.toDouble())
                put("densityDpi", (density * 160f).roundToInt())
                put("fontScale", fontScale.toDouble())
                put("drawerOpen", drawerOpen)
            })
            put("nodes", nodesJson)
            if (bitmapBase64 != null) {
                put("bitmapBase64", bitmapBase64)
                put("bitmapMime", bitmapMime)
            }
            put("diagnostics", JSONArray().apply {
                diagnostics.forEach { put(it) }
            })
        }

        return addCors(jsonResponse(Response.Status.OK, responseObj))
    }

    private fun findDrawerLayout(view: View): DrawerLayout? {
        if (view is DrawerLayout) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findDrawerLayout(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun findScrollableHost(root: View): View? {
        if (root is ScrollView || root is NestedScrollView || root is CoordinatorLayout) return root
        if (root is DrawerLayout && root.childCount > 0) {
            val content = root.getChildAt(0)
            findScrollableHost(content)?.let { return it }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val c = root.getChildAt(i)
                if (c.visibility == View.GONE) continue
                findScrollableHost(c)?.let { return it }
            }
        }
        return null
    }

    private fun computeFullContentHeight(host: View?, widthPx: Int, minHeightPx: Int, maxScrollPx: Int): Int {
        if (host == null) return minHeightPx
        val unspecH = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)

        if (host is ScrollView || host is NestedScrollView) {
            val vg = host as ViewGroup
            if (vg.childCount == 0) return minHeightPx
            val child = vg.getChildAt(0)
            val cw = host.measuredWidth.takeIf { it > 0 } ?: widthPx
            val childWSpec = View.MeasureSpec.makeMeasureSpec(
                (cw - host.paddingLeft - host.paddingRight).coerceAtLeast(1),
                View.MeasureSpec.EXACTLY
            )
            child.measure(childWSpec, unspecH)
            val fullInner = child.measuredHeight + host.paddingTop + host.paddingBottom
            val visibleH = host.measuredHeight.takeIf { it > 0 } ?: minHeightPx
            val overflow = (fullInner - visibleH).coerceAtLeast(0)
            return if (host.parent == null) {
                fullInner.coerceIn(minHeightPx, maxScrollPx)
            } else {
                (minHeightPx + overflow).coerceIn(minHeightPx, maxScrollPx)
            }
        }

        if (host is CoordinatorLayout) {
            var appBarH = 0
            var scrollContentH = 0
            for (i in 0 until host.childCount) {
                val c = host.getChildAt(i)
                if (c.visibility == View.GONE) continue
                if (c is AppBarLayout) {
                    appBarH = maxOf(appBarH, c.measuredHeight)
                } else if (c is NestedScrollView || c is ScrollView) {
                    val clp = c.layoutParams as? CoordinatorLayout.LayoutParams
                    if (clp?.behavior is com.google.android.material.bottomsheet.BottomSheetBehavior<*>) continue
                    val vg = c as ViewGroup
                    if (vg.childCount > 0) {
                        val inner = vg.getChildAt(0)
                        val cw = c.measuredWidth.takeIf { it > 0 } ?: widthPx
                        val innerWSpec = View.MeasureSpec.makeMeasureSpec(
                            (cw - c.paddingLeft - c.paddingRight).coerceAtLeast(1),
                            View.MeasureSpec.EXACTLY
                        )
                        inner.measure(innerWSpec, unspecH)
                        scrollContentH = maxOf(scrollContentH, inner.measuredHeight + c.paddingTop + c.paddingBottom)
                    }
                }
            }
            if (scrollContentH > 0) {
                return (appBarH + scrollContentH).coerceIn(minHeightPx, maxScrollPx)
            }
        }
        return minHeightPx
    }

    private fun positionOpenDrawer(drawerLayout: DrawerLayout, gravity: Int, widthPx: Int, heightPx: Int) {
        val wantStart = gravity == GravityCompat.START || gravity == Gravity.LEFT
        try { drawerLayout.openDrawer(gravity, false) } catch (_: Throwable) {}
        // Guarantee offscreen DrawerLayout places the drawer panel and scrim cleanly for Bitmap rendering
        for (i in 0 until drawerLayout.childCount) {
            val child = drawerLayout.getChildAt(i)
            val lp = child.layoutParams as? DrawerLayout.LayoutParams ?: continue
            if (lp.gravity == Gravity.NO_GRAVITY) continue
            val isStart = lp.gravity == GravityCompat.START || lp.gravity == Gravity.LEFT || (lp.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.LEFT
            val isEnd = lp.gravity == GravityCompat.END || lp.gravity == Gravity.RIGHT || (lp.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT
            if ((wantStart && isStart) || (!wantStart && isEnd)) {
                val dw = child.measuredWidth.coerceIn(1, widthPx)
                val dh = if (lp.height == ViewGroup.LayoutParams.MATCH_PARENT) heightPx else child.measuredHeight.coerceIn(1, heightPx)
                val left = if (wantStart) 0 else (widthPx - dw)
                child.visibility = View.VISIBLE
                child.layout(left, 0, left + dw, dh)
                child.bringToFront()
                drawerLayout.invalidate()
            }
        }
    }

    private fun jsonResponse(status: Response.Status, json: JSONObject): Response {
        return newFixedLengthResponse(status, "application/json; charset=utf-8", json.toString())
    }

    private fun addCors(response: Response): Response {
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        response.addHeader("Access-Control-Allow-Headers", "Content-Type, X-XHLN-Token, X-XHLN-Protocol")
        response.addHeader("Access-Control-Allow-Private-Network", "true")
        response.addHeader("Access-Control-Max-Age", "86400")
        response.addHeader("Connection", "close")
        return response
    }
}

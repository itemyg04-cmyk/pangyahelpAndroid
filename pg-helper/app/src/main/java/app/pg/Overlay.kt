package app.pg
import android.app.*
import android.content.Intent
import android.graphics.*
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.*
import android.webkit.*
import android.widget.Button
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject

class Overlay : Service() {
  private lateinit var wm: WindowManager
  private lateinit var web: WebView
  private lateinit var fab: Button
  private lateinit var line: Guide
  private var projection: MediaProjection? = null
  private var display: VirtualDisplay? = null
  private var busy = false
  private val ui = Handler(Looper.getMainLooper())

  class Guide(s: Service) : View(s) {
    var offset: Float? = null
    private val paint = Paint().apply { color = Color.GREEN; strokeWidth = 7f }
    override fun onDraw(c: Canvas) {
      val o = offset ?: return
      c.drawLine(width / 2f + o, height * .9f, width / 2f + o, height * .1f, paint)
    }
  }

  private fun params(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h,
    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT)

  override fun onBind(i: Intent?) = null

  override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
    if (i == null || projection != null) return START_NOT_STICKY
    getSystemService(NotificationManager::class.java)
      .createNotificationChannel(NotificationChannel("o", "Overlay", NotificationManager.IMPORTANCE_LOW))
    startForeground(1, Notification.Builder(this, "o").setContentTitle("PG Helper")
      .setSmallIcon(android.R.drawable.ic_menu_compass).build())
    @Suppress("DEPRECATION")
    val data = i.getParcelableExtra<Intent>("data")!!
    projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("res", 0), data)
    projection!!.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, ui)
    wm = getSystemService(WindowManager::class.java)

    line = Guide(this)
    wm.addView(line, params(-1, -1, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
      WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS).apply { alpha = .8f })

    web = WebView(this)
    web.settings.javaScriptEnabled = true
    web.settings.domStorageEnabled = true
    web.addJavascriptInterface(this, "A")
    web.loadUrl("file:///android_asset/index.html")
    web.visibility = View.GONE
    val d = resources.displayMetrics.density
    wm.addView(web, params((300 * d).toInt(), -1, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL).apply { gravity = Gravity.END })

    fab = Button(this).apply { text = "PG" }
    val p = params((56 * d).toInt(), (56 * d).toInt(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
      .apply { gravity = Gravity.TOP or Gravity.START; y = 200 }
    var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
    fab.setOnTouchListener { v, e ->
      when (e.action) {
        MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = p.x; oy = p.y }
        MotionEvent.ACTION_MOVE -> { p.x = ox + (e.rawX - sx).toInt(); p.y = oy + (e.rawY - sy).toInt(); wm.updateViewLayout(v, p) }
        MotionEvent.ACTION_UP -> if (Math.hypot((e.rawX - sx).toDouble(), (e.rawY - sy).toDouble()) < 15)
          web.visibility = if (web.visibility == View.GONE) View.VISIBLE else View.GONE
      }
      true
    }
    wm.addView(fab, p)
    return START_NOT_STICKY
  }

  @JavascriptInterface fun guide(px: Float) { ui.post { line.offset = px; line.invalidate() } }
  @JavascriptInterface fun stop() { ui.post { stopSelf() } }
  @JavascriptInterface fun capture() { ui.post { if (!busy) grab() } }

  private fun show(v: Int) { web.visibility = v; fab.visibility = v; line.visibility = v }

  // ภาพอยู่ในหน่วยความจำเท่านั้น อ่านเสร็จลบทิ้งทันที
  private fun grab() {
    busy = true
    show(View.INVISIBLE)
    val size = Point()
    @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(size)
    val reader = ImageReader.newInstance(size.x, size.y, PixelFormat.RGBA_8888, 2)
    ui.postDelayed({
      val dpi = resources.displayMetrics.densityDpi
      if (display == null) display = projection!!.createVirtualDisplay("c", size.x, size.y, dpi, 0, reader.surface, null, null)
      else { display!!.resize(size.x, size.y, dpi); display!!.surface = reader.surface }
      ui.postDelayed({
        val img = reader.acquireLatestImage()
        display?.surface = null
        show(View.VISIBLE)
        if (img == null) { reader.close(); busy = false; return@postDelayed }
        val plane = img.planes[0]
        val bmp = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, size.y, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(plane.buffer)
        img.close(); reader.close()
        read(bmp)
      }, 500)
    }, 200)
  }

  private fun read(bmp: Bitmap) {
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(bmp, 0))
      .addOnSuccessListener { t ->
        val lines = t.textBlocks.flatMap { it.lines }
        val out = JSONObject()
        val h = lines.firstOrNull { Regex("-?\\d+\\.\\d+\\s*m").containsMatchIn(it.text) }
        if (h != null) {
          out.put("height", Regex("-?\\d+\\.\\d+").find(h.text)!!.value)
          val y = h.boundingBox!!.centerY()
          lines.filter { Regex("\\d+\\.\\d+\\s*y").containsMatchIn(it.text) }
            .minByOrNull { Math.abs(it.boundingBox!!.centerY() - y) }
            ?.let { out.put("distance", Regex("\\d+\\.\\d+").find(it.text)!!.value) }
        }
        // พิกเซลต่อหลา จากเลขระยะไม้ (.00y ด้านบน) กับเลขระยะหลุม
        val hole = out.optDouble("distance")
        val marks = lines.filter { Regex("^\\d{3}\\.\\d{2}\\s*y$").matches(it.text.trim()) }
        val far = marks.firstOrNull { it.text.trim().startsWith("%.2f".format(hole)).not() && it.text.contains(".00") }
        val near = marks.firstOrNull { it.text.trim().startsWith("%.2f".format(hole)) }
        if (far != null && near != null) {
          val max = far.text.trim().dropLast(1).trim().toDouble()
          val k = bmp.height / 1189.0
          val px = (near.boundingBox!!.centerY() - 90 * k) - (far.boundingBox!!.centerY() + 62 * k)
          if (max - hole > 5 && px > 0) out.put("ppy", px / (max - hole))
        }
        lines.firstOrNull { it.boundingBox!!.left > bmp.width * .8 && it.boundingBox!!.top > bmp.height * .7 &&
          Regex("^\\d\\s*m$").matches(it.text.trim()) }?.let { out.put("wind", it.text.trim().take(1)) }
        web.evaluateJavascript("fill($out)", null)
      }
      .addOnCompleteListener { bmp.recycle(); busy = false }
  }

  override fun onDestroy() {
    if (::web.isInitialized) { wm.removeView(web); wm.removeView(fab); wm.removeView(line); web.destroy() }
    display?.release(); projection?.stop()
    super.onDestroy()
  }
}

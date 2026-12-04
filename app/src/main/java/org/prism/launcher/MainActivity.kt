package org.prism.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.abs

const val MP = -1
const val WC = -2
const val ACC = 0xFF4F7CFF.toInt()

class AppItem(val label: String, val pkg: String, val cn: ComponentName, val icon: Bitmap)

// карточка, которая разворачивается из иконки и сворачивается обратно
class Card(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val from = RectF()
    private val cur = RectF()
    private val dst = RectF()
    private var icon: Bitmap? = null
    private var anim: ValueAnimator? = null
    private var p = 0f

    var radius = 0f

    fun open(r: Rect, b: Bitmap, ms: Long, end: () -> Unit) {
        from.set(r); icon = b; visibility = VISIBLE
        run(0f, 1f, ms, end)
    }

    fun close(ms: Long) = run(p, 0f, ms) { reset() }

    fun hold() {
        anim?.removeAllListeners(); anim?.cancel(); p = 1f; invalidate()
    }

    fun retarget(r: Rect) {
        from.set(r); hold()
    }

    fun reset() {
        anim?.removeAllListeners(); anim?.cancel(); p = 0f; visibility = INVISIBLE
    }

    private fun run(a: Float, b: Float, ms: Long, end: () -> Unit) {
        anim?.removeAllListeners(); anim?.cancel()
        p = a
        anim = ValueAnimator.ofFloat(a, b).apply {
            duration = ms
            interpolator = PathInterpolator(.3f, 0f, .1f, 1f)
            addUpdateListener { p = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(an: android.animation.Animator) { end() }
            })
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        cur.set(
            from.left * (1 - p), from.top * (1 - p),
            from.right + (width - from.right) * p, from.bottom + (height - from.bottom) * p
        )
        paint.color = 0xFF1B1C1F.toInt()
        paint.alpha = (255 * (p * 5f).coerceAtMost(1f)).toInt()
        c.drawRoundRect(cur, radius, radius, paint)
        val b = icon ?: return
        val half = from.width() / 2f * (1f + .6f * (p * 2f).coerceAtMost(1f))
        dst.set(cur.centerX() - half, cur.centerY() - half, cur.centerX() + half, cur.centerY() + half)
        iconPaint.alpha = (255 * ((.8f - p) / .45f).coerceIn(0f, 1f)).toInt()
        c.drawBitmap(b, null, dst, iconPaint)
    }
}

fun blend(c: Int, t: Int, f: Float): Int = Color.rgb(
    (Color.red(c) * (1 - f) + Color.red(t) * f).toInt(),
    (Color.green(c) * (1 - f) + Color.green(t) * f).toInt(),
    (Color.blue(c) * (1 - f) + Color.blue(t) * f).toInt()
)

fun bg(color: Int, r: Float) = GradientDrawable().apply { setColor(color); cornerRadius = r }

@Suppress("DEPRECATION")
class MainActivity : Activity() {
    private lateinit var sp: SharedPreferences
    private var apps = listOf<AppItem>()
    private lateinit var root: FrameLayout
    private lateinit var home: FrameLayout
    private lateinit var desk: GridLayout
    private lateinit var dock: LinearLayout
    private lateinit var drawer: LinearLayout
    private lateinit var grid: GridView
    private lateinit var input: EditText
    private val ad = Ad()
    private var H = 0f
    private var open = false
    private var dragging = false
    private var x0 = 0f
    private var y0 = 0f
    private var startT = 0f
    private var vt: VelocityTracker? = null
    private lateinit var card: Card
    private var leaving = false
    private var left = false
    private val io = Executors.newSingleThreadExecutor()
    private var iconSize = 56
    private var drawerSize = 56
    private var pending: Runnable? = null
    private var page: View? = null
    private var pageName = ""
    private var preview: LinearLayout? = null
    private val closeCard = Runnable { card.close(ms()) }
    private val notOpened = Runnable { if (leaving && !left) { leaving = false; card.close(ms()) } }
    private var showLabels = true

    private val night: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun d(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lst(k: String) = (sp.getString(k, "") ?: "").split(",").filter { it.isNotEmpty() }
    private fun setLst(k: String, l: List<String>) = sp.edit().putString(k, l.joinToString(",")).apply()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        sp = getSharedPreferences("p", 0)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        else window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        window.statusBarColor = 0
        window.navigationBarColor = 0

        val txt = if (night) 0xFFE6E0E9.toInt() else 0xFF1D1B20.toInt()
        val surf = if (night) 0xCC2B2930.toInt() else 0xE6FFFFFF.toInt()
        val panel = if (night) 0xF21D1B20.toInt() else 0xF2F7F2FA.toInt()

        root = FrameLayout(this)
        home = FrameLayout(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        desk = GridLayout(this).apply { columnCount = 4; setPadding(d(8), d(8), d(8), 0) }
        dock = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(d(6), d(6), d(6), d(6))
            background = bg(if (night) 0x55000000 else 0x66FFFFFF, d(32).toFloat())
        }
        col.addView(desk, LinearLayout.LayoutParams(MP, 0, 1f))
        col.addView(dock, LinearLayout.LayoutParams(MP, WC).apply { setMargins(d(12), 0, d(12), d(12)) })
        home.addView(col, FrameLayout.LayoutParams(MP, MP))
        home.setOnLongClickListener { longMenu(); true }
        root.addView(home, FrameLayout.LayoutParams(MP, MP))

        input = EditText(this).apply {
            hint = "Поиск приложений"; setTextColor(txt); setHintTextColor(blend(txt, panel, .45f))
            isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_SEARCH
            textSize = 16f; setPadding(d(22), 0, d(22), 0)
            background = bg(if (night) 0xFF2B2930.toInt() else 0xFFE9E3EE.toInt(), d(26).toFloat())
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) { filter() }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, dd: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, dd: Int) {}
            })
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEARCH && ad.items.isNotEmpty()) { launch(ad.items[0], grid); true } else false
            }
        }
        grid = GridView(this).apply {
            numColumns = 4; adapter = ad; selector = ColorDrawable(0)
            verticalSpacing = d(4); overScrollMode = View.OVER_SCROLL_NEVER
            isFastScrollEnabled = true; clipToPadding = false; setPadding(0, d(8), 0, 0)
        }
        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            visibility = View.INVISIBLE
            val r = d(28).toFloat()
            background = GradientDrawable().apply { setColor(panel); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        }
        drawer.addView(input, LinearLayout.LayoutParams(MP, d(52)).apply { setMargins(0, 0, 0, d(4)) })
        drawer.addView(grid, LinearLayout.LayoutParams(MP, 0, 1f))
        root.addView(drawer, FrameLayout.LayoutParams(MP, MP))
        card = Card(this).apply { visibility = View.INVISIBLE }
        root.addView(card, FrameLayout.LayoutParams(MP, MP))
        setContentView(root)

        root.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val h = (b - t).toFloat()
            if (h != H) { H = h; if (!open) drawer.translationY = H; applyProgress() }
        }
        root.setOnApplyWindowInsetsListener { _, ins ->
            col.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom)
            drawer.setPadding(d(12), ins.systemWindowInsetTop + d(8), d(12), ins.systemWindowInsetBottom)
            ins
        }
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { reload() }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED); addDataScheme("package")
        })
        reload()
    }

    // ───── данные ─────
    private fun reload() {
        io.execute {
            val list = load()
            runOnUiThread { apps = list; defaultDock(); refresh(); fillPreview() }
        }
    }

    private fun load(): List<AppItem> {
        val pm = packageManager
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(q, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map {
                AppItem(it.loadLabel(pm).toString(), it.activityInfo.packageName,
                    ComponentName(it.activityInfo.packageName, it.activityInfo.name), render(it.loadIcon(pm)))
            }
            .distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
    }

    private fun defaultDock() {
        val pm = packageManager
        if (!sp.contains("dock")) {
            val probes = listOf(
                Intent(Intent.ACTION_DIAL), Intent(Intent.ACTION_VIEW, Uri.parse("sms:")),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://")), Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            )
            setLst("dock", probes.mapNotNull {
                pm.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            }.filter { p -> apps.any { it.pkg == p } }.distinct())
        }
    }

    // ───── иконки ─────
    private fun shapePath(kind: Int, s: Float): Path {
        val path = Path()
        val r = RectF(0f, 0f, s, s)
        when (kind) {
            1 -> path.addOval(r, Path.Direction.CW)
            2 -> {
                path.moveTo(s / 2, 0f)
                path.cubicTo(s * .93f, 0f, s, s * .07f, s, s / 2)
                path.cubicTo(s, s * .93f, s * .93f, s, s / 2, s)
                path.cubicTo(s * .07f, s, 0f, s * .93f, 0f, s / 2)
                path.cubicTo(0f, s * .07f, s * .07f, 0f, s / 2, 0f)
                path.close()
            }
            4 -> path.addRoundRect(r, s * .08f, s * .08f, Path.Direction.CW)
            5 -> {
                val a = s / 2
                val b = s * .12f
                path.addRoundRect(r, floatArrayOf(a, a, a, a, b, b, a, a), Path.Direction.CW)
            }
            else -> path.addRoundRect(r, s * .3f, s * .3f, Path.Direction.CW)
        }
        return path
    }

    private fun render(icon: Drawable): Bitmap {
        val s = d(80)
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val shape = sp.getInt("shape", 0)
        val mono = if (sp.getBoolean("themed", false) && Build.VERSION.SDK_INT >= 33 && icon is AdaptiveIconDrawable)
            icon.monochrome else null
        if (icon !is AdaptiveIconDrawable || (mono == null && shape == 0)) {
            icon.setBounds(0, 0, s, s)
            icon.draw(canvas)
        } else {
            val src = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val sc = Canvas(src)
            val i = -(s * .25f).toInt()
            fun layer(dr: Drawable?) {
                dr?.setBounds(i, i, s - i, s - i)
                dr?.draw(sc)
            }
            if (mono != null) {
                val acc = sp.getInt("accent", ACC)
                sc.drawColor(if (night) blend(acc, Color.BLACK, .6f) else blend(acc, Color.WHITE, .8f))
                val fg = mono.mutate()
                fg.setTint(if (night) blend(acc, Color.WHITE, .65f) else blend(acc, Color.BLACK, .55f))
                layer(fg)
            } else {
                layer(icon.background)
                layer(icon.foreground)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            canvas.drawPath(shapePath(shape, s.toFloat()), paint)
        }
        out.prepareToDraw()
        return out
    }

    private fun cell(): LinearLayout {
        val v = LinearLayout(this)
        v.orientation = LinearLayout.VERTICAL
        v.gravity = Gravity.CENTER_HORIZONTAL
        v.setPadding(d(4), d(8), d(4), d(8))
        v.addView(ImageView(this))
        v.addView(TextView(this).apply {
            textSize = 11f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
        })
        v.setOnClickListener { (v.tag as? AppItem)?.let { launch(it, v) } }
        v.setOnLongClickListener { (v.tag as? AppItem)?.let { menu(it, v) }; true }
        v.setOnTouchListener { x, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> x.animate().scaleX(.88f).scaleY(.88f).setDuration(90)
                    .setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> x.animate().scaleX(1f).scaleY(1f)
                    .setDuration(240).setInterpolator(OvershootInterpolator(2.2f)).start()
            }
            false
        }
        return v
    }

    private fun bind(v: View, a: AppItem, label: Boolean, size: Int, onWall: Boolean) {
        val g = v as LinearLayout
        val iv = g.getChildAt(0) as ImageView
        val tv = g.getChildAt(1) as TextView
        g.tag = a
        iv.setImageDrawable(BitmapDrawable(resources, a.icon))
        if (iv.layoutParams.width != d(size)) {
            iv.layoutParams = LinearLayout.LayoutParams(d(size), d(size))
            tv.layoutParams = LinearLayout.LayoutParams(d(size + 16), WC).apply { topMargin = d(4) }
        }
        tv.text = a.label
        tv.visibility = if (label) View.VISIBLE else View.GONE
        if (onWall) { tv.setTextColor(Color.WHITE); tv.setShadowLayer(5f, 0f, 1f, 0xAA000000.toInt()) }
        else tv.setTextColor(if (night) 0xFFE6E0E9.toInt() else 0xFF1D1B20.toInt())
    }

    private fun refresh() {
        val by = apps.associateBy { it.pkg }
        iconSize = sp.getInt("size", 56)
        showLabels = sp.getBoolean("labels", true)
        val cols = sp.getInt("cols", 4)
        val dcols = sp.getInt("dcols", 4)
        val wide = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
        val size = minOf(iconSize, wide / cols - 12)
        drawerSize = minOf(sp.getInt("dsize", 56), wide / dcols - 12)
        grid.numColumns = dcols
        dock.background = if (sp.getBoolean("dockBg", true))
            bg(Color.argb(sp.getInt("dockDim", 33) * 255 / 100, 0, 0, 0), d(sp.getInt("dockRadius", 32)).toFloat())
        else null
        val lab = showLabels
        desk.removeAllViews()
        desk.columnCount = cols
        for (a in lst("home").mapNotNull { by[it] }) {
            val v = cell(); bind(v, a, lab, size, true)
            desk.addView(v, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0 })
        }
        dock.removeAllViews()
        for (a in lst("dock").mapNotNull { by[it] }) {
            val v = cell(); bind(v, a, false, size, true)
            dock.addView(v, LinearLayout.LayoutParams(0, WC, 1f))
        }
        dock.visibility = if (dock.childCount == 0) View.GONE else View.VISIBLE
        filter()
    }

    private fun filter() {
        val q = input.text.toString().trim().lowercase()
        ad.items = apps.filter { q.isEmpty() || it.label.lowercase().contains(q) }
            .sortedBy { !it.label.lowercase().startsWith(q) }
        ad.notifyDataSetChanged()
    }

    inner class Ad : BaseAdapter() {
        var items = listOf<AppItem>()
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val v = cv ?: cell()
            bind(v, items[p], true, drawerSize, false)
            return v
        }
    }

    // ───── действия ─────
    private fun ms() = 42000L / sp.getInt("speed", 100)

    private fun corner(): Float {
        if (!sp.getBoolean("corners", true)) return d(12).toFloat()
        if (Build.VERSION.SDK_INT >= 31) {
            val c = root.rootWindowInsets?.getRoundedCorner(0)
            if (c != null) return c.radius.toFloat()
        }
        return d(28).toFloat()
    }

    private fun launch(a: AppItem, v: View) {
        if (leaving) return
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(a.cn)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val animated = sp.getBoolean("anim", true) && sp.getBoolean("appAnim", true)
        fun start() {
            pending = null
            try {
                val o = if (animated) ActivityOptions.makeCustomAnimation(this, android.R.anim.fade_in, 0)
                    else ActivityOptions.makeScaleUpAnimation(v, 0, 0, v.width, v.height)
                startActivity(i, o.toBundle())
                if (animated) card.postDelayed(notOpened, 2000)
            } catch (e: Exception) {
                leaving = false
                card.reset()
                Toast.makeText(this, "Не удалось запустить", Toast.LENGTH_SHORT).show()
            }
        }
        if (!animated) {
            start()
            if (open) v.postDelayed({ setOpen(false, false) }, 350)
            return
        }
        card.removeCallbacks(closeCard)
        card.removeCallbacks(notOpened)
        val iv = (v as? LinearLayout)?.getChildAt(0) ?: v
        val r = Rect()
        iv.getGlobalVisibleRect(r)
        leaving = true
        left = false
        card.radius = corner()
        card.open(r, a.icon, ms()) {
            val next = Runnable { start() }
            pending = next
            card.postDelayed(next, sp.getInt("pause", 0).toLong())
        }
    }

    // отмена открытия кнопкой «Назад» или «Домой»
    private fun cancelLaunch(): Boolean {
        if (!leaving || left) return false
        pending?.let { card.removeCallbacks(it) }
        card.removeCallbacks(notOpened)
        pending = null
        leaving = false
        card.close(ms())
        return true
    }

    override fun onStop() {
        super.onStop()
        if (!leaving) return
        left = true
        card.removeCallbacks(notOpened)
        pending?.let { card.removeCallbacks(it) }
        pending = null
        card.hold()
        if (open) {
            setOpen(false, false)
            val x = root.width / 2
            val y = root.height / 2
            card.retarget(Rect(x - d(28), y - d(28), x + d(28), y + d(28)))
        }
    }

    override fun onResume() {
        super.onResume()
        if (leaving && left) {
            leaving = false
            // ждём, пока закончится системная анимация, и только потом сворачиваем
            card.postDelayed(closeCard, sp.getInt("back", 250).toLong())
        }
    }

    private fun menu(a: AppItem, v: View) {
        val pm = PopupMenu(this, v)
        val m = pm.menu
        val placed = lst("home").contains(a.pkg) || lst("dock").contains(a.pkg)
        if (!placed) { m.add(0, 1, 0, "На рабочий стол"); m.add(0, 2, 0, "В док") } else m.add(0, 3, 0, "Убрать")
        m.add(0, 4, 0, "О приложении")
        m.add(0, 5, 0, "Удалить")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> setLst("home", lst("home") + a.pkg)
                2 -> if (lst("dock").size < 5) setLst("dock", lst("dock") + a.pkg)
                     else Toast.makeText(this, "Док заполнен", Toast.LENGTH_SHORT).show()
                3 -> { setLst("home", lst("home") - a.pkg); setLst("dock", lst("dock") - a.pkg) }
                4 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg)))
                5 -> startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)))
            }
            refresh(); true
        }
        pm.show()
    }

    private fun longMenu() {
        AlertDialog.Builder(this).setItems(arrayOf("Настройки", "Обои")) { _, w ->
            if (w == 0) showPage("main")
            else startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Обои"))
        }.show()
    }

    private val sAccent = 0xFFAFC6FF.toInt()
    private val sOnAccent = 0xFF152E60.toInt()
    private val sText = 0xFFE3E2E6.toInt()
    private val sSub = 0xFFA9ABB4.toInt()

    private fun label(t: String, size: Float, color: Int) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); typeface = Typeface.MONOSPACE
    }

    private fun section(c: LinearLayout, t: String) {
        c.addView(label(t, 13f, sAccent).apply { setPadding(d(8), d(20), 0, d(8)) })
    }

    private fun box(c: LinearLayout): LinearLayout {
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(14), d(16), d(14))
            background = bg(0xFF1E1F23.toInt(), d(18).toFloat())
        }
        c.addView(b, LinearLayout.LayoutParams(MP, WC).apply { bottomMargin = d(3) })
        return b
    }

    private fun row(c: LinearLayout, t: String, sub: String, color: Int, tap: () -> Unit) {
        val b = box(c)
        b.addView(label(t, 15f, color))
        if (sub.isNotEmpty()) b.addView(label(sub, 12f, sSub))
        b.setOnClickListener { tap() }
    }

    private fun toggle(c: LinearLayout, t: String, key: String, def: Boolean, after: () -> Unit) {
        val sw = Switch(this).apply {
            text = t; textSize = 15f; setTextColor(sText); typeface = Typeface.MONOSPACE
            isChecked = sp.getBoolean(key, def)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(sAccent, sSub))
            trackTintList = ColorStateList(states, intArrayOf(sAccent, sSub))
            setOnCheckedChangeListener { _, on -> sp.edit().putBoolean(key, on).apply(); after() }
        }
        box(c).addView(sw, LinearLayout.LayoutParams(MP, WC))
    }

    private fun slider(c: LinearLayout, t: String, key: String, lo: Int, hi: Int, def: Int, unit: String) {
        val b = box(c)
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val value = label("${sp.getInt(key, def)} $unit", 12f, sAccent).apply {
            setPadding(d(10), d(4), d(10), d(4))
            background = bg(0xFF2C3B5E.toInt(), d(12).toFloat())
        }
        head.addView(label(t, 15f, sText), LinearLayout.LayoutParams(0, WC, 1f))
        head.addView(value)
        b.addView(head)
        b.addView(SeekBar(this).apply {
            max = hi - lo
            progress = sp.getInt(key, def) - lo
            progressTintList = ColorStateList.valueOf(sAccent)
            thumbTintList = ColorStateList.valueOf(sAccent)
            setPadding(d(8), d(12), d(8), d(4))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { value.text = "${p + lo} $unit" }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    sp.edit().putInt(key, progress + lo).apply(); refresh()
                }
            })
        })
    }

    private fun chips(c: LinearLayout, t: String, names: List<String>, selected: Int, pick: (Int) -> Unit) {
        val b = box(c)
        b.addView(label(t, 15f, sText).apply { setPadding(0, 0, 0, d(8)) })
        val all = mutableListOf<TextView>()
        fun paint(sel: Int) {
            all.forEachIndexed { n, v ->
                v.setTextColor(if (n == sel) sOnAccent else sText)
                v.background = bg(if (n == sel) sAccent else 0xFF2C2E33.toInt(), d(16).toFloat())
            }
        }
        var line = LinearLayout(this)
        names.forEachIndexed { n, name ->
            if (n % 3 == 0) { line = LinearLayout(this); b.addView(line) }
            val chip = label(name, 13f, sText).apply {
                gravity = Gravity.CENTER; maxLines = 1
                setPadding(d(6), d(9), d(6), d(9))
                setOnClickListener { paint(n); pick(n) }
            }
            all.add(chip)
            line.addView(chip, LinearLayout.LayoutParams(0, WC, 1f).apply { setMargins(d(2), d(2), d(2), d(2)) })
        }
        paint(selected)
    }

    private fun fillPreview() {
        val box = preview ?: return
        box.removeAllViews()
        for (a in apps.take(5)) {
            val iv = ImageView(this)
            iv.setImageDrawable(BitmapDrawable(resources, a.icon))
            box.addView(iv, LinearLayout.LayoutParams(0, d(44), 1f))
        }
    }

    private fun confirm(question: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(question)
            .setPositiveButton("Да") { _, _ -> yes() }
            .setNegativeButton("Отмена", null).show()
    }

    private fun closePage() {
        page?.let { root.removeView(it) }
        page = null
        preview = null
        pageName = ""
    }

    private fun back() {
        if (pageName == "main") closePage() else showPage("main")
    }

    private fun showPage(name: String) {
        closePage()
        pageName = name
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(14), d(8), d(14), d(24))
        }
        c.addView(label("←", 20f, sText).apply {
            gravity = Gravity.CENTER
            background = bg(0xFF2C3B5E.toInt(), d(22).toFloat())
            setOnClickListener { back() }
        }, LinearLayout.LayoutParams(d(44), d(44)))
        val heading = when (name) {
            "icons" -> "Иконки"
            "anim" -> "Анимации"
            "home" -> "Главный экран"
            else -> "Настройки"
        }
        c.addView(label(heading, 26f, sText).apply { setPadding(d(8), d(24), 0, d(12)) })

        when (name) {
            "icons" -> {
                val pv = box(c)
                pv.orientation = LinearLayout.HORIZONTAL
                preview = pv
                fillPreview()
                section(c, "Внешний вид")
                chips(c, "Вид иконок", listOf("Оригинальные", "Тематические"), if (sp.getBoolean("themed", false)) 1 else 0) {
                    sp.edit().putBoolean("themed", it == 1).apply(); reload()
                }
                section(c, "Форма и цвет")
                chips(c, "Форма иконок", listOf("Системная", "Круг", "Сквиркл", "Скруглённый", "Квадрат", "Капля"), sp.getInt("shape", 0)) {
                    sp.edit().putInt("shape", it).apply(); reload()
                }
                val colors = intArrayOf(ACC, 0xFF6750A4.toInt(), 0xFFB3261E.toInt(), 0xFFE8710A.toInt(), 0xFF2E7D32.toInt(), 0xFFC2185B.toInt())
                chips(c, "Цвет тематических (Android 13+)", listOf("Синий", "Фиолет", "Красный", "Оранж", "Зелёный", "Розовый"),
                    colors.indexOf(sp.getInt("accent", ACC))) {
                    sp.edit().putInt("accent", colors[it]).apply(); reload()
                }
                section(c, "Размер")
                slider(c, "Размер иконок", "size", 40, 80, 56, "dp")
                slider(c, "В меню приложений", "dsize", 40, 80, 56, "dp")
                toggle(c, "Подписи под иконками", "labels", true) { refresh() }
            }
            "anim" -> {
                toggle(c, "Анимации", "anim", true) {}
                section(c, "Открытие и закрытие приложений")
                toggle(c, "Анимация открытия и закрытия", "appAnim", true) {}
                slider(c, "Скорость анимации", "speed", 50, 200, 100, "%")
                slider(c, "Пауза перед открытием", "pause", 0, 1000, 0, "мс")
                slider(c, "Пауза перед сворачиванием", "back", 0, 600, 250, "мс")
                toggle(c, "Углы окна как у экрана", "corners", true) {}
            }
            "home" -> {
                section(c, "Сетка")
                chips(c, "Колонок на главном экране", listOf("4", "5", "6"), sp.getInt("cols", 4) - 4) {
                    sp.edit().putInt("cols", it + 4).apply(); refresh()
                }
                chips(c, "Колонок в списке приложений", listOf("4", "5", "6"), sp.getInt("dcols", 4) - 4) {
                    sp.edit().putInt("dcols", it + 4).apply(); refresh()
                }
                section(c, "Док")
                toggle(c, "Фон дока", "dockBg", true) { refresh() }
                slider(c, "Затемнение дока", "dockDim", 0, 80, 33, "%")
                slider(c, "Скругление углов", "dockRadius", 0, 40, 32, "dp")
                section(c, "Сброс")
                row(c, "Сбросить док", "Вернуть иконки дока к исходным", 0xFFFFB4AB.toInt()) {
                    confirm("Сбросить док?") { sp.edit().remove("dock").apply(); reload() }
                }
                row(c, "Очистить главный экран", "Убрать все иконки с рабочего стола", 0xFFFFB4AB.toInt()) {
                    confirm("Очистить главный экран?") { setLst("home", emptyList()); refresh() }
                }
            }
            else -> {
                row(c, "Иконки", "Вид, форма, цвет и размер", sText) { showPage("icons") }
                row(c, "Анимации", "Скорость, паузы, углы", sText) { showPage("anim") }
                row(c, "Главный экран", "Сетка и док", sText) { showPage("home") }
                row(c, "Обои", "Выбрать картинку", sText) {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Обои"))
                }
            }
        }

        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF121316.toInt())
            isClickable = true
            clipToPadding = false
            val ins = root.rootWindowInsets
            setPadding(0, ins?.systemWindowInsetTop ?: 0, 0, ins?.systemWindowInsetBottom ?: 0)
            addView(c)
        }
        page = scroll
        root.addView(scroll, root.indexOfChild(card), FrameLayout.LayoutParams(MP, MP))
    }

    private fun kb(show: Boolean) {
        val im = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        if (show) im.showSoftInput(input, 0) else im.hideSoftInputFromWindow(input.windowToken, 0)
    }

    // ───── шторка и анимации ─────
    private fun applyProgress() {
        if (H <= 0f) return
        val p = 1f - (drawer.translationY / H).coerceIn(0f, 1f)
        home.alpha = 1f - p
        home.scaleX = 1f - .08f * p
        home.scaleY = 1f - .08f * p
        val layer = if (p > 0f && p < 1f) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (home.layerType != layer) home.setLayerType(layer, null)
        home.visibility = if (p >= 1f) View.INVISIBLE else View.VISIBLE
        drawer.visibility = if (p <= 0f) View.INVISIBLE else View.VISIBLE
    }

    private fun setOpen(o: Boolean, anim: Boolean = true) {
        open = o
        if (!o) { input.setText(""); kb(false); grid.setSelection(0) }
        val t = if (o) 0f else H
        if (anim && sp.getBoolean("anim", true)) {
            drawer.visibility = View.VISIBLE
            drawer.animate().translationY(t).setDuration(350)
                .setInterpolator(PathInterpolator(.05f, .7f, .1f, 1f)).setUpdateListener { applyProgress() }.start()
        } else {
            drawer.animate().cancel(); drawer.translationY = t; applyProgress()
        }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (page != null) return super.dispatchTouchEvent(e)
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            x0 = e.rawX; y0 = e.rawY; dragging = false
            vt?.recycle(); vt = VelocityTracker.obtain()
        }
        vt?.addMovement(e)
        if (e.actionMasked == MotionEvent.ACTION_MOVE && !dragging) {
            val dy = e.rawY - y0; val dx = e.rawX - x0
            if (abs(dy) > slop && abs(dy) > abs(dx) * 1.2f) {
                val up = !open && dy < 0
                val down = open && dy > 0 && !grid.canScrollVertically(-1)
                if (up || down) {
                    dragging = true
                    val c = MotionEvent.obtain(e); c.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(c); c.recycle()
                    drawer.animate().cancel(); startT = drawer.translationY; y0 = e.rawY
                    drawer.visibility = View.VISIBLE
                }
            }
        }
        if (dragging) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    drawer.translationY = (startT + (e.rawY - y0)).coerceIn(0f, H); applyProgress()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.computeCurrentVelocity(1000)
                    val v = vt?.yVelocity ?: 0f
                    setOpen(if (v < -700f) true else if (v > 700f) false else drawer.translationY < H / 2f)
                    dragging = false
                }
            }
            return true
        }
        return super.dispatchTouchEvent(e)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (cancelLaunch()) return
        if (page != null) back() else if (open) setOpen(false)
    }

    override fun onNewIntent(i: Intent?) {
        super.onNewIntent(i)
        cancelLaunch()
        closePage()
        if (open) setOpen(false)
    }
}

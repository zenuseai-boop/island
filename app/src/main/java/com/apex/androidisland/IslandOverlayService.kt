package com.apex.androidisland

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ServiceCompat
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Dynamic Island Foreground Overlay Service incorporating all 4 requested fixes:
 * 1. Continuous velocity-preserving spring physics synced smoothly with StepSliderView
 * 2. Compact sleek Volume Island (188x34dp) with live scrubbing
 * 3. Two-Way Drag & Drop Clipboard Island (drag text/images IN to save, drag OUT with fallback)
 * 4. Staggered sequential blur-in Notification animation + Universal Corner Radius on all boxes
 */
class IslandOverlayService : Service() {

    private enum class Mode { HIDDEN, NOTIF_COMPACT, NOTIF_EXP, VOLUME, CLIPBOARD }

    private lateinit var wm: WindowManager
    private lateinit var audioManager: AudioManager
    private lateinit var clipboardManager: ClipboardManager
    private lateinit var config: IslandConfig

    private val handler = Handler(Looper.getMainLooper())
    private val density by lazy { resources.displayMetrics.density }
    private fun dp(v: Float): Float = v * density
    private fun dpInt(v: Float): Int = (v * density).roundToInt()

    private var rootPill: FrameLayout? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var pillBg = GradientDrawable().apply { setColor(Color.BLACK) }

    // Views inside the Island
    private lateinit var vNotifCompact: LinearLayout
    private lateinit var vNotifExp: LinearLayout
    private lateinit var vVolume: FrameLayout
    private lateinit var vClipboard: LinearLayout

    // Notification widgets (for staggered blur sequence)
    private lateinit var ncAvatar: ImageView
    private lateinit var ncName: TextView
    private lateinit var ncDot: View

    private lateinit var neAvatar: ImageView
    private lateinit var neBadge: TextView
    private lateinit var neSender: TextView
    private lateinit var neMsg: TextView
    private lateinit var neMeta: LinearLayout
    private lateinit var neTime: TextView
    private lateinit var neDot: View

    // Volume widgets
    private lateinit var volTrack: FrameLayout
    private lateinit var volFill: View
    private lateinit var volIcon: TextView
    private val volTrackBg = GradientDrawable().apply { setColor(Color.parseColor("#2C2C2C")) }
    private var volumePct = 56

    // Clipboard widgets
    private lateinit var cbCount: TextView
    private lateinit var cbCardsRow: LinearLayout
    private lateinit var cbDropOverlay: FrameLayout

    // Continuous spring state
    private var mode = Mode.HIDDEN
    private var curW = 24f; private var curH = 24f; private var curR = 12f; private var curA = 0f
    private var velW = 0f;  private var velH = 0f;  private var velR = 0f;  private var velA = 0f
    private var tgtW = 24f; private var tgtH = 24f; private var tgtR = 12f; private var tgtA = 0f
    private var springRunning = false
    private var lastNs = 0L

    private val autoHideRunnable = Runnable { go(Mode.HIDDEN) }

    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        val clip = clipboardManager.primaryClip ?: return@OnPrimaryClipChangedListener
        if (clip.itemCount > 0) {
            val item = clip.getItemAt(0)
            val uri = item.uri
            val text = item.coerceToText(this)?.toString()?.trim().orEmpty()
            if (uri != null && contentResolver.getType(uri)?.startsWith("image/") == true) {
                ClipboardStore.addFront(ClipItem(type = ClipType.PHOTO, content = uri.lastPathSegment ?: "Photo", label = "Photo", imageUri = uri))
            } else if (text.isNotEmpty()) {
                val type = if (text.startsWith("http://") || text.startsWith("https://")) ClipType.LINK else ClipType.TEXT
                ClipboardStore.addFront(ClipItem(type = type, content = text))
            }
        }
    }

    private val storeListener: () -> Unit = {
        handler.post { renderClipboardCards() }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        config = IslandConfig.load(this)
        syncVolumeFromSystem()
        startAsForeground()
        if (Settings.canDrawOverlays(this)) {
            setupOverlay()
        }
        clipboardManager.addPrimaryClipChangedListener(clipChangedListener)
        ClipboardStore.addListener(storeListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        clipboardManager.removePrimaryClipChangedListener(clipChangedListener)
        ClipboardStore.removeListener(storeListener)
        rootPill?.let { runCatching { wm.removeView(it) } }
        rootPill = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (rootPill == null && Settings.canDrawOverlays(this)) {
            setupOverlay()
        }
        when (intent?.action) {
            ACTION_CONFIG_UPDATED -> {
                config = IslandConfig.load(this)
                if (mode != Mode.HIDDEN) {
                    applyTarget(mode)
                    ensureSpring()
                    renderClipboardCards()
                }
            }
            ACTION_SHOW_NOTIF -> {
                val app = intent.getStringExtra(EXTRA_APP) ?: "Telegram"
                val sender = intent.getStringExtra(EXTRA_SENDER) ?: "Zayar Lin"
                val msg = intent.getStringExtra(EXTRA_MESSAGE) ?: ""
                val avatar = intent.getByteArrayExtra(EXTRA_AVATAR)
                showNotification(app, sender, msg, avatar)
            }
            ACTION_STEP_VOLUME -> {
                val delta = intent.getIntExtra(EXTRA_VOL_DELTA, 0)
                changeVolumeBy(delta)
            }
            ACTION_TOGGLE_CLIPBOARD -> {
                if (mode == Mode.CLIPBOARD) go(Mode.HIDDEN)
                else {
                    renderClipboardCards()
                    go(Mode.CLIPBOARD, autoHide = false)
                }
            }
        }
        return START_STICKY
    }

    private fun startAsForeground() {
        val chId = "android_island_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(chId, "AndroidIsland Overlay", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
        val n = Notification.Builder(this, chId)
            .setContentTitle("AndroidIsland Active")
            .setContentText("Dynamic Island overlay is running")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, 101, n, fgsType)
    }

    private fun setupOverlay() {
        val pill = FrameLayout(this).apply {
            background = pillBg
            clipToOutline = true
            elevation = dp(12f)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = dp(curR).coerceIn(0f, min(view.width, view.height) / 2f)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
        }

        // Fix #3: Accept incoming Android Drag & Drop (images/text dragged UP into the top Island!)
        pill.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    if (mode != Mode.CLIPBOARD) {
                        renderClipboardCards()
                        go(Mode.CLIPBOARD, autoHide = false)
                    }
                    cbDropOverlay.visibility = View.VISIBLE
                    true
                }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                    cbDropOverlay.visibility = View.GONE
                    true
                }
                DragEvent.ACTION_DROP -> {
                    cbDropOverlay.visibility = View.GONE
                    handleIncomingDrop(event.clipData)
                    true
                }
                else -> false
            }
        }

        buildNotifCompactView()
        buildNotifExpandedView()
        buildVolumeView()
        buildClipboardView()

        pill.addView(vNotifCompact)
        pill.addView(vNotifExp)
        pill.addView(vVolume)
        pill.addView(vClipboard)

        val params = WindowManager.LayoutParams(
            dpInt(24f),
            dpInt(24f),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = dpInt(config.xDp.toFloat())
            y = dpInt(config.yDp.toFloat())
        }

        wm.addView(pill, params)
        rootPill = pill
        pillParams = params
        paintPill()
    }

    private fun buildNotifCompactView() {
        vNotifCompact = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(8f), 0, dpInt(12f), 0)
            visibility = View.GONE
            setOnClickListener { go(Mode.NOTIF_EXP, autoHide = true, replaySeq = true) }
        }
        ncAvatar = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dpInt(22f), dpInt(22f))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#3B82F6")) }
            clipToOutline = true
        }
        ncName = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dpInt(8f)
                marginEnd = dpInt(8f)
            }
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        ncDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dpInt(6f), dpInt(6f))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#3B82F6")) }
        }
        vNotifCompact.addView(ncAvatar)
        vNotifCompact.addView(ncName)
        vNotifCompact.addView(ncDot)
    }

    private fun buildNotifExpandedView() {
        vNotifExp = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(14f), dpInt(10f), dpInt(16f), dpInt(10f))
            visibility = View.GONE
            setOnClickListener { go(Mode.HIDDEN) }
        }

        val avatarBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dpInt(46f), dpInt(46f))
        }
        neAvatar = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dpInt(42f), dpInt(42f), Gravity.CENTER)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#2563EB")) }
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
        }
        neBadge = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dpInt(19f), dpInt(19f), Gravity.END or Gravity.BOTTOM)
            gravity = Gravity.CENTER
            textSize = 9f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                cornerRadius = dp(6f)
                setColor(Color.parseColor("#2AABEE"))
                setStroke(dpInt(2f), Color.BLACK)
            }
        }
        avatarBox.addView(neAvatar)
        avatarBox.addView(neBadge)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dpInt(12f)
                marginEnd = dpInt(8f)
            }
        }
        neSender = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        neMsg = TextView(this).apply {
            setTextColor(Color.parseColor("#D4D4D8"))
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        body.addView(neSender)
        body.addView(neMsg)

        neMeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        neTime = TextView(this).apply {
            text = "now"
            textSize = 11f
            setTextColor(Color.parseColor("#8E8E93"))
        }
        neDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dpInt(7f), dpInt(7f)).apply { topMargin = dpInt(6f) }
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#3B82F6")) }
        }
        neMeta.addView(neTime)
        neMeta.addView(neDot)

        vNotifExp.addView(avatarBox)
        vNotifExp.addView(body)
        vNotifExp.addView(neMeta)
    }

    /**
     * Fix #4: Sequential Blur-In Notification Choreography
     * Avatar -> App Badge -> Sender Name -> Message -> Time & Dot
     */
    private fun playNotifBlurSequence(expanded: Boolean) {
        val scale = config.sequenceDurationScale
        val interp = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        val targets: List<Pair<View, Long>> = if (expanded) {
            listOf(
                neAvatar to (60L * scale).toLong(),
                neBadge to (150L * scale).toLong(),
                neSender to (220L * scale).toLong(),
                neMsg to (320L * scale).toLong(),
                neMeta to (400L * scale).toLong()
            )
        } else {
            listOf(
                ncAvatar to (50L * scale).toLong(),
                ncName to (140L * scale).toLong(),
                ncDot to (220L * scale).toLong()
            )
        }

        targets.forEach { (view, delayMs) ->
            view.alpha = 0f
            view.translationY = dp(7f)
            view.scaleX = 0.92f
            view.scaleY = 0.92f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                view.setRenderEffect(RenderEffect.createBlurEffect(18f, 18f, Shader.TileMode.CLAMP))
            }

            val dur = (360L * scale).toLong()
            val set = AnimatorSet().apply {
                startDelay = delayMs
                duration = dur
                interpolator = interp
                playTogether(
                    ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f),
                    ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, dp(7f), 0f),
                    ObjectAnimator.ofFloat(view, View.SCALE_X, 0.92f, 1f),
                    ObjectAnimator.ofFloat(view, View.SCALE_Y, 0.92f, 1f)
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ValueAnimator.ofFloat(18f, 0f).apply {
                    startDelay = delayMs
                    duration = dur
                    interpolator = interp
                    addUpdateListener { anim ->
                        val r = anim.animatedValue as Float
                        if (r <= 0.4f) view.setRenderEffect(null)
                        else view.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
                    }
                    start()
                }
            }
            set.start()
        }
    }

    private fun buildVolumeView() {
        vVolume = FrameLayout(this).apply {
            setPadding(dpInt(4f), dpInt(4f), dpInt(4f), dpInt(4f))
            visibility = View.GONE
        }
        volTrack = FrameLayout(this).apply {
            background = volTrackBg
            clipToOutline = true
        }
        volFill = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(dpInt(90f), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START)
            setBackgroundColor(Color.parseColor("#F5F5F5"))
        }
        volIcon = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            ).apply { marginStart = dpInt(9f) }
            text = "🔊"
            textSize = 12f
        }
        volTrack.addView(volFill)
        volTrack.addView(volIcon)

        volTrack.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val ratio = (ev.x / v.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    setVolumePercent((ratio * 100f).roundToInt(), applySystem = true)
                    handler.removeCallbacks(autoHideRunnable)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    scheduleHide(2200L)
                    true
                }
                else -> false
            }
        }
        vVolume.addView(volTrack)
    }

    private fun syncVolumeFromSystem() {
        val maxV = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curV = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        volumePct = ((curV.toFloat() / maxV) * 100f).roundToInt()
    }

    private fun changeVolumeBy(delta: Int) {
        setVolumePercent((volumePct + delta).coerceIn(0, 100), applySystem = true)
        if (mode != Mode.VOLUME) go(Mode.VOLUME)
        else scheduleHide(2400L)
    }

    private fun setVolumePercent(pct: Int, applySystem: Boolean) {
        volumePct = pct.coerceIn(0, 100)
        if (applySystem) {
            val maxV = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val targetV = ((volumePct / 100f) * maxV).roundToInt()
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetV, 0)
        }
        volIcon.text = when {
            volumePct == 0 -> "🔇"
            volumePct < 45 -> "🔉"
            else -> "🔊"
        }
        val trackW = volTrack.width.takeIf { it > 0 } ?: dpInt(180f)
        volFill.layoutParams = (volFill.layoutParams as FrameLayout.LayoutParams).apply {
            width = (trackW * (volumePct / 100f)).roundToInt()
        }
    }

    private fun buildClipboardView() {
        vClipboard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpInt(13f), dpInt(12f), dpInt(13f), dpInt(10f))
            visibility = View.GONE
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "Clipboard"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        cbCount = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#8E8E93"))
            setPadding(dpInt(6f), 0, 0, 0)
        }
        val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        val clearBtn = TextView(this).apply {
            text = "Clear All"
            textSize = 11f
            setTextColor(Color.parseColor("#D4D4D8"))
            setPadding(dpInt(10f), dpInt(4f), dpInt(10f), dpInt(4f))
            background = GradientDrawable().apply { cornerRadius = dp(99f); setColor(Color.parseColor("#1C1C1E")) }
            setOnClickListener { ClipboardStore.clear() }
        }
        head.addView(title)
        head.addView(cbCount)
        head.addView(spacer)
        head.addView(clearBtn)

        val cardsContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dpInt(8f)
                bottomMargin = dpInt(8f)
            }
        }
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        cbCardsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scroll.addView(cbCardsRow)

        cbDropOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(14f)
                setColor(Color.argb(72, 37, 99, 235))
                setStroke(dpInt(1.5f), Color.parseColor("#60A5FA"))
            }
            addView(TextView(this@IslandOverlayService).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                text = "Drop to save to Clipboard"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            })
        }
        cardsContainer.addView(scroll)
        cardsContainer.addView(cbDropOverlay)

        val pasteBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            text = "Tap to Paste"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dpInt(16f), dpInt(5f), dpInt(16f), dpInt(5f))
            background = GradientDrawable().apply { cornerRadius = dp(99f); setColor(Color.parseColor("#1C1C1E")) }
            setOnClickListener {
                val item = ClipboardStore.selectedOrFirst() ?: return@setOnClickListener
                deliverFallback(item)
            }
        }

        vClipboard.addView(head)
        vClipboard.addView(cardsContainer)
        vClipboard.addView(pasteBtn)
    }

    private fun renderClipboardCards() {
        val items = ClipboardStore.all()
        cbCount.text = "· ${items.size} item${if (items.size == 1) "" else "s"}"
        cbCardsRow.removeAllViews()

        val cardRadius = dp((config.cornerRadiusDp * 0.52f).coerceIn(4f, 16f))

        if (items.isEmpty()) {
            cbCardsRow.addView(TextView(this).apply {
                text = "Clipboard empty — drag photo or text up here"
                textSize = 11.5f
                setTextColor(Color.parseColor("#71717A"))
                setPadding(dpInt(12f), dpInt(24f), dpInt(12f), dpInt(24f))
            })
            return
        }

        items.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(dpInt(92f), dpInt(96f)).apply {
                    marginEnd = dpInt(7f)
                }
                setPadding(dpInt(8f), dpInt(8f), dpInt(8f), dpInt(8f))
                background = GradientDrawable().apply {
                    cornerRadius = cardRadius
                    setColor(Color.parseColor("#151517"))
                    val strokeColor = if (item.id == ClipboardStore.selectedId) "#60A5FA" else "#2A2A2C"
                    setStroke(dpInt(1f), Color.parseColor(strokeColor))
                }
            }
            val label = TextView(this).apply {
                text = if (item.type == ClipType.PHOTO) "🖼 ${item.content}" else item.content
                textSize = 10.5f
                setTextColor(Color.parseColor("#E4E4E7"))
                maxLines = 4
                ellipsize = TextUtils.TruncateAt.END
            }
            card.addView(label)

            card.setOnClickListener {
                ClipboardStore.select(item.id)
                renderClipboardCards()
            }
            card.setOnLongClickListener { v ->
                startOutboundDrag(v, item)
                true
            }
            cbCardsRow.addView(card)
        }
    }

    private fun handleIncomingDrop(clipData: ClipData?) {
        if (clipData == null || clipData.itemCount == 0) return
        val item = clipData.getItemAt(0)
        val uri = item.uri
        val text = item.coerceToText(this)?.toString()?.trim().orEmpty()
        when {
            uri != null -> {
                ClipboardStore.addFront(ClipItem(type = ClipType.PHOTO, content = uri.lastPathSegment ?: "Dropped_Photo", label = "Photo", imageUri = uri))
                Toast.makeText(this, "Photo saved to Clipboard Island", Toast.LENGTH_SHORT).show()
            }
            text.isNotEmpty() -> {
                val type = if (text.startsWith("http://") || text.startsWith("https://")) ClipType.LINK else ClipType.TEXT
                ClipboardStore.addFront(ClipItem(type = type, content = text))
                Toast.makeText(this, "Saved to Clipboard Island", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startOutboundDrag(source: View, item: ClipItem) {
        val clip = if (item.type == ClipType.PHOTO && item.imageUri != null) {
            ClipData.newUri(contentResolver, item.content, item.imageUri)
        } else {
            ClipData.newPlainText("AndroidIsland", item.content)
        }
        val flags = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ
        source.setOnDragListener { _, ev ->
            if (ev.action == DragEvent.ACTION_DRAG_ENDED && !ev.result) {
                deliverFallback(item)
            }
            true
        }
        source.startDragAndDrop(clip, View.DragShadowBuilder(source), item, flags)
    }

    private fun deliverFallback(item: ClipItem) {
        if (item.type == ClipType.PHOTO && item.imageUri != null) {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, item.imageUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(Intent.createChooser(shareIntent, "Share Photo").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            val pasted = IslandAccessibilityService.instance?.pasteTextFallback(item.content) == true
            val msg = if (pasted) "Auto-Pasted via Accessibility" else "Copied to Clipboard"
            if (!pasted) {
                clipboardManager.setPrimaryClip(ClipData.newPlainText("AndroidIsland", item.content))
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showNotification(app: String, sender: String, msg: String, avatarBytes: ByteArray?) {
        ncName.text = sender
        neSender.text = sender
        neMsg.text = msg
        neBadge.text = app.take(1).uppercase()
        if (avatarBytes != null) {
            val bmp = BitmapFactory.decodeByteArray(avatarBytes, 0, avatarBytes.size)
            ncAvatar.setImageBitmap(bmp)
            neAvatar.setImageBitmap(bmp)
        } else {
            ncAvatar.setImageDrawable(null)
            neAvatar.setImageDrawable(null)
        }
        go(Mode.NOTIF_EXP, autoHide = true, replaySeq = true)
    }

    private fun applyTarget(m: Mode) {
        val rCfg = config.cornerRadiusDp.toFloat()
        when (m) {
            Mode.NOTIF_COMPACT -> {
                tgtW = config.compactWidthDp.toFloat()
                tgtH = config.compactHeightDp.toFloat()
                tgtR = min(rCfg, tgtH / 2f)
                tgtA = 1f
            }
            Mode.NOTIF_EXP -> {
                tgtW = 298f
                tgtH = 76f
                tgtR = min(rCfg, 38f)
                tgtA = 1f
            }
            Mode.VOLUME -> {
                tgtW = 188f
                tgtH = 34f
                tgtR = min(rCfg, 17f)
                tgtA = 1f
            }
            Mode.CLIPBOARD -> {
                tgtW = 300f
                tgtH = 196f
                tgtR = min(rCfg, 38f)
                tgtA = 1f
            }
            Mode.HIDDEN -> {
                tgtW = 24f
                tgtH = 24f
                tgtR = min(rCfg, 12f)
                tgtA = 0f
            }
        }
    }

    private fun go(next: Mode, autoHide: Boolean = true, replaySeq: Boolean = false) {
        handler.removeCallbacks(autoHideRunnable)
        val prev = mode
        mode = next
        applyTarget(next)

        vNotifCompact.visibility = if (next == Mode.NOTIF_COMPACT) View.VISIBLE else View.GONE
        vNotifExp.visibility = if (next == Mode.NOTIF_EXP) View.VISIBLE else View.GONE
        vVolume.visibility = if (next == Mode.VOLUME) View.VISIBLE else View.GONE
        vClipboard.visibility = if (next == Mode.CLIPBOARD) View.VISIBLE else View.GONE

        if ((next == Mode.NOTIF_EXP || next == Mode.NOTIF_COMPACT) && (prev != next || replaySeq)) {
            playNotifBlurSequence(expanded = next == Mode.NOTIF_EXP)
        }
        if (next == Mode.VOLUME) {
            setVolumePercent(volumePct, applySystem = false)
        }

        ensureSpring()

        if (next != Mode.HIDDEN && autoHide) {
            scheduleHide(if (next == Mode.VOLUME) 2400L else config.displaySecs * 1000L)
        }
    }

    private fun scheduleHide(delayMs: Long) {
        handler.removeCallbacks(autoHideRunnable)
        if (mode == Mode.CLIPBOARD) return
        handler.postDelayed(autoHideRunnable, delayMs)
    }

    private val springStep = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = ((now - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
            lastNs = now

            val k = config.stiffness
            val c = 2f * config.dampingRatio * sqrt(k)
            val sub = max(1, ceil(dt / 0.004f).toInt())
            val h = dt / sub

            for (i in 0 until sub) {
                velW += (-k * (curW - tgtW) - c * velW) * h; curW += velW * h
                velH += (-k * (curH - tgtH) - c * velH) * h; curH += velH * h
                velR += (-k * (curR - tgtR) - c * velR) * h; curR += velR * h
                velA += (-k * (curA - tgtA) - c * velA) * h; curA += velA * h
            }
            paintPill()

            val settled = abs(curW - tgtW) < 0.15f && abs(velW) < 0.4f
                && abs(curH - tgtH) < 0.15f && abs(velH) < 0.4f
                && abs(curR - tgtR) < 0.15f && abs(velR) < 0.4f
                && abs(curA - tgtA) < 0.004f && abs(velA) < 0.01f

            if (!settled) {
                rootPill?.postOnAnimation(this)
            } else {
                curW = tgtW; curH = tgtH; curR = tgtR; curA = tgtA
                velW = 0f; velH = 0f; velR = 0f; velA = 0f
                springRunning = false
                paintPill()
            }
        }
    }

    private fun ensureSpring() {
        if (springRunning) return
        springRunning = true
        lastNs = System.nanoTime()
        rootPill?.postOnAnimation(springStep)
    }

    private fun paintPill() {
        val pill = rootPill ?: return
        val lp = pillParams ?: return
        val safeW = max(1f, curW)
        val safeH = max(1f, curH)
        val safeR = curR.coerceIn(0f, min(safeW, safeH) / 2f)

        lp.width = dpInt(safeW)
        lp.height = dpInt(safeH)
        lp.x = dpInt(config.xDp.toFloat())
        lp.y = dpInt(config.yDp.toFloat())

        pillBg.cornerRadius = dp(safeR)
        volTrackBg.cornerRadius = dp(max(2f, safeR - 4f))
        pill.alpha = curA.coerceIn(0f, 1f)
        pill.invalidateOutline()
        runCatching { wm.updateViewLayout(pill, lp) }
    }

    companion object {
        const val ACTION_CONFIG_UPDATED = "com.apex.androidisland.CONFIG_UPDATED"
        const val ACTION_SHOW_NOTIF = "com.apex.androidisland.SHOW_NOTIF"
        const val ACTION_STEP_VOLUME = "com.apex.androidisland.STEP_VOLUME"
        const val ACTION_TOGGLE_CLIPBOARD = "com.apex.androidisland.TOGGLE_CLIPBOARD"

        const val EXTRA_APP = "extra_app"
        const val EXTRA_SENDER = "extra_sender"
        const val EXTRA_MESSAGE = "extra_msg"
        const val EXTRA_AVATAR = "extra_avatar"
        const val EXTRA_VOL_DELTA = "extra_vol_delta"

        fun stepVolume(ctx: Context, delta: Int) {
            ctx.startForegroundService(Intent(ctx, IslandOverlayService::class.java).apply {
                action = ACTION_STEP_VOLUME
                putExtra(EXTRA_VOL_DELTA, delta)
            })
        }
    }
}

package com.verity.assistant

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.*
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.*
import android.widget.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread
import kotlin.math.abs

class FloatingVerityService : Service() {

    companion object {
        @Volatile
        var isRunning = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var mascotView: ImageView
    private lateinit var mascotParams: WindowManager.LayoutParams

    private var bubbleView: TextView? = null
    private var menuView: LinearLayout? = null

    private var torchOn = false
    private var autoTalkEnabled = true
    private var initialX = 0
    private var initialY = 0
    private var touchX = 0f
    private var touchY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var velX = 0f
    private var velY = 0f
    private var isDragging = false

    private val handler = Handler(Looper.getMainLooper())
    private var talkAnimRunnable: Runnable? = null
    private var physicsRunnable: Runnable? = null
    private var hideBubbleRunnable: Runnable? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lowBatteryWarned = false

    private val tapPhrases = listOf(
        "Привет! Я Верити, чем помочь?",
        "Напиши мне в поле ниже, я отвечу!",
        "Могу нарисовать котика, сыграть в шахматы или пройти osu!!",
        "Двигай меня или подбрось вверх!",
        "Я вижу экран, если включены спец. возможности ✨"
    )
    private val idlePhrases = listOf(
        "Скучновато... Нажми на меня!",
        "Всё под контролем! 😎",
        "Пора сделать перерыв и попить воды 💧",
        "Подбрось меня вверх — у меня есть физика!"
    )

    private val idleTalkRunnable = object : Runnable {
        override fun run() {
            if (autoTalkEnabled && menuView == null) {
                speak(idlePhrases.random())
            }
            handler.postDelayed(this, (28000L..48000L).random())
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startForegroundNotification()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val prefs = getSharedPreferences("verity_prefs", MODE_PRIVATE)
        autoTalkEnabled = prefs.getBoolean("auto_talk_enabled", true)
        val sizeDp = prefs.getInt("mascot_size_dp", 68)
        val sizePx = (sizeDp * resources.displayMetrics.density).toInt()

        mascotParams = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 260
        }

        mascotView = ImageView(this).apply {
            setImageResource(R.drawable.verity_mascot)
            setOnTouchListener { _, event -> handleTouch(event) }
        }

        windowManager.addView(mascotView, mascotParams)
        initTts()
        if (autoTalkEnabled) {
            speak("Привет! Я Верити — теперь умею многошаговые задачи и шахматы!", 3800L)
        }
        handler.postDelayed(idleTalkRunnable, 28000L)
        handler.postDelayed(batteryMonitorRunnable, 15000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("verity_prefs", MODE_PRIVATE)
        autoTalkEnabled = prefs.getBoolean("auto_talk_enabled", true)
        val sizeDp = prefs.getInt("mascot_size_dp", 68)
        val sizePx = (sizeDp * resources.displayMetrics.density).toInt()
        if (::mascotView.isInitialized) {
            mascotParams.width = sizePx
            mascotParams.height = sizePx
            try { windowManager.updateViewLayout(mascotView, mascotParams) } catch (_: Exception) {}
        }
        return START_STICKY
    }

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                stopPhysics()
                initialX = mascotParams.x
                initialY = mascotParams.y
                touchX = event.rawX
                touchY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                velX = 0f
                velY = 0f
                isDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - touchX).toInt()
                val dy = (event.rawY - touchY).toInt()
                if (abs(dx) > 8 || abs(dy) > 8) {
                    isDragging = true
                    closeMenu()
                    hideSpeechBubble()
                }
                velX = event.rawX - lastRawX
                velY = event.rawY - lastRawY
                lastRawX = event.rawX
                lastRawY = event.rawY

                mascotParams.x = initialX + dx
                mascotParams.y = initialY + dy
                windowManager.updateViewLayout(mascotView, mascotParams)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!isDragging) {
                    if (autoTalkEnabled) {
                        speak(tapPhrases.random())
                    }
                    toggleMenu()
                } else {
                    val dm = resources.displayMetrics
                    val nearEdge = mascotParams.x < 60 || mascotParams.x > dm.widthPixels - mascotParams.width - 60
                    if (abs(velY) > 6f || nearEdge) {
                        startPhysicsDrop(velX * 0.9f, velY * 0.9f)
                    }
                }
                return true
            }
        }
        return false
    }

    private fun startPhysicsDrop(startVx: Float, startVy: Float) {
        stopPhysics()
        val dm = resources.displayMetrics
        val maxX = (dm.widthPixels - mascotParams.width).coerceAtLeast(0)
        val maxY = (dm.heightPixels - mascotParams.height - 80).coerceAtLeast(0)
        var vx = startVx
        var vy = startVy
        val gravity = 2.6f

        val runnable = object : Runnable {
            override fun run() {
                vy += gravity
                vx *= 0.95f
                var nx = mascotParams.x + vx.toInt()
                var ny = mascotParams.y + vy.toInt()

                if (nx < 0) {
                    nx = 0
                    vx = -vx * 0.6f
                } else if (nx > maxX) {
                    nx = maxX
                    vx = -vx * 0.6f
                }

                if (ny >= maxY) {
                    ny = maxY
                    if (abs(vy) > 7f) {
                        vy = -vy * 0.52f
                    } else {
                        mascotParams.x = nx
                        mascotParams.y = ny
                        try { windowManager.updateViewLayout(mascotView, mascotParams) } catch (_: Exception) {}
                        physicsRunnable = null
                        return
                    }
                } else if (ny < 40) {
                    ny = 40
                    vy = -vy * 0.5f
                }

                mascotParams.x = nx
                mascotParams.y = ny
                try { windowManager.updateViewLayout(mascotView, mascotParams) } catch (_: Exception) {}
                handler.postDelayed(this, 16L)
            }
        }
        physicsRunnable = runnable
        handler.post(runnable)
    }

    private fun stopPhysics() {
        physicsRunnable?.let { handler.removeCallbacks(it) }
        physicsRunnable = null
    }

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("ru", "RU")
                ttsReady = true
            }
        }
    }

    private val batteryMonitorRunnable = object : Runnable {
        override fun run() {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val charging = bm.isCharging
            if (pct in 1..15 && !charging && !lowBatteryWarned) {
                lowBatteryWarned = true
                if (autoTalkEnabled) {
                    speak("Внимание! Осталось всего $pct% заряда! Пора подключить зарядку 🔋", 5000L)
                }
            } else if (pct > 20 || charging) {
                lowBatteryWarned = false
            }
            handler.postDelayed(this, 60000L)
        }
    }

    private fun getDeviceTelemetry(): String {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = if (bm.isCharging) "заряжается" else "от батареи"

        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val freeRamMb = memInfo.availMem / (1024 * 1024)
        val totalRamMb = memInfo.totalMem / (1024 * 1024)

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = (stat.availableBytes / (1024.0 * 1024.0 * 1024.0))
        val totalGb = (stat.totalBytes / (1024.0 * 1024.0 * 1024.0))

        return String.format(
            Locale.US,
            "Устройство: %s (Android %s), Батарея: %d%% (%s), ОЗУ: %d/%d МБ свободно, Память: %.1f/%.1f ГБ свободно",
            Build.MODEL, Build.VERSION.RELEASE, pct, charging, freeRamMb, totalRamMb, freeGb, totalGb
        )
    }

    private fun speak(text: String, durationMs: Long = -1L) {
        val prefs = getSharedPreferences("verity_prefs", MODE_PRIVATE)
        val actualMs = if (durationMs > 0L) durationMs else prefs.getInt("bubble_duration_sec", 8) * 1000L
        startTalkingAnimation(text)
        showSpeechBubble(text, actualMs)
        if (ttsReady && prefs.getBoolean("tts_enabled", true)) {
            val pitch = prefs.getFloat("tts_pitch", 1.1f)
            val rate = prefs.getFloat("tts_rate", 1.05f)
            tts?.setPitch(pitch)
            tts?.setSpeechRate(rate)
            val clean = text.replace(Regex("""[^\p{L}\p{N}\p{P}\p{Z}]"""), "")
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "verity_utt")
        }
    }

    private fun startTalkingAnimation(text: String) {
        talkAnimRunnable?.let { handler.removeCallbacks(it) }
        val words = text.trim().split(Regex("""\s+""")).size.coerceAtLeast(1)
        val totalToggles = (words * 4).coerceIn(6, 36)
        var step = 0

        val runnable = object : Runnable {
            override fun run() {
                if (step >= totalToggles) {
                    mascotView.setImageResource(R.drawable.verity_mascot)
                    talkAnimRunnable = null
                    return
                }
                val isOpen = step % 2 == 0
                mascotView.setImageResource(if (isOpen) R.drawable.verity_mascot_talk else R.drawable.verity_mascot)
                step++
                handler.postDelayed(this, 130L)
            }
        }
        talkAnimRunnable = runnable
        handler.post(runnable)
    }

    private fun showSpeechBubble(text: String, durationMs: Long = 4000L) {
        hideSpeechBubble()
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#1E222D"))
            cornerRadius = 28f
            setStroke(3, Color.parseColor("#FFD60A"))
        }
        val bubble = TextView(this).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(Color.WHITE)
            background = bg
            setPadding(24, 14, 24, 14)
            maxWidth = (240 * resources.displayMetrics.density).toInt()
            setOnClickListener { hideSpeechBubble() }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = mascotParams.x.coerceAtLeast(16)
            y = (mascotParams.y - 120).coerceAtLeast(36)
        }
        bubbleView = bubble
        windowManager.addView(bubble, params)
        val hideTask = Runnable { hideSpeechBubble() }
        hideBubbleRunnable = hideTask
        handler.postDelayed(hideTask, durationMs)
    }

    private fun hideSpeechBubble() {
        hideBubbleRunnable?.let { handler.removeCallbacks(it) }
        hideBubbleRunnable = null
        bubbleView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            bubbleView = null
        }
    }

    private fun toggleMenu() {
        if (menuView != null) {
            closeMenu()
            return
        }

        val density = resources.displayMetrics.density
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#E6161922"))
            cornerRadius = 32f
            setStroke(2, Color.parseColor("#353B4B"))
        }

        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "Верити Ассистент"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFD60A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 15f
            setTextColor(Color.parseColor("#9AA3B2"))
            setPadding(12, 4, 8, 4)
            setOnClickListener { closeMenu() }
        }
        headerRow.addView(title)
        headerRow.addView(closeBtn)
        menu.addView(headerRow)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
        }
        val aiInput = EditText(this).apply {
            hint = "Спроси или скажи «пройди»..."
            textSize = 12.5f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8A93A5"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#232836"))
                cornerRadius = 22f
            }
            setPadding(18, 14, 18, 14)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val micBtn = Button(this).apply {
            text = "🎙️"
            textSize = 13f
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2A3040"))
                cornerRadius = 22f
            }
            layoutParams = LinearLayout.LayoutParams((38 * density).toInt(), (38 * density).toInt()).apply {
                leftMargin = (5 * density).toInt()
            }
            setOnClickListener {
                closeMenu()
                startVoiceInput()
            }
        }
        val sendBtn = Button(this).apply {
            text = "➤"
            textSize = 13f
            setTextColor(Color.parseColor("#12141A"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFD60A"))
                cornerRadius = 22f
            }
            layoutParams = LinearLayout.LayoutParams((38 * density).toInt(), (38 * density).toInt()).apply {
                leftMargin = (5 * density).toInt()
            }
            setOnClickListener {
                val query = aiInput.text.toString().trim()
                if (query.isNotEmpty()) {
                    aiInput.setText("")
                    closeMenu()
                    handleAiCommand(query)
                }
            }
        }
        inputRow.addView(aiInput)
        inputRow.addView(micBtn)
        inputRow.addView(sendBtn)
        menu.addView(inputRow)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(makeChip(if (torchOn) "🔦 Вкл" else "🔦 Свет") { toggleFlashlight(); closeMenu() })
        row1.addView(makeChip("🔋 Статус") {
            val now = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            speak("Время $now. ${getDeviceTelemetry()}", 5500L)
            closeMenu()
        })
        row1.addView(makeChip(if (autoTalkEnabled) "💬 Болтает" else "💬 Тихо") {
            autoTalkEnabled = !autoTalkEnabled
            getSharedPreferences("verity_prefs", MODE_PRIVATE).edit()
                .putBoolean("auto_talk_enabled", autoTalkEnabled)
                .apply()
            speak(if (autoTalkEnabled) "Буду болтать!" else "Окей, теперь отвечаю только по делу 🤐", 2600L)
            closeMenu()
        })
        menu.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * density).toInt(), 0, 0)
        }
        row2.addView(makeChip("♟️ Шахматы") {
            startActivity(Intent(this, ChessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            closeMenu()
        })
        val osuActive = VerityAccessibilityService.instance?.isOsuReacting == true
        row2.addView(makeChip(if (osuActive) "🛑 Стоп osu!" else "🎮 Пройди osu!") {
            closeMenu()
            val acc = VerityAccessibilityService.instance
            if (acc == null) {
                speak("Включи Спец. возможности для реакции в osu!", 3500L)
            } else if (acc.isOsuReacting) {
                acc.stopOsuReactionLoop()
                speak("Остановила реакцию osu!", 2500L)
            } else {
                acc.startOsuReactionLoop { msg -> handler.post { speak(msg, 3200L) } }
            }
        })
        row2.addView(makeChip("⚙️ Настр.") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            closeMenu()
        })
        menu.addView(row2)

        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * density).toInt(), 0, 0)
        }
        row3.addView(makeChip("🌐 Поиск") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            closeMenu()
        })
        row3.addView(makeChip("❌ Убрать", "#FF5C77") { stopSelf() })
        menu.addView(row3)

        val menuW = (256 * density).toInt()
        val dm = resources.displayMetrics
        val px = mascotParams.x.coerceIn(12, (dm.widthPixels - menuW - 12).coerceAtLeast(12))
        val py = if (mascotParams.y + mascotParams.height + 400 < dm.heightPixels) {
            mascotParams.y + mascotParams.height + 12
        } else {
            (mascotParams.y - 400).coerceAtLeast(40)
        }

        val params = WindowManager.LayoutParams(
            menuW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = px
            y = py
        }

        menuView = menu
        windowManager.addView(menu, params)
    }

    private fun makeChip(label: String, fgHex: String = "#F5F7FA", onClick: () -> Unit): Button {
        val density = resources.displayMetrics.density
        return Button(this).apply {
            text = label
            textSize = 11.5f
            isAllCaps = false
            setTextColor(Color.parseColor(fgHex))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#232836"))
                cornerRadius = 22f
            }
            setPadding(6, 12, 6, 12)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (3 * density).toInt()
                rightMargin = (3 * density).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun closeMenu() {
        menuView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            menuView = null
        }
    }

    private fun startVoiceInput() {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            speak("Выдайте разрешение на микрофон в настройках!", 5000L)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            speak("Голосовой ввод недоступен на устройстве", 4000L)
            return
        }
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { speak("Слушаю... 🎙️", 4000L) }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { speak("Не расслышала, попробуй ещё раз", 3500L) }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) handleAiCommand(text)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
        }
        speechRecognizer?.startListening(intent)
    }

    private fun handleAiCommand(query: String) {
        val ql = query.lowercase(Locale.getDefault()).trim()
        val acc = VerityAccessibilityService.instance
        if ((ql == "пройди" || ql.contains("пройди осу") || ql.contains("пройди osu")) && acc != null) {
            acc.startOsuReactionLoop { msg -> handler.post { speak(msg, 3200L) } }
            return
        }
        if ((ql.contains("стоп") || ql.contains("хватит")) && acc?.isOsuReacting == true) {
            acc.stopOsuReactionLoop()
            speak("Остановила авто-реакцию osu!", 2500L)
            return
        }

        speak("Думаю...", 2000L)
        runAgentLoop(query, step = 0, history = mutableListOf())
    }

    private fun runAgentLoop(query: String, step: Int, history: MutableList<String>) {
        if (step >= 8) {
            speak("Выполнила 8 шагов! Если нужно ещё — скажи.", 4000L)
            return
        }
        val acc = VerityAccessibilityService.instance
        val telemetry = getDeviceTelemetry()
        val screenSummary = telemetry + "\n" + acc?.describeScreen().orEmpty()

        val prefs = getSharedPreferences("verity_prefs", MODE_PRIVATE)
        val provider = prefs.getString("ai_provider", "Gemini") ?: "Gemini"
        val model = prefs.getString("ai_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
        val apiKey = prefs.getString("ai_key", "") ?: ""
        val sysPrompt = prefs.getString("ai_prompt", "Ты Верити — весёлый и умный экранный помощник.") ?: ""

        val sendRequest: (String?) -> Unit = { screenshotB64 ->
            thread {
                val res = try {
                    AiClient.ask(provider, model, apiKey, query, sysPrompt, screenSummary, screenshotB64, history)
                } catch (e: Exception) {
                    AiResult("Ошибка сети: ${e.message}", done = true)
                }
                handler.post {
                    if (res.replyText.isNotBlank()) {
                        speak(res.replyText)
                    }
                    if (res.actions.length() > 0) {
                        executeActionsSequentially(res.actions, 0, history) {
                            if (!res.done && step + 1 < 8) {
                                handler.postDelayed({ runAgentLoop(query, step + 1, history) }, 650L)
                            }
                        }
                    }
                }
            }
        }

        if (acc != null && (provider == "Gemini" || provider == "OpenRouter")) {
            acc.captureScreenshotBase64 { b64 -> sendRequest(b64) }
        } else {
            sendRequest(null)
        }
    }

    private fun executeActionsSequentially(
        actions: JSONArray,
        index: Int,
        history: MutableList<String>,
        onFinished: () -> Unit
    ) {
        if (index >= actions.length()) {
            onFinished()
            return
        }
        val act = actions.optJSONObject(index)
        if (act == null) {
            executeActionsSequentially(actions, index + 1, history, onFinished)
            return
        }
        val delayAfter = executeSingleAction(act, history)
        handler.postDelayed({
            executeActionsSequentially(actions, index + 1, history, onFinished)
        }, delayAfter)
    }

    private fun executeSingleAction(act: JSONObject, history: MutableList<String>): Long {
        val acc = VerityAccessibilityService.instance
        val type = act.optString("type")
        history.add("$type: ${act.toString().take(90)}")
        return when (type) {
            "open_app" -> {
                openAppByName(act.optString("name"))
                1100L
            }
            "flashlight" -> {
                val wantOn = act.optBoolean("on", !torchOn)
                if (wantOn != torchOn) toggleFlashlight()
                300L
            }
            "tap" -> {
                val target = act.optString("target")
                val tx = act.optInt("x", 0)
                val ty = act.optInt("y", 0)
                val norm = act.optBoolean("norm", tx in 1..1000 && ty in 1..1000)
                acc?.tapTarget(target, tx, ty, norm)
                450L
            }
            "long_press" -> {
                val target = act.optString("target")
                val tx = act.optInt("x", 500)
                val ty = act.optInt("y", 500)
                val dur = act.optLong("duration_ms", 1500L)
                val norm = act.optBoolean("norm", tx in 1..1000 && ty in 1..1000)
                acc?.longPress(target, tx, ty, dur, norm)
                dur.coerceIn(300L, 60000L) + 200L
            }
            "swipe" -> {
                val x1 = act.optDouble("x1", 500.0).toFloat()
                val y1 = act.optDouble("y1", 800.0).toFloat()
                val x2 = act.optDouble("x2", 500.0).toFloat()
                val y2 = act.optDouble("y2", 250.0).toFloat()
                val dur = act.optLong("duration_ms", 350L)
                val norm = act.optBoolean("norm", true)
                acc?.swipe(x1, y1, x2, y2, dur, norm)
                450L
            }
            "scroll" -> {
                acc?.scrollDirection(act.optString("direction", "down"))
                500L
            }
            "type" -> {
                val txt = act.optString("text")
                val submit = act.optBoolean("submit", false)
                if (txt.isNotEmpty()) acc?.typeText(txt, submit)
                if (submit) 800L else 450L
            }
            "press_enter" -> {
                acc?.pressEnter()
                650L
            }
            "global" -> {
                acc?.performGlobal(act.optString("action", "back"))
                450L
            }
            "wait" -> {
                act.optLong("ms", 1200L).coerceIn(100L, 10000L)
            }
            "draw" -> {
                val shape = act.optString("shape", "smiley")
                val norm = act.optBoolean("norm", true)
                val strokesJson = act.optJSONArray("strokes")
                val strokesList: List<List<Pair<Float, Float>>>? = if (strokesJson != null) {
                    (0 until strokesJson.length()).mapNotNull { sIdx ->
                        val poly = strokesJson.optJSONArray(sIdx) ?: return@mapNotNull null
                        (0 until poly.length()).mapNotNull { pIdx ->
                            val pt = poly.optJSONArray(pIdx)
                            if (pt != null && pt.length() >= 2) {
                                Pair(pt.optDouble(0).toFloat(), pt.optDouble(1).toFloat())
                            } else null
                        }
                    }
                } else {
                    val ptsArr = act.optJSONArray("points")
                    if (ptsArr != null) {
                        val single = (0 until ptsArr.length()).mapNotNull { idx ->
                            val p = ptsArr.optJSONArray(idx)
                            if (p != null && p.length() >= 2) {
                                Pair(p.optDouble(0).toFloat(), p.optDouble(1).toFloat())
                            } else null
                        }
                        listOf(single)
                    } else null
                }
                acc?.drawShape(shape, strokesList, norm)
                1800L
            }
            "osu" -> {
                val mode = act.optString("mode", "react")
                if (mode == "stop") {
                    acc?.stopOsuReactionLoop()
                    speak("Остановила реакцию osu!", 2400L)
                } else {
                    val seq = act.optJSONArray("sequence")
                    if (seq != null && seq.length() > 0) {
                        acc?.osuPlaySequence(seq)
                    } else {
                        acc?.startOsuReactionLoop { msg -> handler.post { speak(msg, 3000L) } }
                    }
                }
                600L
            }
            "volume" -> {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                when (act.optString("dir", "up")) {
                    "up" -> am.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "down" -> am.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "mute" -> am.adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                }
                300L
            }
            "media" -> {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val code = when (act.optString("cmd", "play_pause")) {
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                }
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                300L
            }
            "self" -> {
                when (act.optString("cmd")) {
                    "move" -> {
                        val dm = resources.displayMetrics
                        mascotParams.x = (dm.widthPixels * 0.65f).toInt()
                        mascotParams.y = (dm.heightPixels * 0.30f).toInt()
                        try { windowManager.updateViewLayout(mascotView, mascotParams) } catch (_: Exception) {}
                    }
                    "bounce" -> startPhysicsDrop(8f, -26f)
                    "hide" -> stopSelf()
                    "autotalk_on" -> {
                        autoTalkEnabled = true
                        getSharedPreferences("verity_prefs", MODE_PRIVATE).edit().putBoolean("auto_talk_enabled", true).apply()
                    }
                    "autotalk_off" -> {
                        autoTalkEnabled = false
                        getSharedPreferences("verity_prefs", MODE_PRIVATE).edit().putBoolean("auto_talk_enabled", false).apply()
                    }
                    "chess" -> startActivity(Intent(this, ChessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                300L
            }
            else -> 200L
        }
    }

    private fun openAppByName(name: String) {
        if (name.isBlank()) return
        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
        val match = apps.firstOrNull {
            val label = pm.getApplicationLabel(it).toString()
            label.contains(name, ignoreCase = true)
        }
        val intent = match?.let { pm.getLaunchIntentForPackage(it.packageName) }
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } else {
            Toast.makeText(this, "Приложение «$name» не найдено", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleFlashlight() {
        try {
            val camManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = camManager.cameraIdList.firstOrNull() ?: return
            torchOn = !torchOn
            camManager.setTorchMode(cameraId, torchOn)
            speak(if (torchOn) "Фонарик включён! 🔦" else "Фонарик выключен", 2200L)
        } catch (e: Exception) {
            Toast.makeText(this, "Фонарик недоступен: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startForegroundNotification() {
        val channelId = "verity_overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Верити на экране", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Верити Ассистент активен")
            .setContentText("Нажмите на смайлик на экране, чтобы открыть меню или чат с ИИ")
            .setSmallIcon(R.drawable.verity_mascot)
            .build()
        startForeground(1, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        VerityAccessibilityService.instance?.stopOsuReactionLoop()
        tts?.stop()
        tts?.shutdown()
        handler.removeCallbacksAndMessages(null)
        if (torchOn) {
            try {
                val camManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                camManager.cameraIdList.firstOrNull()?.let { camManager.setTorchMode(it, false) }
            } catch (_: Exception) {}
        }
        closeMenu()
        hideSpeechBubble()
        if (::mascotView.isInitialized) {
            try { windowManager.removeView(mascotView) } catch (_: Exception) {}
        }
    }
}

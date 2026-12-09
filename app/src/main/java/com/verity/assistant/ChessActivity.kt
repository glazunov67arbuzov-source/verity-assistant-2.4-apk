package com.verity.assistant

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class ChessActivity : AppCompatActivity() {

    private enum class OpponentMode { AUTO_VERITY, AI_VERITY }

    private data class Move(
        val r1: Int,
        val c1: Int,
        val r2: Int,
        val c2: Int,
        val isCastling: Boolean = false,
        val isEnPassant: Boolean = false
    ) {
        fun toUci(): String = "${'a' + c1}${8 - r1}${'a' + c2}${8 - r2}"
    }

    private data class StateSnapshot(
        val board: Array<CharArray>,
        val whiteTurn: Boolean,
        val castlingRights: BooleanArray,
        val epRow: Int,
        val epCol: Int
    )

    private var board = Array(8) { CharArray(8) { '.' } }
    private var whiteTurn = true
    private var castling = booleanArrayOf(true, true, true, true)
    private var epRow = -1
    private var epCol = -1
    private var gameOver = false
    private var aiThinking = false
    private var opponentMode = OpponentMode.AUTO_VERITY

    private var selectedR = -1
    private var selectedC = -1
    private var legalTargets = listOf<Move>()
    private val history = mutableListOf<StateSnapshot>()

    private lateinit var statusBanner: TextView
    private lateinit var modeBadge: TextView
    private lateinit var grid: GridLayout
    private val cellViews = Array(8) { arrayOfNulls<TextView>(8) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("verity_prefs", MODE_PRIVATE)
        opponentMode = if (prefs.getString("chess_mode", "auto") == "ai") {
            OpponentMode.AI_VERITY
        } else {
            OpponentMode.AUTO_VERITY
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#12141A"))
            setPadding(24, 36, 24, 24)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = 10
            }
        }
        val mascot = ImageView(this).apply {
            setImageResource(R.drawable.verity_mascot)
            val sz = (44 * resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { rightMargin = 12 }
        }
        val title = TextView(this).apply {
            text = "♟️ Шахматы с Верити"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFD60A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val settingsBtn = Button(this).apply {
            text = "⚙️"
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#232836"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = 8
            }
            setOnClickListener { openChessSettingsDialog() }
        }
        val closeBtn = Button(this).apply {
            text = "✕"
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#232836"))
            setOnClickListener { finish() }
        }
        header.addView(mascot)
        header.addView(title)
        header.addView(settingsBtn)
        header.addView(closeBtn)
        root.addView(header)

        modeBadge = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#93C5FD"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 10)
            setOnClickListener { openChessSettingsDialog() }
        }
        root.addView(modeBadge)
        updateModeBadge()

        statusBanner = TextView(this).apply {
            text = "Твой ход (Белые)! Выбери фигуру."
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E222D"))
                cornerRadius = 20f
                setStroke(2, Color.parseColor("#FFD60A"))
            }
            setPadding(20, 16, 20, 16)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = 18
            }
        }
        root.addView(statusBanner)

        val dm = resources.displayMetrics
        val boardPx = (dm.widthPixels - 48).coerceAtMost((dm.heightPixels * 0.54f).toInt())
        val cellPx = boardPx / 8

        grid = GridLayout(this).apply {
            rowCount = 8
            columnCount = 8
            layoutParams = LinearLayout.LayoutParams(cellPx * 8, cellPx * 8).apply {
                bottomMargin = 20
            }
        }

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val cell = TextView(this).apply {
                    gravity = Gravity.CENTER
                    textSize = 24f
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = cellPx
                        height = cellPx
                        rowSpec = GridLayout.spec(r)
                        columnSpec = GridLayout.spec(c)
                    }
                    setOnClickListener { onCellClicked(r, c) }
                }
                cellViews[r][c] = cell
                grid.addView(cell)
            }
        }
        root.addView(grid)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val undoBtn = Button(this).apply {
            text = "↩️ Отменить"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2A3142"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 6 }
            setOnClickListener { undoMove() }
        }
        val cfgBtn = Button(this).apply {
            text = "⚙️ Режим"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2A3142"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = 6
                rightMargin = 6
            }
            setOnClickListener { openChessSettingsDialog() }
        }
        val newBtn = Button(this).apply {
            text = "🔄 Новая"
            isAllCaps = false
            setTextColor(Color.parseColor("#12141A"))
            setBackgroundColor(Color.parseColor("#FFD60A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = 6 }
            setOnClickListener { resetGame() }
        }
        controls.addView(undoBtn)
        controls.addView(cfgBtn)
        controls.addView(newBtn)
        root.addView(controls)

        setContentView(root)
        resetGame()
    }

    private fun updateModeBadge() {
        modeBadge.text = if (opponentMode == OpponentMode.AI_VERITY) {
            "Режим: 🧠 ИИ Верити (через модель ИИ)  •  нажмите ⚙️"
        } else {
            "Режим: 🤖 Авто-Верити (быстрый движок)  •  нажмите ⚙️"
        }
    }

    private fun openChessSettingsDialog() {
        val options = arrayOf(
            "🤖 Шахматы с Авто-Верити (встроенный быстрый движок)",
            "🧠 Шахматы с ИИ Верити (ходит и комментирует через модель ИИ)"
        )
        val checked = if (opponentMode == OpponentMode.AI_VERITY) 1 else 0
        AlertDialog.Builder(this)
            .setTitle("Настройки шахмат")
            .setSingleChoiceItems(options, checked) { dialog, which ->
                opponentMode = if (which == 1) OpponentMode.AI_VERITY else OpponentMode.AUTO_VERITY
                getSharedPreferences("verity_prefs", MODE_PRIVATE).edit()
                    .putString("chess_mode", if (opponentMode == OpponentMode.AI_VERITY) "ai" else "auto")
                    .apply()
                updateModeBadge()
                dialog.dismiss()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun resetGame() {
        val initRows = arrayOf(
            "rnbqkbnr",
            "pppppppp",
            "........",
            "........",
            "........",
            "........",
            "PPPPPPPP",
            "RNBQKBNR"
        )
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                board[r][c] = initRows[r][c]
            }
        }
        whiteTurn = true
        castling = booleanArrayOf(true, true, true, true)
        epRow = -1
        epCol = -1
        selectedR = -1
        selectedC = -1
        legalTargets = emptyList()
        gameOver = false
        aiThinking = false
        history.clear()
        statusBanner.text = "Твой ход (Белые)! Удачи, я играю за Чёрных ♟️"
        renderBoard()
    }

    private fun undoMove() {
        if (aiThinking || history.isEmpty()) return
        val snap = if (history.size >= 2 && whiteTurn) {
            history.removeAt(history.size - 1)
            history.removeAt(history.size - 1)
        } else {
            history.removeAt(history.size - 1)
        }
        for (r in 0 until 8) board[r] = snap.board[r].copyOf()
        whiteTurn = snap.whiteTurn
        castling = snap.castlingRights.copyOf()
        epRow = snap.epRow
        epCol = snap.epCol
        selectedR = -1
        selectedC = -1
        legalTargets = emptyList()
        gameOver = false
        statusBanner.text = "Ход отменён! Твой ход (Белые)."
        renderBoard()
    }

    private fun formatBoardText(): String = buildString {
        for (r in 0 until 8) {
            append(8 - r).append(" ")
            for (c in 0 until 8) append(board[r][c])
            append("\n")
        }
        append("  abcdefgh")
    }

    private fun onCellClicked(r: Int, c: Int) {
        if (gameOver || aiThinking || !whiteTurn) return

        val chosenMove = legalTargets.firstOrNull { it.r2 == r && it.c2 == c }
        if (chosenMove != null) {
            saveHistory()
            applyMove(board, castling, chosenMove)
            selectedR = -1
            selectedC = -1
            legalTargets = emptyList()
            whiteTurn = false
            renderBoard()

            if (checkEndState(forWhite = false)) return

            aiThinking = true
            statusBanner.text = if (opponentMode == OpponentMode.AI_VERITY) {
                "ИИ Верити анализирует позицию... 🧠"
            } else {
                "Авто-Верити думает... 🤖"
            }

            val prefs = getSharedPreferences("verity_prefs", MODE_PRIVATE)
            val provider = prefs.getString("ai_provider", "Gemini") ?: "Gemini"
            val model = prefs.getString("ai_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
            val apiKey = prefs.getString("ai_key", "") ?: ""
            val sysPrompt = prefs.getString("ai_prompt", "Ты Верити — весёлый и умный экранный помощник.") ?: ""

            thread {
                var customBanner: String? = null
                val aiMove: Move? = if (opponentMode == OpponentMode.AI_VERITY) {
                    val blackMoves = getLegalMoves(board, false, castling, epRow, epCol)
                    val moveMap = blackMoves.associateBy { it.toUci() }
                    val (uci, say) = AiClient.askChessMove(
                        provider, model, apiKey, formatBoardText(), moveMap.keys.toList(), sysPrompt
                    )
                    customBanner = say
                    val matched = uci?.let { moveMap[it] }
                    matched ?: findBestMove(board, castling, epRow, epCol, depth = 3)
                } else {
                    findBestMove(board, castling, epRow, epCol, depth = 3)
                }

                runOnUiThread {
                    aiThinking = false
                    if (aiMove != null) {
                        saveHistory()
                        applyMove(board, castling, aiMove)
                    }
                    whiteTurn = true
                    renderBoard()
                    if (!checkEndState(forWhite = true)) {
                        val inCheck = isKingInCheck(board, true)
                        statusBanner.text = when {
                            inCheck -> "Шах тебе! ⚡ ${customBanner ?: "Твой ход."}"
                            !customBanner.isNullOrBlank() -> customBanner
                            else -> "Мой ход сделан! Теперь ты."
                        }
                    }
                }
            }
            return
        }

        val piece = board[r][c]
        if (piece in 'A'..'Z') {
            selectedR = r
            selectedC = c
            legalTargets = getLegalMoves(board, true, castling, epRow, epCol).filter { it.r1 == r && it.c1 == c }
            renderBoard()
        } else {
            selectedR = -1
            selectedC = -1
            legalTargets = emptyList()
            renderBoard()
        }
    }

    private fun saveHistory() {
        val copy = Array(8) { r -> board[r].copyOf() }
        history.add(StateSnapshot(copy, whiteTurn, castling.copyOf(), epRow, epCol))
    }

    private fun checkEndState(forWhite: Boolean): Boolean {
        val moves = getLegalMoves(board, forWhite, castling, epRow, epCol)
        if (moves.isEmpty()) {
            gameOver = true
            val inCheck = isKingInCheck(board, forWhite)
            statusBanner.text = when {
                inCheck && !forWhite -> "Мат! Ты победил Верити! 🏆"
                inCheck && forWhite -> "Мат! Верити победила! 👑"
                else -> "Пат — ничья! 🤝"
            }
            return true
        }
        return false
    }

    private fun renderBoard() {
        val targetSet = legalTargets.map { it.r2 * 8 + it.c2 }.toSet()
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val cell = cellViews[r][c] ?: continue
                val isLight = (r + c) % 2 == 0
                val isSelected = r == selectedR && c == selectedC
                val isTarget = (r * 8 + c) in targetSet

                val bgColor = when {
                    isSelected -> Color.parseColor("#FFD60A")
                    isTarget -> Color.parseColor(if (board[r][c] != '.') "#B91C1C" else "#2E6F40")
                    isLight -> Color.parseColor("#323846")
                    else -> Color.parseColor("#1E222D")
                }
                cell.setBackgroundColor(bgColor)
                val p = board[r][c]
                cell.text = pieceSymbol(p)
                cell.setTextColor(
                    if (isSelected) Color.parseColor("#12141A")
                    else if (p in 'A'..'Z') Color.parseColor("#FFF8DC")
                    else Color.parseColor("#93C5FD")
                )
            }
        }
    }

    private fun pieceSymbol(p: Char): String = when (p) {
        'K' -> "♔"
        'Q' -> "♕"
        'R' -> "♖"
        'B' -> "♗"
        'N' -> "♘"
        'P' -> "♙"
        'k' -> "♚"
        'q' -> "♛"
        'r' -> "♜"
        'b' -> "♝"
        'n' -> "♞"
        'p' -> "♟"
        else -> ""
    }

    private fun isWhitePiece(p: Char) = p in 'A'..'Z'
    private fun isBlackPiece(p: Char) = p in 'a'..'z'

    private fun applyMove(b: Array<CharArray>, cast: BooleanArray, m: Move) {
        val piece = b[m.r1][m.c1]
        b[m.r2][m.c2] = piece
        b[m.r1][m.c1] = '.'

        if (m.isEnPassant) b[m.r1][m.c2] = '.'
        if (m.isCastling) {
            if (m.c2 == 6) {
                b[m.r1][5] = b[m.r1][7]
                b[m.r1][7] = '.'
            } else if (m.c2 == 2) {
                b[m.r1][3] = b[m.r1][0]
                b[m.r1][0] = '.'
            }
        }

        if (piece == 'P' && m.r2 == 0) b[m.r2][m.c2] = 'Q'
        if (piece == 'p' && m.r2 == 7) b[m.r2][m.c2] = 'q'

        if (piece == 'K') { cast[0] = false; cast[1] = false }
        if (piece == 'k') { cast[2] = false; cast[3] = false }
        if (m.r1 == 7 && m.c1 == 7 || m.r2 == 7 && m.c2 == 7) cast[0] = false
        if (m.r1 == 7 && m.c1 == 0 || m.r2 == 7 && m.c2 == 0) cast[1] = false
        if (m.r1 == 0 && m.c1 == 7 || m.r2 == 0 && m.c2 == 7) cast[2] = false
        if (m.r1 == 0 && m.c1 == 0 || m.r2 == 0 && m.c2 == 0) cast[3] = false

        if ((piece == 'P' || piece == 'p') && abs(m.r2 - m.r1) == 2) {
            epRow = (m.r1 + m.r2) / 2
            epCol = m.c1
        } else {
            epRow = -1
            epCol = -1
        }
    }

    private fun getLegalMoves(
        b: Array<CharArray>,
        forWhite: Boolean,
        cast: BooleanArray,
        epR: Int,
        epC: Int
    ): List<Move> {
        val pseudo = getPseudoMoves(b, forWhite, cast, epR, epC)
        val legal = mutableListOf<Move>()
        for (m in pseudo) {
            val nb = Array(8) { r -> b[r].copyOf() }
            val nc = cast.copyOf()
            val savedEpR = epRow
            val savedEpC = epCol
            applyMove(nb, nc, m)
            epRow = savedEpR
            epCol = savedEpC
            if (!isKingInCheck(nb, forWhite)) {
                legal.add(m)
            }
        }
        return legal
    }

    private fun getPseudoMoves(
        b: Array<CharArray>,
        forWhite: Boolean,
        cast: BooleanArray,
        epR: Int,
        epC: Int
    ): List<Move> {
        val moves = mutableListOf<Move>()
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val p = b[r][c]
                if (p == '.') continue
                if (forWhite && !isWhitePiece(p)) continue
                if (!forWhite && !isBlackPiece(p)) continue

                when (p.lowercaseChar()) {
                    'p' -> {
                        val dir = if (forWhite) -1 else 1
                        val startRow = if (forWhite) 6 else 1
                        val nr = r + dir
                        if (nr in 0..7 && b[nr][c] == '.') {
                            moves.add(Move(r, c, nr, c))
                            if (r == startRow && b[r + 2 * dir][c] == '.') {
                                moves.add(Move(r, c, r + 2 * dir, c))
                            }
                        }
                        for (dc in listOf(-1, 1)) {
                            val nc = c + dc
                            if (nr in 0..7 && nc in 0..7) {
                                val target = b[nr][nc]
                                if (target != '.' && isWhitePiece(target) != forWhite) {
                                    moves.add(Move(r, c, nr, nc))
                                } else if (nr == epR && nc == epC) {
                                    moves.add(Move(r, c, nr, nc, isEnPassant = true))
                                }
                            }
                        }
                    }
                    'n' -> {
                        val jumps = arrayOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)
                        for ((dr, dc) in jumps) {
                            val nr = r + dr
                            val nc = c + dc
                            if (nr in 0..7 && nc in 0..7) {
                                val t = b[nr][nc]
                                if (t == '.' || isWhitePiece(t) != forWhite) moves.add(Move(r, c, nr, nc))
                            }
                        }
                    }
                    'b' -> addSliding(b, r, c, forWhite, arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1), moves)
                    'r' -> addSliding(b, r, c, forWhite, arrayOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1), moves)
                    'q' -> addSliding(
                        b, r, c, forWhite,
                        arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1, -1 to 0, 1 to 0, 0 to -1, 0 to 1),
                        moves
                    )
                    'k' -> {
                        for (dr in -1..1) {
                            for (dc in -1..1) {
                                if (dr == 0 && dc == 0) continue
                                val nr = r + dr
                                val nc = c + dc
                                if (nr in 0..7 && nc in 0..7) {
                                    val t = b[nr][nc]
                                    if (t == '.' || isWhitePiece(t) != forWhite) moves.add(Move(r, c, nr, nc))
                                }
                            }
                        }
                        if (forWhite && r == 7 && c == 4 && !isSquareAttacked(b, 7, 4, false)) {
                            if (cast[0] && b[7][5] == '.' && b[7][6] == '.' && b[7][7] == 'R' &&
                                !isSquareAttacked(b, 7, 5, false) && !isSquareAttacked(b, 7, 6, false)
                            ) {
                                moves.add(Move(7, 4, 7, 6, isCastling = true))
                            }
                            if (cast[1] && b[7][3] == '.' && b[7][2] == '.' && b[7][1] == '.' && b[7][0] == 'R' &&
                                !isSquareAttacked(b, 7, 3, false) && !isSquareAttacked(b, 7, 2, false)
                            ) {
                                moves.add(Move(7, 4, 7, 2, isCastling = true))
                            }
                        } else if (!forWhite && r == 0 && c == 4 && !isSquareAttacked(b, 0, 4, true)) {
                            if (cast[2] && b[0][5] == '.' && b[0][6] == '.' && b[0][7] == 'r' &&
                                !isSquareAttacked(b, 0, 5, true) && !isSquareAttacked(b, 0, 6, true)
                            ) {
                                moves.add(Move(0, 4, 0, 6, isCastling = true))
                            }
                            if (cast[3] && b[0][3] == '.' && b[0][2] == '.' && b[0][1] == '.' && b[0][0] == 'r' &&
                                !isSquareAttacked(b, 0, 3, true) && !isSquareAttacked(b, 0, 2, true)
                            ) {
                                moves.add(Move(0, 4, 0, 2, isCastling = true))
                            }
                        }
                    }
                }
            }
        }
        return moves
    }

    private fun addSliding(
        b: Array<CharArray>,
        r: Int,
        c: Int,
        forWhite: Boolean,
        dirs: Array<Pair<Int, Int>>,
        out: MutableList<Move>
    ) {
        for ((dr, dc) in dirs) {
            var nr = r + dr
            var nc = c + dc
            while (nr in 0..7 && nc in 0..7) {
                val t = b[nr][nc]
                if (t == '.') {
                    out.add(Move(r, c, nr, nc))
                } else {
                    if (isWhitePiece(t) != forWhite) out.add(Move(r, c, nr, nc))
                    break
                }
                nr += dr
                nc += dc
            }
        }
    }

    private fun isKingInCheck(b: Array<CharArray>, whiteKing: Boolean): Boolean {
        val target = if (whiteKing) 'K' else 'k'
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                if (b[r][c] == target) {
                    return isSquareAttacked(b, r, c, !whiteKing)
                }
            }
        }
        return true
    }

    private fun isSquareAttacked(b: Array<CharArray>, row: Int, col: Int, byWhite: Boolean): Boolean {
        val pawn = if (byWhite) 'P' else 'p'
        val pawnRow = if (byWhite) row + 1 else row - 1
        if (pawnRow in 0..7) {
            if (col - 1 >= 0 && b[pawnRow][col - 1] == pawn) return true
            if (col + 1 <= 7 && b[pawnRow][col + 1] == pawn) return true
        }
        val knight = if (byWhite) 'N' else 'n'
        val jumps = arrayOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)
        for ((dr, dc) in jumps) {
            val nr = row + dr
            val nc = col + dc
            if (nr in 0..7 && nc in 0..7 && b[nr][nc] == knight) return true
        }
        val king = if (byWhite) 'K' else 'k'
        for (dr in -1..1) {
            for (dc in -1..1) {
                if (dr == 0 && dc == 0) continue
                val nr = row + dr
                val nc = col + dc
                if (nr in 0..7 && nc in 0..7 && b[nr][nc] == king) return true
            }
        }
        val rook = if (byWhite) 'R' else 'r'
        val queen = if (byWhite) 'Q' else 'q'
        for ((dr, dc) in arrayOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) {
            var nr = row + dr
            var nc = col + dc
            while (nr in 0..7 && nc in 0..7) {
                val t = b[nr][nc]
                if (t != '.') {
                    if (t == rook || t == queen) return true
                    break
                }
                nr += dr
                nc += dc
            }
        }
        val bishop = if (byWhite) 'B' else 'b'
        for ((dr, dc) in arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)) {
            var nr = row + dr
            var nc = col + dc
            while (nr in 0..7 && nc in 0..7) {
                val t = b[nr][nc]
                if (t != '.') {
                    if (t == bishop || t == queen) return true
                    break
                }
                nr += dr
                nc += dc
            }
        }
        return false
    }

    private fun pieceValue(p: Char): Int = when (p) {
        'p' -> 100
        'n' -> 320
        'b' -> 330
        'r' -> 500
        'q' -> 900
        'k' -> 20000
        'P' -> -100
        'N' -> -320
        'B' -> -330
        'R' -> -500
        'Q' -> -900
        'K' -> -20000
        else -> 0
    }

    private fun evaluateBoard(b: Array<CharArray>): Int {
        var score = 0
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val p = b[r][c]
                if (p == '.') continue
                score += pieceValue(p)
                val centerBonus = (3.5 - abs(3.5 - r) + 3.5 - abs(3.5 - c)).toInt() * 4
                if (isBlackPiece(p)) score += centerBonus else score -= centerBonus
            }
        }
        return score
    }

    private fun findBestMove(
        b: Array<CharArray>,
        cast: BooleanArray,
        epR: Int,
        epC: Int,
        depth: Int
    ): Move? {
        val moves = getLegalMoves(b, false, cast, epR, epC).shuffled()
        var bestMove: Move? = null
        var bestScore = Int.MIN_VALUE
        for (m in moves) {
            val nb = Array(8) { r -> b[r].copyOf() }
            val nc = cast.copyOf()
            val savedEpR = epRow
            val savedEpC = epCol
            applyMove(nb, nc, m)
            val nextEpR = epRow
            val nextEpC = epCol
            epRow = savedEpR
            epCol = savedEpC

            val score = minimax(nb, nc, nextEpR, nextEpC, depth - 1, Int.MIN_VALUE / 2, Int.MAX_VALUE / 2, false)
            if (score > bestScore) {
                bestScore = score
                bestMove = m
            }
        }
        return bestMove
    }

    private fun minimax(
        b: Array<CharArray>,
        cast: BooleanArray,
        epR: Int,
        epC: Int,
        depth: Int,
        alphaInit: Int,
        betaInit: Int,
        maximizingBlack: Boolean
    ): Int {
        if (depth == 0) return evaluateBoard(b)
        val moves = getLegalMoves(b, !maximizingBlack, cast, epR, epC)
        if (moves.isEmpty()) {
            return if (isKingInCheck(b, !maximizingBlack)) {
                if (maximizingBlack) -99999 - depth else 99999 + depth
            } else 0
        }
        var alpha = alphaInit
        var beta = betaInit
        if (maximizingBlack) {
            var best = Int.MIN_VALUE / 2
            for (m in moves) {
                val nb = Array(8) { r -> b[r].copyOf() }
                val nc = cast.copyOf()
                val savedEpR = epRow
                val savedEpC = epCol
                applyMove(nb, nc, m)
                val nextEpR = epRow
                val nextEpC = epCol
                epRow = savedEpR
                epCol = savedEpC

                best = max(best, minimax(nb, nc, nextEpR, nextEpC, depth - 1, alpha, beta, false))
                alpha = max(alpha, best)
                if (beta <= alpha) break
            }
            return best
        } else {
            var best = Int.MAX_VALUE / 2
            for (m in moves) {
                val nb = Array(8) { r -> b[r].copyOf() }
                val nc = cast.copyOf()
                val savedEpR = epRow
                val savedEpC = epCol
                applyMove(nb, nc, m)
                val nextEpR = epRow
                val nextEpC = epCol
                epRow = savedEpR
                epCol = savedEpC

                best = min(best, minimax(nb, nc, nextEpR, nextEpC, depth - 1, alpha, beta, true))
                beta = min(beta, best)
                if (beta <= alpha) break
            }
            return best
        }
    }
}

package dev.bench.chesslens

import java.io.BufferedWriter
import java.io.File
import java.util.Locale

const val MULTIPV = 3

data class PvLine(val rank: Int, val depth: Int, val cp: Int?, val mate: Int?, val move: String) {
    fun scoreText(): String =
        if (mate != null) "M$mate" else String.format(Locale.US, "%+.2f", (cp ?: 0) / 100.0)
}

// UCI wrapper around a Stockfish binary. Scores are from the side to move's view.
class Engine(
    private val binary: String,
    private val onLines: (List<PvLine>) -> Unit,
    private val onBest: (String) -> Unit,
    private val onExit: (String) -> Unit
) {
    private val lock = Any()
    private var proc: Process? = null
    private var writer: BufferedWriter? = null
    private var outstanding = 0
    private var deliver = false
    private val lines = arrayOfNulls<PvLine>(MULTIPV)

    @Volatile
    private var closing = false

    // Returns null on success, else a reason.
    fun start(): String? {
        if (!File(binary).exists()) return "engine missing: libstockfish.so not packaged"
        return try {
            val p = ProcessBuilder(binary).redirectErrorStream(true).start()
            proc = p
            writer = p.outputStream.bufferedWriter()
            val t = Thread({ readLoop(p) }, "engine-reader")
            t.isDaemon = true
            t.start()
            send("uci")
            send("setoption name MultiPV value $MULTIPV")
            send("setoption name Threads value 3")
            send("setoption name Hash value 64")
            send("isready")
            null
        } catch (e: Exception) {
            "engine start failed: ${e.message}"
        }
    }

    private fun send(cmd: String) {
        synchronized(lock) {
            try {
                val w = writer ?: return
                w.write(cmd)
                w.write("\n")
                w.flush()
            } catch (_: Exception) {
                // process gone; the reader loop reports the exit
            }
        }
    }

    private fun readLoop(p: Process) {
        try {
            p.inputStream.bufferedReader().forEachLine { handle(it) }
        } catch (_: Exception) {
            // stream closed
        }
        if (!closing) onExit("engine exited")
    }

    private fun handle(line: String) {
        if (line.startsWith("bestmove")) {
            val mv = line.split(' ').getOrNull(1) ?: return
            var fire = false
            var snap: List<PvLine> = emptyList()
            synchronized(lock) {
                if (outstanding > 0) outstanding--
                fire = outstanding == 0 && deliver
                if (fire) snap = lines.filterNotNull()
            }
            if (fire) {
                if (snap.isNotEmpty()) onLines(snap)
                if (mv != "(none)") onBest(mv)
            }
            return
        }
        if (line.startsWith("info ") && line.contains(" pv ")) parseInfo(line)
    }

    private fun parseInfo(line: String) {
        val t = line.split(' ')
        var depth = 0
        var mpv = 1
        var cp: Int? = null
        var mate: Int? = null
        var pv: String? = null
        var bound = false
        var i = 1
        while (i < t.size) {
            when (t[i]) {
                "depth" -> depth = t.getOrNull(i + 1)?.toIntOrNull() ?: depth
                "multipv" -> mpv = t.getOrNull(i + 1)?.toIntOrNull() ?: 1
                "score" -> {
                    when (t.getOrNull(i + 1)) {
                        "cp" -> cp = t.getOrNull(i + 2)?.toIntOrNull()
                        "mate" -> mate = t.getOrNull(i + 2)?.toIntOrNull()
                    }
                }
                "lowerbound", "upperbound" -> bound = true
                "pv" -> {
                    pv = t.getOrNull(i + 1)
                    i = t.size
                }
            }
            i++
        }
        val move = pv ?: return
        if (bound || mpv !in 1..MULTIPV || (cp == null && mate == null)) return

        var emit: List<PvLine>? = null
        synchronized(lock) {
            if (outstanding == 1 && deliver) {
                lines[mpv - 1] = PvLine(mpv, depth, cp, mate, move)
                if (mpv == 1) emit = lines.filterNotNull()
            }
        }
        val toEmit = emit
        if (toEmit != null) onLines(toEmit)
    }

    fun analyse(moves: List<String>, moveTimeMs: Int) {
        synchronized(lock) {
            if (outstanding > 0) send("stop")
            outstanding++
            deliver = true
            for (i in lines.indices) lines[i] = null
            send(if (moves.isEmpty()) "position startpos" else "position startpos moves ${moves.joinToString(" ")}")
            send("go movetime $moveTimeMs")
        }
    }

    fun cancel() {
        synchronized(lock) {
            deliver = false
            if (outstanding > 0) send("stop")
        }
    }

    fun close() {
        closing = true
        send("quit")
        try {
            proc?.destroy()
        } catch (_: Exception) {
            // already gone
        }
    }
}

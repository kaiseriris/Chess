package dev.bench.chesslens

import kotlin.math.abs

data class Played(val move: Move, val byWhite: Boolean, val text: String)

class GameTracker {
    var position: Position = Position.start()
        private set
    val uciMoves = ArrayList<String>()

    fun reset() {
        position = Position.start()
        uciMoves.clear()
    }

    fun isOver(): Boolean = Rules.legalMoves(position).isEmpty()

    // Empty list: board equals the tracked position. Null: no legal continuation (one or two plies) matches.
    fun observe(seen: CharArray): List<Played>? {
        if (seen.contentEquals(position.board)) return emptyList()

        val first = Rules.legalMoves(position)
        for (m1 in first) {
            val p1 = Rules.apply(position, m1)
            if (p1.board.contentEquals(seen)) return commit(listOf(m1))
        }
        for (m1 in first) {
            val p1 = Rules.apply(position, m1)
            for (m2 in Rules.legalMoves(p1)) {
                val p2 = Rules.apply(p1, m2)
                if (p2.board.contentEquals(seen)) return commit(listOf(m1, m2))
            }
        }
        return null
    }

    private fun commit(seq: List<Move>): List<Played> {
        val out = ArrayList<Played>(seq.size)
        for (m in seq) {
            out.add(Played(m, position.whiteToMove, describe(position, m)))
            position = Rules.apply(position, m)
            uciMoves.add(m.uci())
        }
        return out
    }

    private fun describe(p: Position, m: Move): String {
        val names = mapOf(
            'P' to "Pawn", 'N' to "Knight", 'B' to "Bishop",
            'R' to "Rook", 'Q' to "Queen", 'K' to "King"
        )
        val piece = p.board[m.from]
        val up = piece.uppercaseChar()
        if (up == 'K' && abs(m.to - m.from) == 2) return if (m.to > m.from) "O-O" else "O-O-O"
        val capture = p.board[m.to] != '.' || (up == 'P' && (m.from and 7) != (m.to and 7))
        val promo = if (m.promo != NO_PROMO) "=" + m.promo.uppercaseChar() else ""
        val sep = if (capture) "x" else "-"
        return "${names[up]} ${sqName(m.from)}$sep${sqName(m.to)}$promo"
    }
}

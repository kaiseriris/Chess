package dev.bench.chesslens

import kotlin.math.abs

// Board layout: index = rank * 8 + file, a1 = 0, h8 = 63.
// Pieces: uppercase = white, lowercase = black, '.' = empty.

const val CASTLE_WK = 1
const val CASTLE_WQ = 2
const val CASTLE_BK = 4
const val CASTLE_BQ = 8
const val NO_PROMO = '\u0000'

data class Move(val from: Int, val to: Int, val promo: Char = NO_PROMO) {
    fun uci(): String = sqName(from) + sqName(to) + (if (promo != NO_PROMO) promo.toString() else "")
}

fun sqName(sq: Int): String = "" + ('a' + (sq and 7)) + ('1' + (sq shr 3))

fun sqFromName(s: String): Int = (s[0] - 'a') + (s[1] - '1') * 8

fun isWhitePiece(c: Char): Boolean = c in 'A'..'Z'

class Position(
    val board: CharArray,
    val whiteToMove: Boolean,
    val castling: Int,
    val ep: Int
) {
    companion object {
        fun start(): Position {
            val b = CharArray(64) { '.' }
            val back = "RNBQKBNR"
            for (f in 0 until 8) {
                b[f] = back[f]
                b[8 + f] = 'P'
                b[48 + f] = 'p'
                b[56 + f] = back[f].lowercaseChar()
            }
            return Position(b, true, CASTLE_WK or CASTLE_WQ or CASTLE_BK or CASTLE_BQ, -1)
        }
    }
}

object Rules {
    private val KNIGHT = arrayOf(
        intArrayOf(1, 2), intArrayOf(2, 1), intArrayOf(2, -1), intArrayOf(1, -2),
        intArrayOf(-1, -2), intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, 2)
    )
    private val KING = arrayOf(
        intArrayOf(1, 0), intArrayOf(1, 1), intArrayOf(0, 1), intArrayOf(-1, 1),
        intArrayOf(-1, 0), intArrayOf(-1, -1), intArrayOf(0, -1), intArrayOf(1, -1)
    )
    private val DIAG = arrayOf(
        intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1)
    )
    private val ORTH = arrayOf(
        intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1)
    )

    fun isAttacked(b: CharArray, sq: Int, byWhite: Boolean): Boolean {
        val f = sq and 7
        val r = sq shr 3

        val pawn = if (byWhite) 'P' else 'p'
        val pr = if (byWhite) r - 1 else r + 1
        if (pr in 0..7) {
            for (df in intArrayOf(-1, 1)) {
                val pf = f + df
                if (pf in 0..7 && b[pr * 8 + pf] == pawn) return true
            }
        }

        val knight = if (byWhite) 'N' else 'n'
        for (d in KNIGHT) {
            val nf = f + d[0]
            val nr = r + d[1]
            if (nf in 0..7 && nr in 0..7 && b[nr * 8 + nf] == knight) return true
        }

        val king = if (byWhite) 'K' else 'k'
        for (d in KING) {
            val nf = f + d[0]
            val nr = r + d[1]
            if (nf in 0..7 && nr in 0..7 && b[nr * 8 + nf] == king) return true
        }

        val bishop = if (byWhite) 'B' else 'b'
        val rook = if (byWhite) 'R' else 'r'
        val queen = if (byWhite) 'Q' else 'q'

        for (d in DIAG) {
            var nf = f + d[0]
            var nr = r + d[1]
            while (nf in 0..7 && nr in 0..7) {
                val c = b[nr * 8 + nf]
                if (c != '.') {
                    if (c == bishop || c == queen) return true
                    break
                }
                nf += d[0]
                nr += d[1]
            }
        }
        for (d in ORTH) {
            var nf = f + d[0]
            var nr = r + d[1]
            while (nf in 0..7 && nr in 0..7) {
                val c = b[nr * 8 + nf]
                if (c != '.') {
                    if (c == rook || c == queen) return true
                    break
                }
                nf += d[0]
                nr += d[1]
            }
        }
        return false
    }

    private fun stepMoves(
        b: CharArray, sq: Int, white: Boolean, dirs: Array<IntArray>, out: MutableList<Move>
    ) {
        val f = sq and 7
        val r = sq shr 3
        for (d in dirs) {
            val nf = f + d[0]
            val nr = r + d[1]
            if (nf !in 0..7 || nr !in 0..7) continue
            val t = nr * 8 + nf
            val tc = b[t]
            if (tc == '.' || isWhitePiece(tc) != white) out.add(Move(sq, t))
        }
    }

    private fun slideMoves(
        b: CharArray, sq: Int, white: Boolean, dirs: Array<IntArray>, out: MutableList<Move>
    ) {
        val f = sq and 7
        val r = sq shr 3
        for (d in dirs) {
            var nf = f + d[0]
            var nr = r + d[1]
            while (nf in 0..7 && nr in 0..7) {
                val t = nr * 8 + nf
                val tc = b[t]
                if (tc == '.') {
                    out.add(Move(sq, t))
                } else {
                    if (isWhitePiece(tc) != white) out.add(Move(sq, t))
                    break
                }
                nf += d[0]
                nr += d[1]
            }
        }
    }

    private fun addPawnMove(from: Int, to: Int, promotes: Boolean, out: MutableList<Move>) {
        if (promotes) {
            for (pc in charArrayOf('q', 'r', 'b', 'n')) out.add(Move(from, to, pc))
        } else {
            out.add(Move(from, to))
        }
    }

    private fun pawnMoves(p: Position, sq: Int, white: Boolean, out: MutableList<Move>) {
        val b = p.board
        val f = sq and 7
        val r = sq shr 3
        val dir = if (white) 1 else -1
        val startRank = if (white) 1 else 6
        val promoRank = if (white) 7 else 0
        val one = r + dir
        if (one !in 0..7) return

        if (b[one * 8 + f] == '.') {
            addPawnMove(sq, one * 8 + f, one == promoRank, out)
            val two = r + 2 * dir
            if (r == startRank && b[two * 8 + f] == '.') out.add(Move(sq, two * 8 + f))
        }
        for (df in intArrayOf(-1, 1)) {
            val nf = f + df
            if (nf !in 0..7) continue
            val t = one * 8 + nf
            val tc = b[t]
            if (tc != '.' && isWhitePiece(tc) != white) {
                addPawnMove(sq, t, one == promoRank, out)
            } else if (tc == '.' && t == p.ep) {
                out.add(Move(sq, t))
            }
        }
    }

    private fun castleMoves(p: Position, sq: Int, white: Boolean, out: MutableList<Move>) {
        val b = p.board
        val base = if (white) 0 else 56
        if (sq != base + 4) return
        val rook = if (white) 'R' else 'r'
        val ks = if (white) CASTLE_WK else CASTLE_BK
        val qs = if (white) CASTLE_WQ else CASTLE_BQ
        val enemy = !white

        if ((p.castling and ks) != 0 &&
            b[base + 5] == '.' && b[base + 6] == '.' && b[base + 7] == rook &&
            !isAttacked(b, base + 4, enemy) && !isAttacked(b, base + 5, enemy) &&
            !isAttacked(b, base + 6, enemy)
        ) {
            out.add(Move(sq, base + 6))
        }
        if ((p.castling and qs) != 0 &&
            b[base + 3] == '.' && b[base + 2] == '.' && b[base + 1] == '.' && b[base] == rook &&
            !isAttacked(b, base + 4, enemy) && !isAttacked(b, base + 3, enemy) &&
            !isAttacked(b, base + 2, enemy)
        ) {
            out.add(Move(sq, base + 2))
        }
    }

    private fun pseudoMoves(p: Position): List<Move> {
        val out = ArrayList<Move>(64)
        val b = p.board
        val white = p.whiteToMove
        for (sq in 0 until 64) {
            val c = b[sq]
            if (c == '.' || isWhitePiece(c) != white) continue
            when (c.uppercaseChar()) {
                'P' -> pawnMoves(p, sq, white, out)
                'N' -> stepMoves(b, sq, white, KNIGHT, out)
                'K' -> {
                    stepMoves(b, sq, white, KING, out)
                    castleMoves(p, sq, white, out)
                }
                'B' -> slideMoves(b, sq, white, DIAG, out)
                'R' -> slideMoves(b, sq, white, ORTH, out)
                'Q' -> {
                    slideMoves(b, sq, white, DIAG, out)
                    slideMoves(b, sq, white, ORTH, out)
                }
            }
        }
        return out
    }

    fun legalMoves(p: Position): List<Move> {
        val white = p.whiteToMove
        val kingChar = if (white) 'K' else 'k'
        val out = ArrayList<Move>(48)
        for (m in pseudoMoves(p)) {
            val np = apply(p, m)
            var ks = -1
            for (i in 0 until 64) {
                if (np.board[i] == kingChar) {
                    ks = i
                    break
                }
            }
            if (ks >= 0 && !isAttacked(np.board, ks, !white)) out.add(m)
        }
        return out
    }

    private fun rightsAfter(c: Int, sq: Int): Int = when (sq) {
        0 -> c and CASTLE_WQ.inv()
        7 -> c and CASTLE_WK.inv()
        4 -> c and (CASTLE_WK or CASTLE_WQ).inv()
        56 -> c and CASTLE_BQ.inv()
        63 -> c and CASTLE_BK.inv()
        60 -> c and (CASTLE_BK or CASTLE_BQ).inv()
        else -> c
    }

    fun apply(p: Position, m: Move): Position {
        val b = p.board.copyOf()
        val piece = b[m.from]
        val white = p.whiteToMove
        val up = piece.uppercaseChar()
        val target = b[m.to]

        b[m.from] = '.'
        if (up == 'P' && m.to == p.ep && target == '.' && (m.from and 7) != (m.to and 7)) {
            val capSq = if (white) m.to - 8 else m.to + 8
            b[capSq] = '.'
        }
        b[m.to] = if (m.promo != NO_PROMO) {
            if (white) m.promo.uppercaseChar() else m.promo
        } else {
            piece
        }
        if (up == 'K' && abs(m.to - m.from) == 2) {
            if (m.to > m.from) {
                b[m.to - 1] = b[m.to + 1]
                b[m.to + 1] = '.'
            } else {
                b[m.to + 1] = b[m.to - 2]
                b[m.to - 2] = '.'
            }
        }
        val ep = if (up == 'P' && abs(m.to - m.from) == 16) (m.from + m.to) / 2 else -1
        val castling = rightsAfter(rightsAfter(p.castling, m.from), m.to)
        return Position(b, !white, castling, ep)
    }
}

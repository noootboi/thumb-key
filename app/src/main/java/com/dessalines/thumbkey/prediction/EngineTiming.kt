package com.dessalines.thumbkey.prediction

import java.io.PrintWriter

/**
 * How long the keyboard waits for the prediction engine, kept as two counters and printed by
 * `dumpsys activity service` (which only the system and a USB debugging shell can run). Nothing
 * typed is kept, only how many calls there were and how long they took. Only the main thread
 * asks the engine, so the counters need no lock.
 */
object EngineTiming {
    /** The engine that loaded: Rust or Kotlin. */
    var engine = "none"
    private var barCalls = 0L
    private var barNanos = 0L
    private var spaceCalls = 0L
    private var spaceNanos = 0L

    /** Times one fill of the suggestion bar. */
    inline fun <T> bar(block: () -> T): T {
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            addBar(System.nanoTime() - start)
        }
    }

    /** Times the work after a space: the shortcut, the correction and the longer forms. */
    inline fun <T> space(block: () -> T): T {
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            addSpace(System.nanoTime() - start)
        }
    }

    fun addBar(nanos: Long) {
        barCalls++
        barNanos += nanos
    }

    fun addSpace(nanos: Long) {
        spaceCalls++
        spaceNanos += nanos
    }

    fun dump(out: PrintWriter) {
        out.println("prediction engine: $engine")
        out.println("bar calls: $barCalls, bar total us: ${barNanos / 1000}")
        out.println("space calls: $spaceCalls, space total us: ${spaceNanos / 1000}")
    }
}

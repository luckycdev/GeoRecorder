package com.example.georecorder.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter

/**
 * Buffered CSV writer. Producers call [write] from any thread (never blocks); a single
 * coroutine on Dispatchers.IO drains the channel and writes to disk.
 */
class CsvTelemetryWriter(file: File, scope: CoroutineScope) {

    private val channel = Channel<TelemetryRow>(Channel.UNLIMITED)

    @Volatile
    var error: Throwable? = null
        private set

    private val job: Job = scope.launch(Dispatchers.IO) {
        try {
            BufferedWriter(FileWriter(file), 64 * 1024).use { w ->
                w.write(CSV_HEADER)
                w.write("\n")
                var n = 0
                for (row in channel) {
                    w.write(row.toCsvLine())
                    w.write("\n")
                    if (++n % 200 == 0) w.flush()
                }
                w.flush()
            }
        } catch (t: Throwable) {
            error = t
            // Keep draining so producers never accumulate unbounded memory after a disk error.
            for (ignored in channel) { /* discard */ }
        }
    }

    fun write(row: TelemetryRow) {
        channel.trySend(row)
    }

    /** Stops accepting rows, writes everything queued, flushes and closes the file. */
    suspend fun close() {
        channel.close()
        job.join()
    }
}

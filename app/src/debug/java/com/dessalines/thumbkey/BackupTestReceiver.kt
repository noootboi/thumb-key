package com.dessalines.thumbkey

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.dessalines.thumbkey.db.AppDB
import com.dessalines.thumbkey.prediction.ForkBackup
import com.roomdbexportimport.RoomDBExportImport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * Debug builds only: makes or restores a settings backup at files/test-backup.zip, the same way
 * the Backup and restore screen does, so the emulator test can check the whole round trip.
 * `am broadcast -n <app>/com.dessalines.thumbkey.BackupTestReceiver --es action export|import`.
 * Writes what happened to files/test-backup-result.txt.
 */
class BackupTestReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val action = intent.getStringExtra("action") ?: return
        val app = context.applicationContext
        val file = Uri.fromFile(File(app.filesDir, "test-backup.zip"))
        val result = File(app.filesDir, "test-backup-result.txt")
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            result.writeText("$action started\n")
            val helper = RoomDBExportImport(AppDB.getDatabase(app).openHelper)
            val r =
                when (action) {
                    "export" -> ForkBackup.export(app, file) { helper.export(app, it) }
                    "import" -> ForkBackup.import(app, file) { helper.import(app, it, true) }
                    else -> Result.failure(IllegalArgumentException(action))
                }
            result.writeText("$action ${if (r.isSuccess) "ok" else "failed: ${r.exceptionOrNull()}"}\n")
            pending.finish()
        }
    }
}

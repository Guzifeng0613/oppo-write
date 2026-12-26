package com.guzifeng.oppowrite.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.TimeUnit

internal object LibrarySnapshots {
    private const val JOB = 0x494E4B
    private val filename = Regex("""(daily|before)-(\d{4}-\d{2}-\d{2})(?:-[a-f0-9-]+)?\.zip""")

    data class Snapshot(val file: File, val date: LocalDate, val beforeRestore: Boolean)

    fun schedule(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(JOB) != null) return
        // Android batches periodic jobs. Foreground entry also checks for a missed day.
        val job = JobInfo.Builder(JOB, ComponentName(context, LibrarySnapshotJob::class.java))
            .setPersisted(true)
            .setRequiresStorageNotLow(true)
            .setPeriodic(TimeUnit.HOURS.toMillis(12))
            .build()
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) Log.w("InkIndex", "无法安排每日快照")
    }

    private fun directory(context: Context) = File(context.noBackupFilesDir, "library_snapshots").apply { mkdirs() }

    fun list(context: Context, today: LocalDate = LocalDate.now()): List<Snapshot> = synchronized(LibraryArchive.lock) {
        directory(context).listFiles().orEmpty().mapNotNull { file ->
            if (file.name.endsWith(".part")) {
                file.delete()
                return@mapNotNull null
            }
            val parts = filename.matchEntire(file.name)?.groupValues ?: return@mapNotNull null
            val date = runCatching { LocalDate.parse(parts[2]) }.getOrNull() ?: return@mapNotNull null
            if (!date.isAfter(today.minusDays(7))) {
                file.delete()
                return@mapNotNull null
            }
            Snapshot(file, date, parts[1] == "before")
        }.sortedWith(compareByDescending<Snapshot> { it.date }.thenByDescending { it.file.lastModified() })
    }

    fun daily(context: Context, today: LocalDate = LocalDate.now()): File? = synchronized(LibraryArchive.lock) {
        val snapshots = list(context, today)
        if (snapshots.any { it.date == today && !it.beforeRestore }) return@synchronized null
        create(context, "daily-$today.zip")
    }

    internal fun checkpoint(context: Context, recovered: Map<String, File>) = synchronized(LibraryArchive.lock) {
        list(context)
        create(context, "before-${LocalDate.now()}-${UUID.randomUUID()}.zip", recovered)
    }

    private fun create(context: Context, name: String, recovered: Map<String, File> = emptyMap()): File? {
        val db = IndexDatabase.get(context).readableDatabase
        val hasContent = db.rawQuery("""SELECT EXISTS(SELECT 1 FROM documents) OR EXISTS(SELECT 1 FROM folders)
            OR EXISTS(SELECT 1 FROM saved_searches) OR EXISTS(SELECT 1 FROM term_pairs)
            OR EXISTS(SELECT 1 FROM trash)""", null).use { it.moveToFirst() && it.getInt(0) != 0 }
        if (!hasContent) return null
        val target = File(directory(context), name)
        val temp = File(target.parentFile, "$name.part")
        try {
            temp.outputStream().use { LibraryArchive.write(context, it, recovered) }
            check(temp.renameTo(target)) { "快照保存失败" }
            return target
        } finally {
            temp.delete()
        }
    }
}

class LibrarySnapshotJob : JobService() {
    @Volatile private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        worker = Thread({
            val retry = try {
                LibrarySnapshots.daily(applicationContext)
                false
            } catch (error: Exception) {
                Log.w("InkIndex", "文库快照未完成", error)
                true
            }
            val current = Thread.currentThread()
            mainExecutor.execute {
                if (worker === current && !current.isInterrupted) {
                    worker = null
                    jobFinished(params, retry)
                }
            }
        }, "LibrarySnapshot")
        worker!!.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.interrupt()
        worker = null
        return true
    }
}

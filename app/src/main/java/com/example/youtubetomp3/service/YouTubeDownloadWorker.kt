package com.example.youtubetomp3.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.youtubetomp3.R
import com.example.youtubetomp3.data.DownloadItem
import com.example.youtubetomp3.newpipe.NewPipeLinkProcessor
import com.example.youtubetomp3.repository.DownloadRepository
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface YouTubeDownloadDependencies {
    fun audioDownloadService(): AudioDownloadService
    fun newPipeLinkProcessor(): NewPipeLinkProcessor
    fun downloadRepository(): DownloadRepository
}

/** Persistent, user-visible download job. WorkManager resumes queued work after UI/activity changes. */
class YouTubeDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val dependencies by lazy {
        EntryPointAccessors.fromApplication(applicationContext, YouTubeDownloadDependencies::class.java)
    }

    @androidx.media3.common.util.UnstableApi
    override suspend fun doWork(): Result {
        val url = inputData.getString(KEY_URL)?.takeIf { it.isNotBlank() } ?: return Result.failure()
        val videoId = inputData.getString(KEY_VIDEO_ID) ?: extractVideoId(url)
        if (videoId != null) {
            val alreadyDownloaded = dependencies.downloadRepository().getAllDownloads()
                .any { it.youtubeUrl.contains(videoId) }
            if (alreadyDownloaded) return Result.success()
        }
        setForeground(createForegroundInfo("Preparing download", 0))
        setProgress(androidx.work.workDataOf(KEY_STAGE to STAGE_FETCHING, KEY_TITLE to "Fetching info"))

        return try {
            val processor = dependencies.newPipeLinkProcessor()
            DownloadConcurrency.run(applicationContext) {
                val audio = dependencies.audioDownloadService()
                val info = withContext(Dispatchers.IO) {
                    val handler = processor.normalizeVideoUrl(url)
                    processor.fetchStreamInfo(handler.url)
                }
                val title = info.name?.takeIf { it.isNotBlank() } ?: "YouTube audio"
                val thumbnail = info.thumbnails?.firstOrNull()?.url
                val durationMs = info.duration.takeIf { it > 0L }?.times(1000L)
                setProgressAsyncCompat(10, title, thumbnail, durationMs, STAGE_FETCHING)

                val lastProgress = java.util.concurrent.atomic.AtomicInteger(-1)
                val progressJobs = java.util.Collections.synchronizedList(mutableListOf<Job>())
                val callbackScope = CoroutineScope(currentCoroutineContext())
                val path = audio.downloadMP3FromYouTube(
                    youtubeUrl = url,
                    title = title,
                    onProgress = { fraction ->
                        val percent = (fraction.coerceIn(0f, 1f) * 100).toInt()
                        if (lastProgress.getAndSet(percent) != percent) {
                            val stage = when {
                                fraction < 0.25f -> STAGE_FETCHING
                                fraction < 0.60f -> STAGE_DOWNLOADING
                                else -> STAGE_CONVERTING
                            }
                            val job = callbackScope.launch {
                                setProgressAsyncCompat(percent, title, thumbnail, durationMs, stage)
                            }
                            synchronized(progressJobs) { progressJobs.add(job) }
                        }
                    },
                    streamInfo = info
                )
                synchronized(progressJobs) { progressJobs.toList() }.joinAll()
                val item = DownloadItem(
                    title = title,
                    artist = "Unknown Artist",
                    duration = durationMs?.let { com.example.youtubetomp3.util.formatTime(it) } ?: "Unknown",
                    filePath = path,
                    fileSize = audioFileSize(path),
                    youtubeUrl = url,
                    thumbnailUrl = thumbnail
                )
                dependencies.downloadRepository().insertDownload(item)
                Result.success()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (runAttemptCount < 3) Result.retry()
            else Result.failure(androidx.work.workDataOf(KEY_ERROR to (e.message ?: "Download failed")))
        }
    }

    private suspend fun setProgressAsyncCompat(
        percent: Int,
        title: String,
        thumbnailUrl: String?,
        durationMs: Long?,
        stage: String
    ) {
        setProgress(androidx.work.workDataOf(
            KEY_PROGRESS to percent,
            KEY_TITLE to title,
            KEY_THUMBNAIL to (thumbnailUrl ?: ""),
            KEY_DURATION_MS to (durationMs ?: 0L),
            KEY_STAGE to stage
        ))
        setForeground(createForegroundInfo(title, percent))
    }

    private fun audioFileSize(path: String): Long = try {
        val uri = android.net.Uri.parse(path)
        if (uri.scheme == "content") {
            applicationContext.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (index >= 0 && cursor.moveToFirst()) cursor.getLong(index) else 0L
            } ?: 0L
        } else {
            java.io.File(path).length()
        }
    } catch (_: Exception) { 0L }

    private fun extractVideoId(value: String): String? {
        val valid = Regex("^[A-Za-z0-9_-]{11}$")
        val trimmed = value.trim()
        if (valid.matches(trimmed)) return trimmed
        val uri = try { android.net.Uri.parse(trimmed) } catch (_: Exception) { return null }
        val queryId = uri.getQueryParameter("v")
        if (!queryId.isNullOrBlank() && valid.matches(queryId)) return queryId
        val segments = uri.pathSegments.orEmpty()
        val host = uri.host.orEmpty().lowercase()
        val candidate = when {
            host.endsWith("youtu.be") -> segments.firstOrNull()
            else -> {
                val index = segments.indexOfFirst { it.equals("shorts", true) || it.equals("embed", true) }
                segments.getOrNull(index + 1)
            }
        }
        return candidate?.takeIf { valid.matches(it) }
    }

    private fun createForegroundInfo(title: String, progress: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle("Downloading audio")
            .setContentText(title)
            .setProgress(100, progress, progress == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        val notificationId = (id.hashCode() and 0x7fffffff).coerceAtLeast(1)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    companion object {
        const val KEY_URL = "youtube_url"
        const val KEY_VIDEO_ID = "youtube_video_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_TITLE = "title"
        const val KEY_THUMBNAIL = "thumbnail_url"
        const val KEY_DURATION_MS = "duration_ms"
        const val KEY_STAGE = "stage"
        const val KEY_ERROR = "error"
        const val TAG = "youtube_download"
        const val UNIQUE_WORK_PREFIX = "youtube_download_"
        const val VIDEO_ID_TAG_PREFIX = "youtube_video_id_"
        const val STAGE_FETCHING = "fetching"
        const val STAGE_DOWNLOADING = "downloading"
        const val STAGE_CONVERTING = "converting"
        private const val CHANNEL_ID = "background_downloads"

        fun videoIdTag(videoId: String) = "$VIDEO_ID_TAG_PREFIX$videoId"
    }
}

/** One transfer on metered connections; up to three concurrently on unmetered Wi-Fi. */
private object DownloadConcurrency {
    private val meteredLock = Mutex()
    private val wifiSlots = Semaphore(3)

    suspend fun <T> run(context: Context, block: suspend () -> T): T {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = connectivity?.activeNetwork
        val capabilities = network?.let(connectivity::getNetworkCapabilities)
        val unmeteredWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            connectivity?.isActiveNetworkMetered == false
        return if (unmeteredWifi) {
            wifiSlots.acquire()
            try { block() } finally { wifiSlots.release() }
        } else {
            meteredLock.lock()
            try { block() } finally { meteredLock.unlock() }
        }
    }
}

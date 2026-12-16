package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.getComicInfo
import eu.kanade.tachiyomi.data.custom.DownloadDestinationResolver
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.LibraryUpdateNotifier
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.data.remoteftp.FtpDownloadDestination
import eu.kanade.tachiyomi.data.remoteftp.FtpUrlParser
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.NOMEDIA_FILE
import eu.kanade.tachiyomi.util.storage.saveTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.archive.ZipWriter
import mihon.core.metro.AppCoroutineScope
import mihon.data.cache.ChapterCache
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/**
 * This class is the one in charge of downloading chapters.
 *
 * Its queue contains the list of chapters to download.
 */
@Inject
@SingleIn(AppScope::class)
class Downloader(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val ftpDownloadDestination: FtpDownloadDestination,
    private val destinationResolver: DownloadDestinationResolver,
    private val chapterRepository: ChapterRepository,
    private val mangaRepository: MangaRepository,
    private val sourceManager: SourceManager,
    private val chapterCache: ChapterCache,
    private val downloadPreferences: DownloadPreferences,
    private val xml: XML,
    private val getCategories: GetCategories,
    private val getTracks: GetTracks,
    private val store: DownloadStore,
    private val notifier: DownloadNotifier,
) {
    /**
     * Queue where active downloads are kept.
     */
    private val _queueState = MutableStateFlow<List<Download>>(emptyList())
    val queueState = _queueState.asStateFlow()

    // Held by every start, stop and queue edit, which come from the main thread, the download worker and the
    // deletion jobs, so a check of isRunning can't interleave with another caller's start or stop
    private val lock = Mutex()

    // Kept when canceled, so the next job can wait for it to finish
    @Volatile
    private var downloaderJob: Job? = null

    /**
     * Whether the downloader is running.
     */
    val isRunning: Boolean
        get() = downloaderJob?.isActive ?: false

    /**
     * Whether the downloader is paused
     */
    @Volatile
    var isPaused: Boolean = false

    init {
        scope.launch(Dispatchers.Main, CoroutineStart.UNDISPATCHED) {
            addAllToQueue(withContext(Dispatchers.IO) { store.restore() })
        }
    }

    /**
     * Starts the downloader. It doesn't do anything if it's already running or there isn't anything
     * to download.
     *
     * @return true if the downloader is started, false otherwise.
     */
    suspend fun start(): Boolean = lock.withLock { startLocked() }

    /**
     * Stops the downloader.
     */
    suspend fun stop(reason: String? = null) = lock.withLock { stopLocked(reason) }

    // Download jobs check these under the lock: by the time they get it, chapters may have been queued or the
    // downloader stopped and started again, and that newer run must not be stopped
    private suspend fun stopIfFinished(owner: Job) = lock.withLock {
        if (downloaderJob === owner && owner.isActive && areAllDownloadsFinished()) stopLocked()
    }

    private suspend fun stopIfCurrent(owner: Job) = lock.withLock {
        if (downloaderJob === owner && owner.isActive) stopLocked()
    }

    /**
     * Pauses and stops the downloader, keeping the queue for a later start
     */
    suspend fun pause() = lock.withLock {
        pauseLocked()
        stopLocked()
    }

    /**
     * Removes everything from the queue.
     */
    suspend fun clearQueue() = lock.withLock {
        cancelDownloaderJob()

        internalClearQueue()
        notifier.dismissProgress()
    }

    private fun startLocked(): Boolean {
        if (isRunning || queueState.value.isEmpty()) {
            return false
        }

        val pending = queueState.value.filter { it.status != Download.State.DOWNLOADED }
        pending.forEach { if (it.status != Download.State.QUEUE) it.status = Download.State.QUEUE }

        isPaused = false

        launchDownloaderJob()

        return pending.isNotEmpty()
    }

    private fun stopLocked(reason: String? = null) {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.ERROR }

        if (reason != null) {
            notifier.onWarning(reason)
            return
        }

        if (isPaused && queueState.value.isNotEmpty()) {
            notifier.onPaused()
        } else {
            notifier.onComplete()
        }

        isPaused = false
    }

    private fun pauseLocked() {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.QUEUE }
        isPaused = true
    }

    /**
     * Prepares the subscriptions to start downloading.
     */
    private fun launchDownloaderJob() {
        if (isRunning) return

        val previousJob = downloaderJob
        downloaderJob = scope.launch {
            // Page writes block, so a canceled job can still be writing the pages this one would start on. Not
            // cancelable, so a job canceled while waiting still finishes after the one before it.
            withContext(NonCancellable) { previousJob?.join() }
            val owner = coroutineContext.job

            val activeDownloadsFlow = combine(
                queueState,
                downloadPreferences.parallelSourceLimit.changes(),
            ) { a, b -> a to b }.transformLatest { (queue, parallelCount) ->
                while (true) {
                    val activeDownloads = queue.asSequence()
                        // Ignore completed downloads, leave them in the queue
                        .filter { it.status.value <= Download.State.DOWNLOADING.value }
                        .groupBy { it.source }
                        .toList()
                        .take(parallelCount)
                        .map { (_, downloads) -> downloads.first() }
                    emit(activeDownloads)

                    if (activeDownloads.isEmpty()) break
                    // Suspend until a download enters the ERROR state
                    val activeDownloadsErroredFlow =
                        combine(activeDownloads.map(Download::statusFlow)) { states ->
                            states.contains(Download.State.ERROR)
                        }.filter { it }
                    activeDownloadsErroredFlow.first()
                }
            }
                .distinctUntilChanged()

            // Use supervisorScope to cancel child jobs when the downloader job is cancelled
            supervisorScope {
                val sourceJobs = mutableMapOf<HttpSource, Job>()
                val downloadJobs = ConcurrentHashMap<Download, Job>()

                // A source runs several of its chapters at once, so a removed one is stopped by itself
                launch {
                    queueState.collect { queue ->
                        downloadJobs.keys.filter { it !in queue }.forEach { downloadJobs.remove(it)?.cancel() }
                    }
                }

                activeDownloadsFlow.collectLatest { activeDownloads ->
                    val activeSources = activeDownloads.map { it.source }
                    val sourceJobsToStop = sourceJobs.filter { it.key !in activeSources }
                    sourceJobsToStop.forEach { (source, job) ->
                        job.cancel()
                        sourceJobs.remove(source)
                    }

                    val sourcesToStart = activeSources.filter { it !in sourceJobs }
                    sourcesToStart.forEach { source ->
                        sourceJobs[source] = launchSourceJob(source, downloadJobs, owner)
                    }
                }
            }
        }
    }

    /**
     * Downloads the queued chapters of [source] in queue order. They share the source's page slots, and the next
     * chapter starts once every page of the current one has a slot, so slots don't sit idle while a chapter's last
     * pages finish and it's archived.
     */
    private fun CoroutineScope.launchSourceJob(
        source: HttpSource,
        downloadJobs: MutableMap<Download, Job>,
        owner: Job,
    ) = launch(Dispatchers.IO) {
        val slots = Semaphore(downloadPreferences.parallelPageLimit.get())
        while (true) {
            // A canceled job can mark a chapter as downloading after it's been reset, so that counts as waiting too
            val download = queueState
                .map { queue ->
                    queue.firstOrNull {
                        it.source == source &&
                            (it.status == Download.State.QUEUE || it.status == Download.State.DOWNLOADING) &&
                            it !in downloadJobs
                    }
                }
                .filterNotNull()
                .first()
            val pagesStarted = CompletableDeferred<Unit>()
            val job = launchDownloadJob(download, slots, pagesStarted, owner)
            downloadJobs[download] = job
            job.invokeOnCompletion {
                downloadJobs.remove(download, job)
                // A job canceled before it starts never reaches its finally block
                pagesStarted.complete(Unit)
            }
            pagesStarted.await()
        }
    }

    private fun CoroutineScope.launchDownloadJob(
        download: Download,
        slots: Semaphore,
        pagesStarted: CompletableDeferred<Unit>,
        owner: Job,
    ) = launch(Dispatchers.IO) {
        try {
            // Removed from the queue between being picked and starting
            if (download !in queueState.value) return@launch

            downloadChapter(download, slots, pagesStarted)

            // Remove successful download from queue
            if (download.status == Download.State.DOWNLOADED) {
                removeFromQueue(download)
            }
            stopIfFinished(owner)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e)
            notifier.onError(e.message)
            stopIfCurrent(owner)
        } finally {
            // Also when the chapter fails before its pages, so the source moves on to the next one
            pagesStarted.complete(Unit)
        }
    }

    /**
     * Destroys the downloader subscriptions.
     */
    private fun cancelDownloaderJob() {
        downloaderJob?.cancel()
    }

    /**
     * Creates a download object for every chapter and adds them to the downloads queue.
     *
     * @param manga the manga of the chapters to download.
     * @param chapters the list of chapters to download.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     * @return true if the downloader should be started.
     */
    suspend fun queueChapters(manga: Manga, chapters: List<Chapter>, autoStart: Boolean): Boolean {
        if (chapters.isEmpty()) return false

        val source = sourceManager.get(manga.source) as? HttpSource ?: return false
        val wasEmpty = queueState.value.isEmpty()
        val chaptersToQueue = withContext(Dispatchers.IO) {
            val destination = destinationResolver.resolve(manga, source)
            // The standard downloads folder only counts when it is the
            // resolved destination; a chapter downloaded to a previous
            // destination must not block downloading it to the current one.
            val downloadedChapterIds = if (destination == DownloadDestinationResolver.Destination.Default &&
                !ftpDownloadDestination.isConfigured
            ) {
                provider.findDownloadedChapterIds(chapters, manga, source)
            } else {
                emptySet()
            }
            val defaultFtpDirectoryUrl = if (destination == DownloadDestinationResolver.Destination.Default) {
                ftpDownloadDestination.mangaDirectoryUrl(manga, source)
            } else {
                null
            }
            val queuedChapterIds = queueState.value.mapTo(HashSet()) { it.chapter.id }
            chapters
                // Filter out those already downloaded at the resolved destination.
                .filter {
                    !isAlreadyDownloadedAtDestination(
                        destination = destination,
                        chapterId = it.id,
                        chapterDirNames = provider.getValidChapterDirNames(it.name, it.scanlator, it.url),
                        defaultDownloadedChapterIds = downloadedChapterIds,
                        defaultFtpDirectoryUrl = defaultFtpDirectoryUrl,
                        localMarkerFile = DownloadDestinationResolver.markedLocalChapterFile(it.memo),
                        remoteMarkerUrl = ftpDownloadDestination.markedChapterUrl(it.memo),
                    )
                }
                .asSequence()
                // Add chapters to queue from the start.
                .sortedByDescending { it.sourceOrder }
                // Filter out those already enqueued.
                .filter { it.id !in queuedChapterIds }
                // Create a download for each one.
                .map { Download(source, manga, it) }
                .toList()
        }

        if (chaptersToQueue.isNotEmpty()) {
            addAllToQueue(chaptersToQueue)

            // Start downloader if needed
            if (autoStart && wasEmpty) {
                val queuedDownloads = queueState.value.count { it.source !is UnmeteredSource }
                val maxDownloadsFromSource = queueState.value
                    .groupBy { it.source }
                    .filterKeys { it !is UnmeteredSource }
                    .maxOfOrNull { it.value.size }
                    ?: 0
                if (
                    queuedDownloads > DOWNLOADS_QUEUED_WARNING_THRESHOLD ||
                    maxDownloadsFromSource > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
                ) {
                    notifier.onWarning(
                        context.stringResource(
                            MR.strings.download_queue_size_warning,
                            context.stringResource(MR.strings.app_name),
                        ),
                        WARNING_NOTIF_TIMEOUT_MS,
                        NotificationHandler.openUrl(context, LibraryUpdateNotifier.HELP_WARNING_URL),
                    )
                }
                return true
            }
        }
        return false
    }

    /** Fresh copy from the database, or null to fall back to the queued snapshot. */
    private suspend fun <T> freshOrSnapshot(read: suspend () -> T?): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logcat(LogPriority.WARN, e) { "Downloader: could not re-read queued manga/chapter" }
        null
    }

    /**
     * Downloads a chapter.
     *
     * @param download the chapter to be downloaded.
     * @param slots the page download slots of the chapter's source.
     * @param pagesStarted completed once every page has a slot.
     */
    private suspend fun downloadChapter(download: Download, slots: Semaphore, pagesStarted: CompletableDeferred<Unit>) {
        // The queue holds the manga/chapter as they were when queued; the
        // override, title or memo may have changed since, so resolve the
        // destination and write markers from fresh copies. The queued
        // Download itself is not mutated: it is a map key while downloading.
        val manga = freshOrSnapshot { mangaRepository.getMangaById(download.manga.id) } ?: download.manga
        val chapter = freshOrSnapshot { chapterRepository.getChapterById(download.chapter.id) } ?: download.chapter
        // Per-manga override and global library path win over the default
        // destination (configured FTP destination or storage downloads folder).
        val destination = destinationResolver.resolve(manga, download.source)
        val ftpDirectoryUrl = (destination as? DownloadDestinationResolver.Destination.Ftp)
            ?.mangaDirectoryUrl
        val localMangaDir = (destination as? DownloadDestinationResolver.Destination.Local)
            ?.mangaDirectory
        val ftpDestinationEnabled = ftpDirectoryUrl != null ||
            (destination == DownloadDestinationResolver.Destination.Default &&
                ftpDownloadDestination.isConfigured)
        val mangaDirResult = when {
            ftpDestinationEnabled ->
                provider.getFtpStagingMangaDir(manga.id, download.source)
            localMangaDir != null -> withContext(Dispatchers.IO) {
                if (!localMangaDir.isDirectory && !localMangaDir.mkdirs()) {
                    Result.failure(java.io.IOException("Could not create download manga directory"))
                } else {
                    UniFile.fromFile(localMangaDir)
                        ?.let { Result.success(it) }
                        ?: Result.failure(java.io.IOException("Could not access download manga directory"))
                }
            }
            else -> provider.getMangaDir(manga.title, download.source)
        }
        val mangaDir = mangaDirResult.getOrElse { e ->
            download.status = Download.State.ERROR
            notifier.onError(e.message, chapter.name, manga.title, manga.id)
            return
        }

        // Pages are always staged in the app's own isolated storage (the FTP
        // staging folder, or the local staging folder for local/default
        // destinations) and only the finished chapter is committed to the
        // manga folder. Temporary files therefore never live in, and are
        // never deleted from, a folder the user pointed the app at; a `_tmp`
        // folder left in a manga folder by an older version is left
        // untouched, never deleted.
        val stagingDir = if (ftpDestinationEnabled) {
            mangaDir
        } else {
            provider.getLocalStagingMangaDir(manga.id, download.source).getOrElse { e ->
                download.status = Download.State.ERROR
                notifier.onError(e.message, chapter.name, manga.title, manga.id)
                return
            }
        }

        val availSpace = DiskUtil.getAvailableStorageSpace(mangaDir)
        if (availSpace != -1L && availSpace < MIN_DISK_SPACE) {
            download.status = Download.State.ERROR
            notifier.onError(
                context.stringResource(MR.strings.download_insufficient_space),
                chapter.name,
                manga.title,
                manga.id,
            )
            return
        }

        val chapterDirname = provider.getChapterDirName(
            chapter.name,
            chapter.scanlator,
            chapter.url,
        )

        // Being stopped after the download is moved into place but before it's indexed leaves a finished download
        // on disk that is still queued, and downloading it again would save a second copy next to it
        val resolvedFtpDirectoryUrl = ftpDirectoryUrl
            ?: ftpDownloadDestination.mangaDirectoryUrl(manga, download.source)
        if (ftpDestinationEnabled &&
            isRemoteMarkerInDirectory(
                ftpDownloadDestination.markedChapterUrl(chapter.memo),
                resolvedFtpDirectoryUrl,
            )
        ) {
            cache.addRemoteChapter(manga, chapter)
            // Isolated FTP staging only; the remote chapter stays untouched.
            stagingDir.findFile("$chapterDirname.cbz")?.delete()
            stagingDir.findFile(chapterDirname + TMP_DIR_SUFFIX)?.delete()
            download.status = Download.State.DOWNLOADED
            return
        }

        if (ftpDestinationEnabled) {
            val stagedArchive = mangaDir.findFile("$chapterDirname.cbz")
            if (stagedArchive != null) {
                uploadStagedChapter(
                    manga,
                    chapter,
                    download.source,
                    mangaDir,
                    chapterDirname,
                    stagedArchive,
                    ftpDirectoryUrl,
                )
                download.status = Download.State.DOWNLOADED
                return
            }
        } else if (mangaDir.findFile("$chapterDirname.cbz") != null || mangaDir.findFile(chapterDirname) != null) {
            // The chapter already exists: adopt it as-is, never overwrite
            // it. Only the isolated staging copy is cleaned up.
            stagingDir.findFile(chapterDirname + TMP_DIR_SUFFIX)?.delete()
            stagingDir.findFile("$chapterDirname.cbz")?.delete()
            if (localMangaDir != null) {
                markLocalChapterFile(chapter, localMangaDir, chapterDirname)
            }
            cache.addChapter(chapterDirname, mangaDir, manga)
            download.status = Download.State.DOWNLOADED
            return
        }

        val tmpDir = stagingDir.findFile(chapterDirname + TMP_DIR_SUFFIX)
            ?: stagingDir.createDirectory(chapterDirname + TMP_DIR_SUFFIX)
            ?: error("Could not create chapter staging directory")

        try {
            // If the page list already exists, start from the file
            val pageList = download.pages ?: run {
                // Otherwise, pull page list from network and add them to download object
                val pages = download.source.getPageList(chapter.toSChapter())

                if (pages.isEmpty()) {
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }
                // Don't trust index from source
                val reIndexedPages = pages.mapIndexed { index, page ->
                    Page(index, page.url, page.imageUrl, page.musicKey)
                }
                download.pages = reIndexedPages
                reIndexedPages
            }

            download.status = Download.State.DOWNLOADING

            // Start downloading images, consider we can have downloaded images already
            coroutineScope {
                pageList.forEachIndexed { index, page ->
                    slots.acquire()
                    // Released on completion, since a page canceled before it starts never runs its body
                    launch(Dispatchers.IO) {
                        // Fetch image URL if necessary
                        if (page.imageUrl.isNullOrEmpty()) {
                            page.status = Page.State.LoadPage
                            try {
                                page.imageUrl = download.source.getImageUrl(page)
                            } catch (e: Throwable) {
                                page.status = Page.State.Error(e)
                            }
                        }

                        getOrDownloadImage(page, index + 1, download, manga, chapter, tmpDir)
                        notifier.onProgressChange(download)
                    }.invokeOnCompletion { slots.release() }
                }
                pagesStarted.complete(Unit)
            }

            // Do after download completes

            if (!isDownloadSuccessful(download, tmpDir)) {
                download.status = Download.State.ERROR
                return
            }

            createComicInfoFile(
                tmpDir,
                manga,
                chapter,
                download.source,
            )

            if (ftpDestinationEnabled) {
                // FTP copies are always CBZ so they remain streamable by the original reader.
                archiveChapter(stagingDir, chapterDirname, tmpDir)
                val stagedArchive = stagingDir.findFile("$chapterDirname.cbz")
                    ?: error("Could not find the staged CBZ after creating it")
                uploadStagedChapter(
                    manga,
                    chapter,
                    download.source,
                    stagingDir,
                    chapterDirname,
                    stagedArchive,
                    ftpDirectoryUrl,
                )
            } else if (downloadPreferences.saveChaptersAsCBZ.get()) {
                archiveChapter(stagingDir, chapterDirname, tmpDir)
                val stagedArchive = stagingDir.findFile("$chapterDirname.cbz")
                    ?: error("Could not find the staged CBZ after creating it")
                commitStagedChapterFile(stagedArchive, mangaDir, "$chapterDirname.cbz")
            } else {
                commitStagedChapterDirectory(tmpDir, mangaDir, chapterDirname)
            }
            if (!ftpDestinationEnabled) {
                if (localMangaDir != null) {
                    markLocalChapterFile(chapter, localMangaDir, chapterDirname)
                }
                cache.addChapter(chapterDirname, mangaDir, manga)
                // Only inside the chapter folder this download just created.
                DiskUtil.createNoMediaFile(
                    mangaDir.findFile(chapterDirname)?.takeIf { it.isDirectory },
                    context,
                )
            }

            download.status = Download.State.DOWNLOADED
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            // If the page list threw, it will resume here
            logcat(LogPriority.ERROR, error)
            download.status = Download.State.ERROR
            notifier.onError(error.message, chapter.name, manga.title, manga.id)
        }
    }

    /** Uploads an already-complete staged CBZ. The stage is removed only after FTP commit and DB marker succeed. */
    /**
     * Records the local file a chapter was downloaded to (per-manga override or
     * global library path), so the reader, the downloaded index and deletion
     * find it outside the standard downloads folder.
     */
    private suspend fun markLocalChapterFile(chapter: Chapter, mangaDir: File, chapterDirname: String) {
        val cbzFile = File(mangaDir, "$chapterDirname.cbz")
        val chapterFile = if (cbzFile.isFile) cbzFile else File(mangaDir, chapterDirname)
        if (!chapterFile.exists()) return
        chapterRepository.update(
            ChapterUpdate(chapter.id) {
                memo = DownloadDestinationResolver.memoWithLocalChapterFile(
                    chapter.memo,
                    chapterFile,
                )
            },
        )
    }

    private suspend fun uploadStagedChapter(
        manga: Manga,
        chapter: Chapter,
        source: HttpSource,
        stagingDir: UniFile,
        chapterDirname: String,
        stagedArchive: UniFile,
        ftpDirectoryUrl: String?,
    ) {
        val chapterFileName = "$chapterDirname.cbz"
        val expectedTargetUrl = if (ftpDirectoryUrl != null) {
            FtpUrlParser.parse(ftpDirectoryUrl).childUrl(chapterFileName)
        } else {
            ftpDownloadDestination.chapterUrl(manga, source, chapterFileName)
        }
        // Never overwrite a chapter that is already on the server: adopt it
        // as-is (e.g. an earlier upload whose marker write failed) and only
        // clean up the isolated staging copy.
        val existingSize = expectedTargetUrl?.let { ftpDownloadDestination.remoteChapterSize(it) }
        val targetUrl = if (existingSize != null && expectedTargetUrl != null) {
            expectedTargetUrl
        } else if (ftpDirectoryUrl != null) {
            ftpDownloadDestination.uploadChapterToDirectory(
                directoryUrl = ftpDirectoryUrl,
                chapterFileName = chapterFileName,
                input = stagedArchive.openInputStream(),
                overwrite = false,
            )
        } else {
            ftpDownloadDestination.uploadChapter(
                manga = manga,
                source = source,
                chapterFileName = chapterFileName,
                input = stagedArchive.openInputStream(),
                overwrite = false,
            )
        }
        chapterRepository.update(
            ChapterUpdate(chapter.id) {
                memo = ftpDownloadDestination.memoWithRemoteChapterUrl(chapter.memo, targetUrl)
            },
        )
        cache.addRemoteChapter(manga, chapter)
        // Isolated FTP staging only.
        stagedArchive.delete()
        stagingDir.findFile(chapterDirname + TMP_DIR_SUFFIX)?.delete()
    }

    /**
     * Commits a staged CBZ into the manga folder without ever overwriting an
     * existing chapter: an existing file is adopted as-is, otherwise the
     * copy lands under a unique temporary name created by this call and is
     * renamed into place, so a failed copy never leaves a partial chapter
     * behind. Only that unique temporary file (and the isolated staging
     * copy) is ever deleted here.
     */
    private fun commitStagedChapterFile(stagedArchive: UniFile, mangaDir: UniFile, fileName: String) {
        if (mangaDir.findFile(fileName) != null) {
            stagedArchive.delete()
            return
        }
        val temporary = mangaDir.createFile("$fileName.${UUID.randomUUID()}.tmp")
            ?: error("Could not create chapter file in the manga folder")
        try {
            stagedArchive.openInputStream().use { input ->
                temporary.openOutputStream().use { output -> input.copyTo(output) }
            }
            if (mangaDir.findFile(fileName) != null) {
                temporary.delete()
                stagedArchive.delete()
                return
            }
            if (!temporary.renameTo(fileName)) {
                error("Could not finalize chapter file in the manga folder")
            }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
        stagedArchive.delete()
    }

    /**
     * Folder-mode counterpart of [commitStagedChapterFile]: pages are copied
     * into a unique temporary folder created by this call inside the manga
     * folder and renamed into place; an existing chapter is adopted as-is
     * and never overwritten or merged into.
     */
    private fun commitStagedChapterDirectory(tmpDir: UniFile, mangaDir: UniFile, chapterDirname: String) {
        if (mangaDir.findFile(chapterDirname) != null || mangaDir.findFile("$chapterDirname.cbz") != null) {
            tmpDir.delete()
            return
        }
        val temporary = mangaDir.createDirectory("$chapterDirname.${UUID.randomUUID()}$TMP_DIR_SUFFIX")
            ?: error("Could not create chapter folder in the manga folder")
        try {
            tmpDir.listFiles().orEmpty().forEach { file ->
                val name = file.name ?: error("Staged page without a name")
                if (file.isDirectory) error("Unexpected folder inside chapter staging")
                val copy = temporary.createFile(name)
                    ?: error("Could not create page file in the manga folder")
                file.openInputStream().use { input ->
                    copy.openOutputStream().use { output -> input.copyTo(output) }
                }
            }
            if (mangaDir.findFile(chapterDirname) != null) {
                temporary.delete()
                tmpDir.delete()
                return
            }
            if (!temporary.renameTo(chapterDirname)) {
                error("Could not finalize chapter folder in the manga folder")
            }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
        tmpDir.delete()
    }

    /**
     * Gets the image from the filesystem if it exists or downloads it otherwise.
     *
     * @param page the page to download.
     * @param pageNumber the position of the page in the chapter, from 1.
     * @param download the download of the page.
     * @param tmpDir the temporary directory of the download.
     */
    private suspend fun getOrDownloadImage(
        page: Page,
        pageNumber: Int,
        download: Download,
        manga: Manga,
        chapter: Chapter,
        tmpDir: UniFile,
    ) {
        // If the image URL is empty, do nothing
        if (page.imageUrl == null) {
            return
        }

        val digitCount = (download.pages?.size ?: 0).toString().length.coerceAtLeast(3)
        val filename = "%0${digitCount}d".format(Locale.ENGLISH, pageNumber)

        // Try to find the image file
        val imageFile = tmpDir.listFiles()?.firstOrNull {
            isDownloadedPageImage(it.name ?: return@firstOrNull false, filename)
        }

        try {
            // If the image is already downloaded, do nothing. Otherwise download from network
            if (imageFile == null) {
                val _ = copyImageFromCache(page.imageUrl!!, tmpDir, filename)
                    ?: downloadImage(page, download.source, tmpDir, filename)
            }

            // When the page is ready, set progress (just in case) and status
            page.progress = 100
            page.status = Page.State.Ready
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // A cancelled image call fails its read with an IOException
            currentCoroutineContext().ensureActive()
            // Mark this page as error and allow to download the remaining
            page.progress = 0
            page.status = Page.State.Error(e)
            notifier.onError(e.message, chapter.name, manga.title, manga.id)
        }
    }

    /**
     * Downloads the image from network to a file in tmpDir.
     *
     * @param page the page to download.
     * @param source the source of the page.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun downloadImage(page: Page, source: HttpSource, tmpDir: UniFile, filename: String): UniFile {
        page.status = Page.State.DownloadImage
        page.progress = 0
        return flow {
            val file = tmpDir.findFile("$filename.tmp")
                ?: tmpDir.createFile("$filename.tmp")!!

            try {
                source.getImage(page, file.length()).use {
                    it.body.source().saveTo(
                        // If the server supports partial downloads (HTTP 206),
                        // append to the existing file.
                        // Otherwise, start from scratch and overwrite the file.
                        stream = file.openOutputStream(it.code == 206),
                    )
                    val extension = getImageExtension(it, file)
                    file.renameTo("$filename.$extension")
                }
            } catch (e: HttpException) {
                if (e.code == 416) {
                    file.delete()
                }
                throw e
            }
            emit(file)
        }
            // Retry 3 times, waiting 2, 4 and 8 seconds between attempts.
            .retryWhen { _, attempt ->
                if (attempt < 3) {
                    delay((2L shl attempt.toInt()).seconds)
                    true
                } else {
                    false
                }
            }
            .first()
    }

    /**
     * Copies the image from cache to file in tmpDir, or returns null when it isn't cached.
     *
     * @param imageUrl the url of the image.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun copyImageFromCache(imageUrl: String, tmpDir: UniFile, filename: String): UniFile? {
        val tmpFile = chapterCache.openImage(imageUrl)?.use { input ->
            // Delete temp file if it exists
            tmpDir.findFile("$filename.tmp")?.delete()
            tmpDir.createFile("$filename.tmp")!!.also { tmpFile ->
                tmpFile.openOutputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } ?: return null
        chapterCache.removeImage(imageUrl)
        val extension = tmpFile.openInputStream().use { ImageUtil.findImageType(it) } ?: return tmpFile
        tmpFile.renameTo("$filename.${extension.extension}")
        return tmpFile
    }

    /**
     * Returns the extension of the downloaded image from the network response, or if it's null,
     * analyze the file. If everything fails, assume it's a jpg.
     *
     * @param response the network response of the image.
     * @param file the file where the image is already downloaded.
     */
    private fun getImageExtension(response: Response, file: UniFile): String {
        val mime = response.body.contentType()?.run { if (type == "image") "image/$subtype" else null }
        return ImageUtil.getExtensionFromMimeType(mime) { file.openInputStream() }
    }

    /**
     * Checks if the download was successful.
     *
     * @param download the download to check.
     * @param tmpDir the directory where the download is currently stored.
     */
    private fun isDownloadSuccessful(
        download: Download,
        tmpDir: UniFile,
    ): Boolean {
        // Page list hasn't been initialized
        val downloadPageCount = download.pages?.size ?: return false

        // Ensure that all pages have been downloaded
        if (download.downloadedImages != downloadPageCount) {
            return false
        }

        // Ensure that the chapter folder has all the pages
        val downloadedImagesCount = tmpDir.listFiles().orEmpty().count {
            val fileName = it.name.orEmpty()
            when {
                fileName in listOf(COMIC_INFO_FILE, NOMEDIA_FILE) -> false
                fileName.endsWith(".tmp") -> false
                // Only count the first split page and not the others
                fileName.contains("__") && !fileName.endsWith("__001.jpg") -> false
                else -> true
            }
        }
        return downloadedImagesCount == downloadPageCount
    }

    /**
     * Checks if the file name matches a downloaded page image.
     *
     * @param fileName Name of the file to check
     * @param pagePrefix Expected page prefix (e.g., "001")
     */
    private fun isDownloadedPageImage(fileName: String, pagePrefix: String): Boolean =
        !fileName.endsWith(".tmp") && (
            fileName.startsWith("$pagePrefix.") ||
                fileName.startsWith("${pagePrefix}__001.")
            )

    /**
     * Archive the chapter pages as a CBZ.
     */
    /**
     * Archives the staged pages as a CBZ. [stagingDir] and [tmpDir] are
     * always inside the app's isolated staging storage, never in a user
     * folder, so replacing a stale staged archive and removing the staged
     * pages cannot delete user files.
     */
    private fun archiveChapter(
        stagingDir: UniFile,
        dirname: String,
        tmpDir: UniFile,
    ) {
        stagingDir.findFile("$dirname.cbz$TMP_DIR_SUFFIX")?.delete()
        val zip = stagingDir.createFile("$dirname.cbz$TMP_DIR_SUFFIX")
            ?: throw Exception(context.stringResource(MR.strings.download_cbz_create_error))
        ZipWriter(context, zip).use { writer ->
            tmpDir.listFiles()?.forEach { file ->
                writer.write(file)
            }
        }
        stagingDir.findFile("$dirname.cbz")?.delete()
        if (!zip.renameTo("$dirname.cbz")) {
            error("Could not finalize staged CBZ")
        }
        tmpDir.delete()
    }

    /**
     * Creates a ComicInfo.xml file inside the given directory.
     */
    private suspend fun createComicInfoFile(
        dir: UniFile,
        manga: Manga,
        chapter: Chapter,
        source: HttpSource,
    ) {
        val categories = getCategories.await(manga.id).map { it.name.trim() }.takeUnless { it.isEmpty() }
        val urls = getTracks.await(manga.id)
            .mapNotNull { track ->
                track.remoteUrl.takeUnless { url -> url.isBlank() }?.trim()
            }
            .plus(source.getChapterUrl(chapter.toSChapter()).trim())
            .distinct()

        val comicInfo = getComicInfo(
            manga,
            chapter,
            urls,
            categories,
            source.name,
        )

        // Replace the staged copy; dir is the isolated staging folder, so
        // a ComicInfo.xml in a user folder is never deleted or rewritten.
        dir.findFile(COMIC_INFO_FILE)?.delete()
        dir.createFile(COMIC_INFO_FILE)!!.openOutputStream().use {
            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
            it.write(comicInfoString.toByteArray())
        }
    }

    /**
     * Returns true if all the queued downloads are in DOWNLOADED or ERROR state.
     */
    private fun areAllDownloadsFinished(): Boolean {
        return queueState.value.none { it.status.value <= Download.State.DOWNLOADING.value }
    }

    private fun addAllToQueue(downloads: List<Download>) {
        _queueState.update { queue ->
            // Callers filter off the queue's thread, so a chapter may have been queued in the meantime
            val queuedChapterIds = queue.mapTo(HashSet()) { it.chapter.id }
            val toAdd = downloads.filter { it.chapter.id !in queuedChapterIds }
            toAdd.forEach { download ->
                download.status = Download.State.QUEUE
            }
            store.addAll(toAdd)
            queue + toAdd
        }
    }

    private fun removeFromQueue(download: Download) {
        _queueState.update {
            store.remove(download)
            if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                download.status = Download.State.NOT_DOWNLOADED
            }
            it - download
        }
    }

    private inline fun removeFromQueueIf(predicate: (Download) -> Boolean) {
        _queueState.update { queue ->
            val downloads = queue.filter { predicate(it) }
            store.removeAll(downloads)
            downloads.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            queue - downloads
        }
    }

    private fun removeFromQueue(chapters: List<Chapter>) {
        val chapterIds = chapters.map { it.id }
        removeFromQueueIf { it.chapter.id in chapterIds }
    }

    suspend fun removeFromQueue(manga: Manga) = lock.withLock {
        removeFromQueueIf { it.manga.id == manga.id }
    }

    private fun internalClearQueue() {
        _queueState.update {
            it.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            store.clear()
            emptyList()
        }
    }

    /**
     * Replaces the queue with [transform] applied to the current queue. It runs under the lock, so downloads
     * queued or removed meanwhile aren't lost to a stale copy of the queue.
     */
    suspend fun updateQueue(transform: (List<Download>) -> List<Download>) = editQueue {
        // One update, since chapters are queued without the lock
        _queueState.update { queue ->
            val downloads = transform(queue).distinctBy { it.chapter.id }
            val kept = downloads.mapTo(HashSet()) { it.chapter.id }
            queue.forEach { download ->
                if (download.chapter.id !in kept &&
                    (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE)
                ) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            downloads.forEach { it.status = Download.State.QUEUE }
            store.clear()
            store.addAll(downloads)
            downloads
        }
    }

    /**
     * Removes [chapters] from the queue, keeping the state of the downloads that stay.
     */
    suspend fun dequeue(chapters: List<Chapter>) = editQueue {
        removeFromQueue(chapters)
    }

    private suspend inline fun editQueue(edit: () -> Unit) = lock.withLock {
        val wasRunning = isRunning
        if (wasRunning) pauseLocked()

        edit()

        if (wasRunning) {
            if (queueState.value.isEmpty()) {
                stopLocked()
            } else {
                val _ = startLocked()
            }
        }
    }

    companion object {
        /**
         * Whether the chapter already exists at the resolved [destination].
         * Markers and indexes from other destinations don't count: a chapter
         * downloaded before the destination changed is downloaded again to
         * the current one.
         */
        internal fun isAlreadyDownloadedAtDestination(
            destination: DownloadDestinationResolver.Destination,
            chapterId: Long,
            chapterDirNames: List<String>,
            defaultDownloadedChapterIds: Set<Long>,
            defaultFtpDirectoryUrl: String?,
            localMarkerFile: File?,
            remoteMarkerUrl: String?,
        ): Boolean = when (destination) {
            is DownloadDestinationResolver.Destination.Local -> {
                val mangaDir = destination.mangaDirectory
                chapterDirNames.any { dirName ->
                    File(mangaDir, "$dirName.cbz").isFile || File(mangaDir, dirName).isDirectory
                } || (localMarkerFile != null && localMarkerFile.exists() &&
                    isFileUnder(localMarkerFile, mangaDir))
            }
            is DownloadDestinationResolver.Destination.Ftp ->
                isRemoteMarkerInDirectory(remoteMarkerUrl, destination.mangaDirectoryUrl)
            DownloadDestinationResolver.Destination.Default ->
                if (defaultFtpDirectoryUrl != null) {
                    isRemoteMarkerInDirectory(remoteMarkerUrl, defaultFtpDirectoryUrl)
                } else {
                    chapterId in defaultDownloadedChapterIds
                }
        }

        /** Whether a remote chapter marker points inside [directoryUrl]. */
        internal fun isRemoteMarkerInDirectory(markerUrl: String?, directoryUrl: String?): Boolean {
            if (markerUrl.isNullOrBlank() || directoryUrl.isNullOrBlank()) return false
            return markerUrl.startsWith(directoryUrl.trimEnd('/') + "/")
        }

        private fun isFileUnder(file: File, directory: File): Boolean {
            val directoryPath = directory.canonicalPath
            return file.canonicalPath.startsWith(directoryPath + File.separator)
        }

        const val TMP_DIR_SUFFIX = "_tmp"
        const val WARNING_NOTIF_TIMEOUT_MS = 30_000L
        const val CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 15
        private const val DOWNLOADS_QUEUED_WARNING_THRESHOLD = 30
    }
}

// Arbitrary minimum required space to start a download: 200 MB
private const val MIN_DISK_SPACE = 200L * 1024 * 1024

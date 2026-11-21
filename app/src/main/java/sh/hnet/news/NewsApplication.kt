package sh.hnet.news

import android.os.LocaleList
import kotlinx.coroutines.CancellationException
import sh.hnet.news.notify.IconBadge
import android.content.res.Configuration
import sh.hnet.news.widget.WidgetRequest
import sh.hnet.news.widget.Widgets
import sh.hnet.news.backup.BackupManager
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import sh.hnet.news.data.Storage
import sh.hnet.news.data.SearchIndex
import sh.hnet.news.refresh.RefreshRequests
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.news.content.Blocks
import sh.hnet.news.content.ImageStore
import sh.hnet.news.data.ArticleDao
import sh.hnet.news.data.FeedRepository
import sh.hnet.news.data.NewsDatabase
import sh.hnet.news.feed.FeedFinder
import sh.hnet.news.feed.FeedIcons
import sh.hnet.news.net.HttpFetcher
import sh.hnet.news.net.SystemHttp
import sh.hnet.news.refresh.RefreshJobService
import sh.hnet.news.refresh.Refresher

class NewsApplication : Application() {
    /** Work that outlives a screen; lives as long as the process. */
    val appScope = CoroutineScope(SupervisorJob())

    val preferences: Preferences by lazy { Preferences(this) }

    val http: HttpFetcher by lazy { SystemHttp(this) }

    val finder: FeedFinder by lazy { FeedFinder(http) }

    val icons: FeedIcons by lazy { FeedIcons(this, http) }

    val images: ImageStore by lazy { ImageStore(this, http) }

    private val database: NewsDatabase by lazy { NewsDatabase.get(this) }

    val articles: ArticleDao by lazy { database.articleDao() }

    val feeds: FeedRepository by lazy {
        FeedRepository(database.feedDao(), icons, appScope).also {
            it.onPurge = { feedId -> storage.removeFeed(feedId) }
            it.onAdded = ::fetchFirst
        }
    }

    val storage: Storage by lazy { Storage(database.feedDao(), articles, images, preferences) }

    /** What a tap on a widget asked for (SPEC-widgets §7.2), until the app's pages take it. */
    val widgetRequest = MutableStateFlow<WidgetRequest?>(null)

    /** What the widgets were last drawn for: light or dark, the language, and the screen's density (their paddings and pictures are made in pixels). */
    private var drawnFor: Triple<Int, LocaleList, Int>? = null

    /** The theme, the language or the display size changed: the widgets' texts and pictures are made for the ones they were drawn in. Other changes (a rotation, a keyboard) leave them alone. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val now = Triple(newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK, newConfig.locales, newConfig.densityDpi)
        if (now != drawnFor) {
            // The first change after the start is drawn too: what the widgets show may be from another language
            drawnFor = now
            Widgets.update(this)
        }
    }

    /** An address shared to the app from a browser (SPEC §7.3), until the add page takes it. */
    val sharedAddress = MutableStateFlow<String?>(null)

    /** Memories that are not settings and survive Restore defaults: the last backup, the welcome having been seen. */
    val stamps: SharedPreferences by lazy { getSharedPreferences("stamps", MODE_PRIVATE) }

    val backup: BackupManager by lazy { BackupManager(this, database.feedDao(), articles, stamps) }

    val badge: IconBadge by lazy { IconBadge(this, preferences, articles, stamps) }

    val search: SearchIndex by lazy { SearchIndex(articles) }

    val refresher: Refresher by lazy { Refresher(database.feedDao(), articles, http, images, preferences, search, appScope).also {
            // Each on its own: one of them failing must not keep the others from running
            it.afterRun = {
                listOf<suspend () -> Unit>({ storage.removeOld() }, { Widgets.updateAndWait(this) }, { badge.update() }).forEach { step ->
                    try {
                        step()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Tried again after the next refresh
                    }
                }
            }
        }
    }

    /** How many of the app's screens are started: more than one when a page is shared to the app beside it, or in split screen. */
    private val screens = AtomicInteger()

    /**
     * Whether the app is on screen. The background refresh never runs then: articles arriving unseen
     * would join the list and be marked read with "Mark all as read" (the owner's rule of 21 Nov 2026).
     */
    val onScreen: Boolean get() = screens.get() > 0

    /** A background refresh was due, or cut short, while the app was on screen: it runs once the app leaves. */
    private val refreshMissed = AtomicBoolean(false)

    fun screenStarted() {
        screens.incrementAndGet()
    }

    /** @param changing The screen is only being made again (night mode, language): the app has not left */
    fun screenStopped(changing: Boolean) {
        if (screens.decrementAndGet() <= 0 && !changing) catchUpIfMissed()
    }

    /** A background refresh left out or stopped because the app is on screen; made up for at once if the app has left meanwhile. */
    fun missedRefresh() {
        refreshMissed.set(true)
        if (!onScreen) catchUpIfMissed()
    }

    private fun catchUpIfMissed() {
        if (refreshMissed.getAndSet(false)) appScope.launch { RefreshJobService.catchUp(this@NewsApplication, preferences.refreshSettings()) }
    }

    /** The refresh the background job started, while it runs: the app coming to the screen stops it. */
    @Volatile var backgroundRefresh: Job? = null

    val refreshRequests: RefreshRequests by lazy { RefreshRequests(this, preferences, refresher, appScope) }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            // Feeds unsubscribed just before the process went, whose Undo can't come any more
            feeds.purgeRemoved()
            // Articles a refresh was still fetching when the process went
            articles.endFetching()
            storage.removeOld()
            search.indexMissing()
            RefreshJobService.schedule(this@NewsApplication, preferences.refreshSettings())
        }
    }

    /** The first fetch of feeds just subscribed or imported, after the refresh under way if there is one. */
    private fun fetchFirst(feedIds: List<Long>) = refreshRequests.request(feedIds, afterCurrent = true)

}

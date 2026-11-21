package sh.hnet.news

import sh.hnet.news.widget.Widgets
import sh.hnet.news.widget.WidgetRequest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.launch
import sh.hnet.news.about.WhatsNew
import sh.hnet.news.refresh.RefreshJobService
import sh.hnet.news.ui.NewsApp
import sh.hnet.news.ui.theme.NewsTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            WhatsNew.recordStart(this)
            // Refresh when the app opens (SPEC §14.5), once per start of the activity
            val app = application as NewsApplication
            app.refreshRequests.onOpen()
        }
        if (savedInstanceState == null) share(intent)
        setContent {
            NewsTheme { NewsApp() }
        }
    }

    /** On screen the background refresh does not run: one under way stops here, keeping what it fetched, and is made up for when the app leaves. */
    override fun onStart() {
        super.onStart()
        val app = application as NewsApplication
        app.onScreen = true
        app.backgroundRefresh?.let { refresh ->
            if (refresh.isActive) {
                app.refreshMissed = true
                refresh.cancel()
            }
        }
    }

    /** Whatever was read, added or moved while the app was in front shows on the widgets when it leaves (SPEC-widgets §3.6). */
    override fun onStop() {
        super.onStop()
        val app = application as NewsApplication
        app.onScreen = false
        if (app.refreshMissed) {
            app.refreshMissed = false
            app.appScope.launch { RefreshJobService.catchUp(this@MainActivity, app.preferences.refreshSettings()) }
        }
        Widgets.update(this)
        // An article read from a widget is taken off the badge's number (SPEC-widgets §8.4)
        app.appScope.launch { app.badge.update() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        share(intent)
    }

    /** What the activity was started for, beyond showing the app: a widget's request, or "Share" on a page in a browser (SPEC §7.3), where the first address in the shared text goes to Add a feed. */
    private fun share(intent: Intent?) {
        // A tap on a widget (SPEC-widgets §7.2)
        WidgetRequest.of(intent?.data)?.let {
            val app = application as NewsApplication
            // The list is passed on the way to the article: that is not the list being seen, and the icon badge keeps its count
            if (it is WidgetRequest.Article) app.badge.passing = true
            app.widgetRequest.value = it
            return
        }
        if (intent?.action != Intent.ACTION_SEND) return
        val address = intent.getStringExtra(Intent.EXTRA_TEXT)?.let { Regex("""https?://\S+""", RegexOption.IGNORE_CASE).find(it)?.value } ?: return
        (application as NewsApplication).sharedAddress.value = address
    }
}

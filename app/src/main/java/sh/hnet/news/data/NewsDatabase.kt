package sh.hnet.news.data

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL

@Database(
    entities = [Folder::class, Feed::class, Article::class, ArticleContent::class, ArticleSearch::class],
    version = 6,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6, spec = AgedArticles::class)],
)
abstract class NewsDatabase : RoomDatabase() {
    abstract fun feedDao(): FeedDao
    abstract fun articleDao(): ArticleDao

    companion object {
        @Volatile private var instance: NewsDatabase? = null

        fun get(context: Context): NewsDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder<NewsDatabase>(context.applicationContext, "news.db")
                .setDriver(AndroidSQLiteDriver())
                .build()
                .also { instance = it }
        }
    }
}

/**
 * Version 5 did not say why an article was removed. One the feed named when it was already too old
 * was never listed, so its age was the reason: its row was empty from the start, a week or more
 * older than its first refresh. (A listed one without an author and a text looks the same.) The
 * others may have been removed by hand and stay so.
 */
class AgedArticles : AutoMigrationSpec {
    override suspend fun onPostMigrate(connection: SQLiteConnection) {
        connection.execSQL("UPDATE article SET aged = 1, read = 0 WHERE gone = 1 AND author IS NULL AND words = 0 AND firstSeen - published >= 604800000")
    }
}

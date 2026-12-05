package dev.dogetime.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One movie or episode the user finished, kept for their stats. Unlike watch_history, rows are
 * never removed: taking a title off Continue Watching doesn't lower the stats.
 *
 * Filled by a trigger on watch_history ([WATCH_LOG_TRIGGERS]) when a row is saved at or past
 * [dev.dogetime.domain.FINISHED_FRACTION], whoever saves it (playback, or sync from another
 * device). The first finish counts; watching it again doesn't add a row.
 */
@Entity(tableName = "watch_log")
data class WatchLogEntity(
    @PrimaryKey
    val watchKey: String,
    val id: Int,
    val type: String,
    val title: String,
    val posterUrl: String?,
    val season: Int?,
    val episode: Int?,
    val durationMs: Long,
    /** When it was finished (epoch milliseconds). */
    val finishedAt: Long,
)

/**
 * A calendar day (YYYY-MM-DD, local time) on which the app was opened, for the daily streak.
 * [pending] days haven't been sent to the account yet.
 */
@Entity(tableName = "activity_days")
data class ActivityDayEntity(
    @PrimaryKey
    val day: String,
    val pending: Boolean,
)

/**
 * Copy finished watch_history rows into watch_log. Created by [MIGRATION_6_7] on upgrade and by
 * [DatabaseCallback] on a new install. 0.9 is FINISHED_FRACTION.
 */
internal val WATCH_LOG_TRIGGERS = listOf("INSERT", "UPDATE").map { event ->
    "CREATE TRIGGER IF NOT EXISTS `watch_log_on_${event.lowercase()}` AFTER $event ON `watch_history` " +
        "WHEN NEW.`durationMs` > 0 AND NEW.`positionMs` >= NEW.`durationMs` * 0.9 BEGIN " +
        "INSERT OR IGNORE INTO `watch_log` (`watchKey`, `id`, `type`, `title`, `posterUrl`, `season`, `episode`, `durationMs`, `finishedAt`) " +
        "VALUES (NEW.`watchKey`, NEW.`id`, NEW.`type`, NEW.`title`, NEW.`posterUrl`, NEW.`season`, NEW.`episode`, NEW.`durationMs`, NEW.`lastWatchedAt`); END"
}

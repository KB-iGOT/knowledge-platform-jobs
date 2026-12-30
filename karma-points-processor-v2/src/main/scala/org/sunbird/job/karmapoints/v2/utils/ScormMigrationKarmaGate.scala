package org.sunbird.job.karmapoints.v2.utils

import org.slf4j.LoggerFactory
import org.sunbird.job.Metrics
import org.sunbird.job.karmapoints.v2.config.KarmaPointsV2Config
import org.sunbird.job.karmapoints.v2.domain.UnifiedEvent
import org.sunbird.job.karmapoints.v2.storage.CassandraUtil

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths, StandardOpenOption}
import java.time.Instant

/**
 * Blocks course-completion karma points for user/course pairs listed in
 * `sunbird_courses.scorm_migration_no_karma`: a row there means "do not award".
 * Every skip is logged under a dedicated logger name and appended to a CSV file.
 */
class ScormMigrationKarmaGate(config: KarmaPointsV2Config, cassandraUtil: CassandraUtil) {

  private[this] val skipLogger = LoggerFactory.getLogger(ScormMigrationKarmaGate.SkipLoggerName)

  /** True if points must not be awarded; the skip has then already been logged, recorded and counted. */
  def shouldSkip(userId: String, courseId: String, event: UnifiedEvent)(implicit metrics: Metrics): Boolean = {
    if (!cassandraUtil.isScormMigrationNoKarma(userId, courseId)) return false

    // Left blank when the producer sent no ets, rather than passing processing time off as event time.
    val eventTime = if (event.ets > 0) Instant.ofEpochMilli(event.ets).toString else ""
    skipLogger.info(s"SCORM_MIGRATION_KARMA_SKIPPED userId=$userId, courseId=$courseId, " +
      s"eventTime=$eventTime, eventType=${event.eventType}")
    try {
      ScormMigrationKarmaGate.append(Paths.get(config.scormMigrationSkippedFilePath), userId, courseId, eventTime)
    } catch {
      // The file is an audit aid: failing to write it must not restart the job. The log line above still has the data.
      case ex: Exception =>
        skipLogger.error(s"Could not write skipped entry to ${config.scormMigrationSkippedFilePath}: " +
          s"userId=$userId, courseId=$courseId, eventTime=$eventTime", ex)
    }
    metrics.incCounter(config.skippedEventCount)
    true
  }
}

object ScormMigrationKarmaGate {
  val SkipLoggerName = "scorm-migration-karma-skipped"
  private val Header = "userid,courseid,event_time\n"

  /** Synchronized because all subtasks in a TaskManager share the same file. */
  private[v2] def append(path: Path, userId: String, courseId: String, eventTime: String): Unit = synchronized {
    Option(path.getParent).foreach(dir => if (!Files.exists(dir)) Files.createDirectories(dir))
    val header = if (Files.exists(path) && Files.size(path) > 0) "" else Header
    Files.write(path, s"$header$userId,$courseId,$eventTime\n".getBytes(StandardCharsets.UTF_8),
      StandardOpenOption.CREATE, StandardOpenOption.APPEND)
  }
}

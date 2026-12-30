package org.sunbird.job.karmapoints.v2.utils

import org.slf4j.LoggerFactory
import org.sunbird.job.Metrics
import org.sunbird.job.karmapoints.v2.config.KarmaPointsV2Config
import org.sunbird.job.karmapoints.v2.domain.UnifiedEvent
import org.sunbird.job.karmapoints.v2.storage.CassandraUtil

import java.time.Instant

/**
 * Blocks course-completion karma points for user/course pairs listed in
 * `sunbird_courses.scorm_migration_no_karma`: a row there means "do not award".
 * Every skip is logged under a dedicated logger name.
 */
class ScormMigrationKarmaGate(config: KarmaPointsV2Config, cassandraUtil: CassandraUtil) {

  private[this] val skipLogger = LoggerFactory.getLogger(ScormMigrationKarmaGate.SkipLoggerName)

  /** True if points must not be awarded; the skip has then already been logged and counted. */
  def shouldSkip(userId: String, courseId: String, event: UnifiedEvent)(implicit metrics: Metrics): Boolean = {
    if (!cassandraUtil.isScormMigrationNoKarma(userId, courseId)) return false

    // Left blank when the producer sent no ets, rather than passing processing time off as event time.
    val eventTime = if (event.ets > 0) Instant.ofEpochMilli(event.ets).toString else ""
    skipLogger.info(s"SCORM_MIGRATION_KARMA_SKIPPED userId=$userId, courseId=$courseId, " +
      s"eventTime=$eventTime, eventType=${event.eventType}")
    metrics.incCounter(config.skippedEventCount)
    true
  }
}

object ScormMigrationKarmaGate {
  val SkipLoggerName = "scorm-migration-karma-skipped"
}

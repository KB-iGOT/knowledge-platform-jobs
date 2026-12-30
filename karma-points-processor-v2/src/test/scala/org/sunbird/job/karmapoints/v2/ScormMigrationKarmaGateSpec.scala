package org.sunbird.job.karmapoints.v2

import com.typesafe.config.{ConfigFactory, ConfigValueFactory}
import org.mockito.ArgumentMatchers.{any, anyInt, anyLong, anyString}
import org.mockito.Mockito._
import org.scalatest.{BeforeAndAfterEach, FlatSpec, Matchers}
import org.sunbird.job.Metrics
import org.sunbird.job.karmapoints.v2.config.KarmaPointsV2Config
import org.sunbird.job.karmapoints.v2.domain.UnifiedEvent
import org.sunbird.job.karmapoints.v2.handlers.{ACBPClaimHandler, CourseCompletionHandler}
import org.sunbird.job.karmapoints.v2.storage.{CassandraUtil, RedisUtil}
import org.sunbird.job.karmapoints.v2.utils.ExternalServiceClient
import org.sunbird.job.util.JSONUtil

import java.nio.file.{Files, Path}
import java.util
import scala.collection.JavaConverters._

class ScormMigrationKarmaGateSpec extends FlatSpec with Matchers with BeforeAndAfterEach {

  private var file: Path = _
  private var config: KarmaPointsV2Config = _
  private var cassandra: CassandraUtil = _
  private var redis: RedisUtil = _
  private var external: ExternalServiceClient = _
  private implicit var metrics: Metrics = _

  override def beforeEach(): Unit = {
    file = Files.createTempDirectory("scorm-gate").resolve("logs").resolve("skipped.csv")
    useFile(file)
    cassandra = mock(classOf[CassandraUtil])
    redis = mock(classOf[RedisUtil])
    external = mock(classOf[ExternalServiceClient])
    metrics = mock(classOf[Metrics])
    val hierarchy = new util.HashMap[String, AnyRef]()
    hierarchy.put("primaryCategory", "Course")
    hierarchy.put("name", "Course 1")
    when(cassandra.fetchContentHierarchy(anyString())(any())).thenReturn(hierarchy)
    when(cassandra.fetchUserRootOrgId(anyString())).thenReturn("org1")
    when(external.acbpExpiryForCourse(anyString(), any())(any())).thenReturn("")
    when(external.isCourseOnACBPPlan(anyString(), any())(any())).thenReturn(true)
  }

  private def useFile(path: Path): Unit =
    config = new KarmaPointsV2Config(ConfigFactory.load("Karma-points-processorV2.conf")
      .withValue("karmapoints.scormMigrationSkippedFilePath", ConfigValueFactory.fromAnyRef(path.toString)))

  private def event(json: String) = new UnifiedEvent(JSONUtil.deserialize[util.Map[String, Any]](json), 0, 0L)

  private val completion = event(
    """{"eventType":"COURSE_COMPLETION","ets":1700000000000,"edata":{"userIds":["u1"],"courseId":"do_1","action":"issue-certificate"}}""")
  private val claim = event(
    """{"eventType":"ACBP_CLAIM","data":{"edata":{"userId":"u1","courseId":"do_1"}}}""")

  private def blocked(value: Boolean): Unit =
    when(cassandra.isScormMigrationNoKarma(anyString(), anyString())(any())).thenReturn(value)

  private def complete(): Unit = new CourseCompletionHandler(config, cassandra, redis, external).handle(completion)

  private def verifyAwards(count: Int): Unit =
    verify(cassandra, times(count)).insertKarmaPoints(anyString(), anyString(), anyString(), anyString(), anyInt(), anyString(), anyLong())(any())

  "course completion" should "skip a listed pair and append it to the file" in {
    blocked(true)
    complete()
    complete()
    verifyAwards(0)
    verify(cassandra, times(2)).isScormMigrationNoKarma("u1", "do_1")(metrics)
    Files.readAllLines(file).asScala shouldBe Seq("userid,courseid,event_time",
      "u1,do_1,2023-11-14T22:13:20Z", "u1,do_1,2023-11-14T22:13:20Z")
  }

  it should "award a pair that is not listed" in {
    blocked(false)
    complete()
    verifyAwards(1)
    Files.exists(file) shouldBe false
  }

  it should "still skip without failing when the file cannot be written" in {
    useFile(Files.createTempDirectory("scorm-gate"))
    blocked(true)
    complete()
    verifyAwards(0)
  }

  it should "leave a missing event time blank" in {
    blocked(true)
    new CourseCompletionHandler(config, cassandra, redis, external).handle(event(
      """{"eventType":"COURSE_COMPLETION","edata":{"userIds":["u1"],"courseId":"do_1"}}"""))
    Files.readAllLines(file).asScala.last shouldBe "u1,do_1,"
  }

  "ACBP claim" should "still award a listed pair" in {
    blocked(true)
    new ACBPClaimHandler(config, cassandra, redis, external).handle(claim)
    verifyAwards(1)
    Files.exists(file) shouldBe false
  }
}

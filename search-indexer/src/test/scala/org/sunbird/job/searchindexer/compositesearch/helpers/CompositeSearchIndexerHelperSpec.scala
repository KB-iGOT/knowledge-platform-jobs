package org.sunbird.job.searchindexer.compositesearch.helpers

import org.scalatest.DoNotDiscover
import org.sunbird.job.util.ScalaJsonUtil
import org.sunbird.spec.BaseTestSpec

@DoNotDiscover
class CompositeSearchIndexerHelperSpec extends BaseTestSpec {

  object TestHelper extends CompositeSearchIndexerHelper

  "getTrainingPlanEvents" should "skip retired .img identifiers" in {
    val identifier = "do_123.img"
    val indexDocument: Map[String, AnyRef] = Map("courseCategory" -> "Comprehensive Assessment", "trainingPlan_v2" -> Map("identifier" -> "tp_old").asInstanceOf[AnyRef])
    val message: Map[String, Any] = Map(
      "transactionData" -> Map(
        "properties" -> Map(
          "status" -> Map("nv" -> "Retired")
        )
      )
    )

    val events = TestHelper.getTrainingPlanEvents(identifier, indexDocument, message)
    events shouldBe empty
  }

  it should "emit REMOVE for retired regular identifiers when trainingPlan present in document" in {
    val identifier = "do_123"
    val indexDocument: Map[String, AnyRef] = Map("courseCategory" -> "Comprehensive Assessment", "trainingPlan_v2" -> Map("identifier" -> "tp_old").asInstanceOf[AnyRef])
    val message: Map[String, Any] = Map(
      "transactionData" -> Map(
        "properties" -> Map(
          "status" -> Map("nv" -> "Retired")
        )
      )
    )

    val events = TestHelper.getTrainingPlanEvents(identifier, indexDocument, message)
    events should not be empty
    val ev = events.head
    ev should include ("REMOVE")
    ev should include ("tp_old")
    ev should include (identifier)
  }

  it should "emit ADD for non-retired .img when trainingPlan_v2 nv is present" in {
    val identifier = "do_456.img"
    val indexDocument: Map[String, AnyRef] = Map("courseCategory" -> "Comprehensive Assessment")
    val message: Map[String, Any] = Map(
      "transactionData" -> Map(
        "properties" -> Map(
          "trainingPlan_v2" -> Map("nv" -> Map("identifier" -> "tp_new"))
        )
      )
    )

    val events = TestHelper.getTrainingPlanEvents(identifier, indexDocument, message)
    events should not be empty
    val ev = events.head
    ev should include ("ADD")
    ev should include ("tp_new")
    ev should include (identifier)
  }

  private val courseDoc: Map[String, AnyRef] = Map("primaryCategory" -> "Course", "courseCategory" -> "Course", "contentType" -> "Course", "status" -> "Live")

  private def aiCbpMessage(properties: Map[String, Any]): Map[String, Any] =
    Map("objectType" -> "Content", "transactionData" -> Map("properties" -> properties))

  private def aiCbpEvent(identifier: String, doc: Map[String, AnyRef], properties: Map[String, Any]): Option[Map[String, AnyRef]] =
    TestHelper.getAiCbpEvents(identifier, doc, aiCbpMessage(properties), List("Course"))
      .headOption.map(ScalaJsonUtil.deserialize[Map[String, AnyRef]](_))

  "getAiCbpEvents" should "emit PUBLISHED when a Course moves to Live" in {
    val event = aiCbpEvent("do_12345", courseDoc, Map("status" -> Map("ov" -> "Processing", "nv" -> "Live"), "versionKey" -> Map("ov" -> "1700000000000", "nv" -> "1700000005000")))
    event.get("operationType") shouldBe "PUBLISHED"
    event.get("identifier") shouldBe "do_12345"
    event.get("objectType") shouldBe "Content"
    event.get("primaryCategory") shouldBe "Course"
    event.get("courseCategory") shouldBe "Course"
    event.get("contentType") shouldBe "Course"
    val status = event.get("transactionData").asInstanceOf[Map[String, AnyRef]]("properties").asInstanceOf[Map[String, AnyRef]]("status").asInstanceOf[Map[String, AnyRef]]
    status("ov") shouldBe "Processing"
    status("nv") shouldBe "Live"
  }

  it should "emit RETIRED when a Course moves to Retired" in {
    aiCbpEvent("do_12345", courseDoc + ("status" -> "Retired"), Map("status" -> Map("ov" -> "Live", "nv" -> "Retired"))).get("operationType") shouldBe "RETIRED"
  }

  it should "emit UPDATED for a property change on a Live Course without a status change" in {
    aiCbpEvent("do_12345", courseDoc, Map("description" -> Map("ov" -> "old", "nv" -> "new"))).get("operationType") shouldBe "UPDATED"
  }

  it should "not emit for Draft changes, other categories or image nodes" in {
    aiCbpEvent("do_12345", courseDoc + ("status" -> "Draft"), Map("description" -> Map("ov" -> "old", "nv" -> "new"))) shouldBe None
    aiCbpEvent("do_12345", courseDoc, Map("status" -> Map("ov" -> "Draft", "nv" -> "Review"))) shouldBe None
    aiCbpEvent("do_12345", courseDoc + ("primaryCategory" -> "Program"), Map("status" -> Map("ov" -> "Processing", "nv" -> "Live"))) shouldBe None
    aiCbpEvent("do_12345.img", courseDoc, Map("status" -> Map("ov" -> "Live", "nv" -> "Retired"))) shouldBe None
  }

  it should "carry the latest status and versionKey from the merged document" in {
    val event = aiCbpEvent("do_12345", courseDoc + ("versionKey" -> "1700000005000"), Map("description" -> Map("ov" -> "old", "nv" -> "new")))
    event.get("status") shouldBe "Live"
    event.get("versionKey") shouldBe "1700000005000"
  }

  it should "not emit RETIRED unless the Course was Live" in {
    aiCbpEvent("do_12345", courseDoc + ("status" -> "Retired"), Map("status" -> Map("ov" -> "Draft", "nv" -> "Retired"))) shouldBe None
  }

  it should "not emit UPDATED when only versionKey changed" in {
    aiCbpEvent("do_12345", courseDoc, Map("versionKey" -> Map("ov" -> "1700000000000", "nv" -> "1700000005000"))) shouldBe None
  }
}

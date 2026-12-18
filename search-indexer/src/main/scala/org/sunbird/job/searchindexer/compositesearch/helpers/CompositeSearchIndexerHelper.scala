package org.sunbird.job.searchindexer.compositesearch.helpers

import org.apache.commons.lang3.StringUtils
import org.slf4j.LoggerFactory
import org.sunbird.job.domain.`object`.{DefinitionCache, ObjectDefinition}
import org.sunbird.job.searchindexer.models.{CompositeIndexer, CompositeSearchResult}
import org.sunbird.job.util.{ElasticSearchUtil, ScalaJsonUtil}

import scala.collection.JavaConverters._

trait CompositeSearchIndexerHelper {

  private[this] val logger = LoggerFactory.getLogger(classOf[CompositeSearchIndexerHelper])
  private val COMPREHENSIVE_ASSESSMENT = "Comprehensive Assessment"
  private val TRAINING_PLAN_V2 = "trainingPlan_v2"

  def createCompositeSearchIndex()(esUtil: ElasticSearchUtil): Boolean = {
    val settings = """{"max_ngram_diff":"29","mapping":{"total_fields":{"limit":"1500"}},"analysis":{"filter":{"mynGram":{"token_chars":["letter","digit","whitespace","punctuation","symbol"],"min_gram":"1","type":"nGram","max_gram":"30"}},"analyzer":{"cs_index_analyzer":{"filter":["lowercase","mynGram"],"type":"custom","tokenizer":"standard"},"keylower":{"filter":"lowercase","tokenizer":"keyword"},"cs_search_analyzer":{"filter":["standard","lowercase"],"type":"custom","tokenizer":"standard"}}}}"""
    val mappings = """{"dynamic_templates":[{"nested":{"match_mapping_type":"object","mapping":{"type":"nested","fields":{"type":"nested"}}}},{"longs":{"match_mapping_type":"long","mapping":{"type":"long","fields":{"raw":{"type":"long"}}}}},{"booleans":{"match_mapping_type":"boolean","mapping":{"type":"boolean","fields":{"raw":{"type":"boolean"}}}}},{"doubles":{"match_mapping_type":"double","mapping":{"type":"double","fields":{"raw":{"type":"double"}}}}},{"dates":{"match_mapping_type":"date","mapping":{"type":"date","fields":{"raw":{"type":"date"}}}}},{"strings":{"match_mapping_type":"string","mapping":{"type":"text","copy_to":"all_fields","analyzer":"cs_index_analyzer","search_analyzer":"cs_search_analyzer","fields":{"raw":{"type":"text","fielddata":true,"analyzer":"keylower"}}}}}],"properties":{"screenshots":{"type":"text","index":false},"body":{"type":"text","index":false},"appIcon":{"type":"text","index":false},"all_fields":{"type":"text","analyzer":"cs_index_analyzer","search_analyzer":"cs_search_analyzer","fields":{"raw":{"type":"text","fielddata":true,"analyzer":"keylower"}}}}}"""
    esUtil.addIndex(settings, mappings)
  }

  private def getIndexDocument(identifier: String)(esUtil: ElasticSearchUtil): scala.collection.mutable.Map[String, AnyRef] = {
    val documentJson: String = esUtil.getDocumentAsString(identifier)
    val indexDocument = if (documentJson != null && documentJson.nonEmpty) ScalaJsonUtil.deserialize[scala.collection.mutable.Map[String, AnyRef]](documentJson) else scala.collection.mutable.Map[String, AnyRef]()
    indexDocument
  }

  def getIndexDocument(message: Map[String, Any], isUpdate: Boolean, definition: ObjectDefinition, nestedFields: List[String], ignoredFields: List[String])(esUtil: ElasticSearchUtil): Map[String, AnyRef] = {
    val identifier = message.getOrElse("nodeUniqueId", "").asInstanceOf[String]
    val indexDocument = if (isUpdate) getIndexDocument(identifier)(esUtil) else scala.collection.mutable.Map[String, AnyRef]()
    val transactionData = message.getOrElse("transactionData", Map[String, Any]()).asInstanceOf[Map[String, Any]]

    if (transactionData.nonEmpty) {
      val addedProperties = transactionData.getOrElse("properties", Map[String, AnyRef]()).asInstanceOf[Map[String, AnyRef]]
      addedProperties.foreach(property => {
        if (!definition.externalProperties.contains(property._1)) {
          val propertyNewValue: AnyRef = property._2.asInstanceOf[Map[String, AnyRef]].getOrElse("nv", null) match {
            case propVal: List[AnyRef] => if(propVal.isEmpty) null else propVal
            case _ => property._2.asInstanceOf[Map[String, AnyRef]].getOrElse("nv", null)
          }
          if (propertyNewValue == null) indexDocument.remove(property._1) else indexDocument.put(property._1, addMetadataToDocument(property._1, propertyNewValue, nestedFields))
        }
      })

      val addedRelations = transactionData.getOrElse("addedRelations", List[Map[String, AnyRef]]()).asInstanceOf[List[Map[String, AnyRef]]]
      if (addedRelations.nonEmpty) {
        addedRelations.foreach(rel => {
          val direction = rel.getOrElse("dir", "").asInstanceOf[String]
          val relationType = rel.getOrElse("rel", "").asInstanceOf[String]
          val targetObjType = rel.getOrElse("type", "").asInstanceOf[String]
          val title = definition.relationLabel(targetObjType, direction, relationType)
          if (title.nonEmpty) {
            val list = indexDocument.getOrElse(title.get, List[String]()).asInstanceOf[List[String]]
            val id = rel.getOrElse("id", "").asInstanceOf[String]
            if (!list.contains(id)) indexDocument.put(title.get, (id :: list).asInstanceOf[AnyRef])
          }
        })
      }

      val removedRelations = transactionData.getOrElse("removedRelations", List[Map[String, AnyRef]]()).asInstanceOf[List[Map[String, AnyRef]]]
      removedRelations.foreach(rel => {
        val direction = rel.getOrElse("dir", "").asInstanceOf[String]
        val relationType = rel.getOrElse("rel", "").asInstanceOf[String]
        val targetObjType = rel.getOrElse("type", "").asInstanceOf[String]
        val title = definition.relationLabel(targetObjType, direction, relationType)
        if (title.nonEmpty) {
          val list = indexDocument.getOrElse(title.get, List[String]()).asInstanceOf[List[String]]
          val id = rel.getOrElse("id", "").asInstanceOf[String]
          if (list.contains(id)) {
            val updatedList =  list diff List(id)
            indexDocument.put(title.get, updatedList.asInstanceOf[AnyRef])
          }
        }
      })
    }
    
    //Ignored fields are removed-> it can be a propertyName or relation Name
    indexDocument --= ignoredFields

    indexDocument.put("graph_id", message.getOrElse("graphId", "").asInstanceOf[String])
    indexDocument.put("node_id", message.getOrElse("nodeGraphId", 0).asInstanceOf[Integer])
    indexDocument.put("identifier", message.getOrElse("nodeUniqueId", "").asInstanceOf[String])
    indexDocument.put("objectType", message.getOrElse("objectType", "").asInstanceOf[String])
    indexDocument.put("nodeType", message.getOrElse("nodeType", "").asInstanceOf[String])
    indexDocument.toMap
  }

  def upsertDocument(identifier: String, jsonIndexDocument: String)(esUtil: ElasticSearchUtil): Unit = {
    esUtil.addDocument(identifier, jsonIndexDocument)
  }

  /**
   * Processes the event against ES and returns the events (serialized JSON) to be published to Kafka:
   *  - training plan events: only for UPDATE of a "Comprehensive Assessment" whose trainingPlan_v2 changed.
   *  - AI CBP events: PUBLISHED / UPDATED / RETIRED for the configured primaryCategories.
   */
  def processESMessage(compositeObject: CompositeIndexer)(esUtil: ElasticSearchUtil, defCache: DefinitionCache): CompositeSearchResult = {
    val definition = defCache.getDefinition(compositeObject.objectType, compositeObject.getVersionAsString(), compositeObject.getDefinitionBasePath())

    val compositeMap = compositeObject.message.asScala.toMap
    upsertDocument(compositeObject.identifier, compositeMap, definition, compositeObject.getNestedFields(), compositeObject.getIgnoredFields(), compositeObject.getAiCbpPrimaryCategories())(esUtil)
  }


  private def upsertDocument(identifier: String, message: Map[String, Any], definition: ObjectDefinition, nestedFields: List[String], ignoredFields: List[String], aiCbpPrimaryCategories: List[String])(esUtil: ElasticSearchUtil): CompositeSearchResult = {
    val operationType = message.getOrElse("operationType", "").asInstanceOf[String]
    logger.debug("The message is" + ScalaJsonUtil.serialize(message))
    operationType match {
      case "CREATE" =>
        val indexDocument = getIndexDocument(message, false, definition, nestedFields, ignoredFields)(esUtil)
        val jsonIndexDocument = ScalaJsonUtil.serialize(indexDocument)
        upsertDocument(identifier, jsonIndexDocument)(esUtil)
        CompositeSearchResult()
      case "UPDATE" =>
        val indexDocument = getIndexDocument(message, true, definition, nestedFields, ignoredFields)(esUtil)
        val jsonIndexDocument = ScalaJsonUtil.serialize(indexDocument)
        upsertDocument(identifier, jsonIndexDocument)(esUtil)
        CompositeSearchResult(getTrainingPlanEvents(identifier, indexDocument, message), getAiCbpEvents(identifier, indexDocument, message, aiCbpPrimaryCategories))
      case "DELETE" =>
        val id = message.getOrElse("nodeUniqueId", "").asInstanceOf[String]
        val indexDocument = getIndexDocument(id)(esUtil)
        val visibility = indexDocument.getOrElse("visibility", "").asInstanceOf[String]
        if (StringUtils.equalsIgnoreCase("Parent", visibility)) logger.info(s"Not deleting the document (visibility: Parent) with ID: $id")
        else esUtil.deleteDocument(identifier)
        CompositeSearchResult()
      case _ =>
        logger.info(s"Unknown Operation Type : $operationType for the identifier: $identifier.")
        CompositeSearchResult()
    }
  }

  /**
   * Builds the AI CBP event for a content of a configured primaryCategory (e.g. Course), based on the
   * status change in the graph event and the merged ES document:
   *  - PUBLISHED: status changed to Live from any other status (first publish).
   *  - RETIRED:   status changed from Live to Retired.
   *  - UPDATED:   content is Live (status unchanged or Live to Live) and some property other than versionKey,
   *               or a relation, changed (incl. republish).
   * Image nodes (.img) are skipped: edits on them reach the Live node only when republished.
   */
  def getAiCbpEvents(identifier: String, indexDocument: Map[String, AnyRef], message: Map[String, Any], primaryCategories: List[String]): List[String] = {
    if (identifier == null || identifier.toLowerCase.endsWith(".img")) return List()
    val primaryCategory = stringValue(indexDocument.getOrElse("primaryCategory", null))
    if (!primaryCategories.exists(StringUtils.equalsIgnoreCase(_, primaryCategory))) return List()

    val transactionData = message.getOrElse("transactionData", Map[String, Any]()).asInstanceOf[Map[String, Any]]
    val properties = transactionData.getOrElse("properties", Map[String, AnyRef]()).asInstanceOf[Map[String, AnyRef]]
    val relationsChanged = transactionData.getOrElse("addedRelations", List()).asInstanceOf[List[AnyRef]].nonEmpty ||
      transactionData.getOrElse("removedRelations", List()).asInstanceOf[List[AnyRef]].nonEmpty
    val documentStatus = stringValue(indexDocument.getOrElse("status", null))

    val operationType: Option[String] = properties.get("status") match {
      case Some(change: Map[_, _]) =>
        val statusChange = change.asInstanceOf[Map[String, AnyRef]]
        val oldStatus = stringValue(statusChange.getOrElse("ov", null))
        val newStatus = stringValue(statusChange.getOrElse("nv", null))
        if (StringUtils.equalsIgnoreCase("Retired", newStatus) && StringUtils.equalsIgnoreCase("Live", oldStatus)) Some("RETIRED")
        else if (StringUtils.equalsIgnoreCase("Live", newStatus) && !StringUtils.equalsIgnoreCase("Live", oldStatus)) Some("PUBLISHED")
        else if (StringUtils.equalsIgnoreCase("Live", newStatus)) Some("UPDATED")
        else None
      case _ =>
        if (StringUtils.equalsIgnoreCase("Live", documentStatus) && ((properties.keySet - "versionKey").nonEmpty || relationsChanged)) Some("UPDATED")
        else None
    }

    operationType.map(opType => {
      val event = ScalaJsonUtil.serialize(Map(
        "identifier" -> identifier,
        "operationType" -> opType,
        "objectType" -> message.getOrElse("objectType", indexDocument.getOrElse("objectType", null)),
        "primaryCategory" -> primaryCategory,
        "courseCategory" -> indexDocument.getOrElse("courseCategory", null),
        "contentType" -> indexDocument.getOrElse("contentType", null),
        "status" -> documentStatus,
        "versionKey" -> indexDocument.getOrElse("versionKey", null),
        "transactionData" -> Map("properties" -> properties)
      ))
      logger.info(s"AI CBP event $opType for identifier: $identifier, primaryCategory: $primaryCategory")
      event
    }).toList
  }

  private def stringValue(value: Any): String = if (value == null) null else value.toString

  /**
   * For a "Comprehensive Assessment" whose event carries a trainingPlan_v2 change, builds the
   * REMOVE (for ov) and ADD (for nv) training plan events, in that order.
   */
  def getTrainingPlanEvents(identifier: String, indexDocument: Map[String, AnyRef], message: Map[String, Any]): List[String] = {
    val courseCategory = indexDocument.getOrElse("courseCategory", "").asInstanceOf[String]
    if (!StringUtils.equalsIgnoreCase(COMPREHENSIVE_ASSESSMENT, courseCategory)) return List()

    val transactionData = message.getOrElse("transactionData", Map[String, Any]()).asInstanceOf[Map[String, Any]]
    val properties = transactionData.getOrElse("properties", Map[String, AnyRef]()).asInstanceOf[Map[String, AnyRef]]
    val statusRetired = isRetiredStatus(properties)
    // Only ignore image child nodes (identifier ending with .img) when the status change is a Retired
    // event. This ensures .img nodes are considered for other operations but do not trigger
    // trainingPlan REMOVE events on CA retire which were causing duplicates.
    if (statusRetired && identifier != null && identifier.toLowerCase.endsWith(".img")) {
      logger.debug(s"Skipping training plan events for image node identifier (retired): $identifier")
      return List()
    }
    val trainingPlanChange = properties.get(TRAINING_PLAN_V2) match {
      case Some(change: Map[_, _]) => Some(change.asInstanceOf[Map[String, AnyRef]])
      case _ => None
    }

    val oldPlanId = trainingPlanChange match {
      case Some(changeMap) => getTrainingPlanId(identifier, "ov", changeMap.getOrElse("ov", null))
      case None if statusRetired => getTrainingPlanIdFromDocument(indexDocument)
      case _ => None
    }
    val newPlanId = trainingPlanChange match {
      case Some(changeMap) => getTrainingPlanId(identifier, "nv", changeMap.getOrElse("nv", null))
      case _ => None
    }

    if (oldPlanId.nonEmpty && oldPlanId == newPlanId) {
      logger.error(s"trainingPlan_v2 ov and nv have the same identifier ${oldPlanId.get} for $identifier. Skipping training plan events.")
      List()
    } else if (oldPlanId.nonEmpty && (statusRetired || newPlanId.nonEmpty)) {
      oldPlanId.map(trainingPlanEvent("REMOVE", _, identifier)).toList ++ newPlanId.map(trainingPlanEvent("ADD", _, identifier)).toList
    } else {
      newPlanId.map(trainingPlanEvent("ADD", _, identifier)).toList
    }
  }

  private def isRetiredStatus(properties: Map[String, AnyRef]): Boolean = {
    properties.get("status") match {
      case Some(change: Map[_, _]) =>
        val statusMap = change.asInstanceOf[Map[String, AnyRef]]
        StringUtils.equalsIgnoreCase(statusMap.getOrElse("nv", "").toString, "Retired")
      case _ => false
    }
  }

  private def getTrainingPlanIdFromDocument(indexDocument: Map[String, AnyRef]): Option[String] = {
    val planValue = indexDocument.getOrElse(TRAINING_PLAN_V2, null)
    if (planValue == null) None
    else getTrainingPlanId("ca", "current", planValue.asInstanceOf[AnyRef])
  }

  private def getTrainingPlanId(identifier: String, key: String, value: AnyRef): Option[String] = {
    if (value == null) return None
    val plan: Map[String, AnyRef] = value match {
      case str: String =>
        if (str.trim.isEmpty) {
          logger.error(s"trainingPlan_v2 $key is empty for $identifier. Skipping.")
          return None
        }
        try ScalaJsonUtil.deserialize[Map[String, AnyRef]](str)
        catch {
          case ex: Exception =>
            logger.error(s"Unable to parse trainingPlan_v2 $key for $identifier. Skipping.", ex)
            return None
        }
      case map: Map[_, _] => map.asInstanceOf[Map[String, AnyRef]]
      case other =>
        logger.error(s"Unexpected trainingPlan_v2 $key type ${other.getClass.getName} for $identifier. Skipping.")
        return None
    }
    plan.getOrElse("identifier", null) match {
      case id: String if id.trim.nonEmpty => Some(id)
      case _ =>
        logger.error(s"trainingPlan_v2 $key has no identifier for $identifier. Skipping.")
        None
    }
  }

  private def trainingPlanEvent(eventType: String, trainingPlanId: String, caIdentifier: String): String =
    ScalaJsonUtil.serialize(Map("eventType" -> eventType, "trainingPlanId" -> trainingPlanId, "caIdentifier" -> caIdentifier))

  private def addMetadataToDocument(propertyName: String, propertyValue: AnyRef, nestedFields: List[String]): AnyRef = {
    val propertyNewValue = if (nestedFields.contains(propertyName)) ScalaJsonUtil.deserialize[AnyRef](propertyValue.asInstanceOf[String]) else propertyValue
    propertyNewValue
  }

}

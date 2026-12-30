package org.orbeon.oxf.xforms

import cats.syntax.option.*
import io.circe.generic.auto.*
import io.circe.generic.semiauto.*
import io.circe.parser.decode
import io.circe.{Decoder, DecodingFailure, HCursor, KeyDecoder}
import org.orbeon.datatypes.MaximumSize
import org.orbeon.dom
import org.orbeon.dom.tree.CompactElement
import org.orbeon.oxf.http.BasicCredentials
import org.orbeon.oxf.properties.{PropertyLoader, PropertySet, SimplePropertyStore}
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{IndentedLogger, Modifier, ResourceResolver, StaticXPath, Whitespace, XPath}
import org.orbeon.oxf.xforms.analysis.*
import org.orbeon.oxf.xforms.analysis.EventHandler.{isMessageAction, isValueAction}
import org.orbeon.oxf.xforms.analysis.controls.*
import org.orbeon.oxf.xforms.analysis.controls.SelectionControlUtil.TopLevelItemsetQNames
import org.orbeon.oxf.xforms.analysis.model.*
import org.orbeon.oxf.xforms.itemset.{Item, Itemset, LHHAValue}
import org.orbeon.oxf.xforms.state.AnnotatedTemplate
import org.orbeon.oxf.xforms.xbl.{CommonBinding, ConcreteBinding, XBLAssets}
import org.orbeon.oxf.xml.{SAXStore, XMLConstants}
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.saxon.functions.FunctionLibrary
import org.orbeon.saxon.om
import org.orbeon.xforms.analysis.model.ValidationLevel
import org.orbeon.xforms.analysis.{Perform, Propagate}
import org.orbeon.xforms.xbl.Scope
import org.orbeon.xforms.{XFormsCrossPlatformSupport, XFormsId}
import org.orbeon.xml.NamespaceMapping
import shapeless.syntax.typeable.typeableOps

import java.net.URI
import java.util as ju
import java.util.Base64
import scala.collection.mutable


object XFormsStaticStateDeserializer {

  // Our own `Int` decoder which assumes that all `Int` values fit within 56 bits and
  // are returned as `Double`. This is because otherwise we get many instantiations of
  // `BigDecimal` which are costly. One issue is that `toDouble` truncates. Can we
  // detect that efficiently? Or guaranteed that we never store a value which will be
  // truncated?
  implicit final val decodeInt: Decoder[Int] = (c: HCursor) =>
    c.value.asNumber.map(_.toDouble.toInt).toRight(DecodingFailure("Custom Int", c.history))

  def deserialize(
    jsonString         : String,
    resourceResolverOpt: Option[ResourceResolver],
    functionLibrary    : FunctionLibrary
  )(implicit
    logger          : IndentedLogger
  ): XFormsStaticState = {

    require(functionLibrary ne null)

    val namePool = StaticXPath.GlobalNamePool

    var collectedStrings        = IndexedSeq[String]()
    var collectedNamespaces     = IndexedSeq[Map[String, String]]()
    var collectedQNames         = IndexedSeq[dom.QName]()
    var collectedCommonBindings = IndexedSeq[CommonBinding]()
    var collectedScopes         = IndexedSeq[Scope]()
    var collectedModelRefs        = Map[String, List[ElementAnalysis]]()
    var collectedModelOrderings   = Map[String, (Option[Iterable[String]], Option[Iterable[String]])]()
    val collectedMirroredBindRefs = mutable.ListBuffer[(StaticBind, List[String])]()

    var controlStack: List[ElementAnalysis] = Nil

    object Index {

      val controlAnalysisMap = mutable.LinkedHashMap[String, ElementAnalysis]()
      val controlTypes       = mutable.HashMap[String, mutable.LinkedHashMap[String, ElementAnalysis]]()
      val lhhas              = mutable.Buffer[LHHAAnalysis]()
      val eventHandlers      = mutable.Buffer[EventHandler]()
      val models             = mutable.Buffer[Model]()
      val attributes         = mutable.Buffer[AttributeControl]()
      val select1Groups      = mutable.Map[String, mutable.Buffer[SelectionControl]]()

      var namespaces         = Map[String, NamespaceMapping]()

      def indexNewControl(elementAnalysis : ElementAnalysis): Unit = {

        // Index by prefixed id
        controlAnalysisMap += elementAnalysis.prefixedId -> elementAnalysis

        // Index by type
        val controlName = elementAnalysis.localName
        val controlsMap = controlTypes.getOrElseUpdate(controlName, mutable.LinkedHashMap[String, ElementAnalysis]())
        controlsMap += elementAnalysis.prefixedId -> elementAnalysis

        // Index namespaces
        namespaces += elementAnalysis.prefixedId -> elementAnalysis.namespaceMapping

        // Index special controls
        elementAnalysis match {
          case e: LHHAAnalysis if ! TopLevelItemsetQNames(e.getParent.qName) => lhhas += e
          case e: EventHandler                                                          => eventHandlers += e
          case e: Model                                                                 => models        += e
          case e: AttributeControl                                                      => attributes    += e
          case e: SelectionControl if e.groupName.isDefined                             => select1Groups.getOrElseUpdate(e.groupName.get, mutable.Buffer()) += e
          case _                                                                        =>
        }
      }
    }

    // Update this as side effect of deserializing a `Mark` as we need to index all of them
    var collectedSAXStoreMarks: Map[String, SAXStore#Mark] = Map.empty

    implicit val decodeSAXStore: Decoder[SAXStore] = (c: HCursor) => {

      val a: SAXStore = new SAXStore

      implicit val decodeMark: Decoder[a.Mark] = (c2: HCursor) => {
        for {
          _id                          <- c2.get[String]("_id")
          eventBufferPosition          <- c2.get[Int]("eventBufferPosition")
          charBufferPosition           <- c2.get[Int]("charBufferPosition")
          intBufferPosition            <- c2.get[Int]("intBufferPosition")
          lineBufferPosition           <- c2.get[Int]("lineBufferPosition")
          systemIdBufferPosition       <- c2.get[Int]("systemIdBufferPosition")
          attributeCountBufferPosition <- c2.get[Int]("attributeCountBufferPosition")
          stringBuilderPosition        <- c2.get[Int]("stringBuilderPosition")
        } yield
          a.newMark(
            Array(
              eventBufferPosition,
              charBufferPosition,
              intBufferPosition,
              lineBufferPosition,
              systemIdBufferPosition,
              attributeCountBufferPosition,
              stringBuilderPosition
            ),
            _id
          ) |!>
            (collectedSAXStoreMarks += _id -> _) // collect as we go
      }

      for {
        eventBufferPosition          <- c.get[Int]("eventBufferPosition")
        eventBuffer                  <- c.get[String]("eventBuffer").map(Base64.getDecoder.decode)
        charBufferPosition           <- c.get[Int]("charBufferPosition")
        charBuffer                   <- c.get[String]("charBuffer").map(_.toCharArray)
        intBufferPosition            <- c.get[Int]("intBufferPosition")
        intBuffer                    <- c.get[Array[Int]]("intBuffer")
        lineBufferPosition           <- c.getOrElse[Int]("lineBufferPosition")(0)
        lineBuffer                   <- c.getOrElse[Array[Int]]("lineBuffer")(Array.empty)
        systemIdBufferPosition       <- c.getOrElse[Int]("systemIdBufferPosition")(0)
        systemIdBuffer               <- c.getOrElse[Array[String]]("systemIdBuffer")(Array.empty)
        attributeCountBufferPosition <- c.get[Int]("attributeCountBufferPosition")
        attributeCountBuffer         <- c.get[Array[Int]]("attributeCountBuffer")
        attributeCount               <- c.get[Int]("attributeCount")
        stringBuilder                <- c.get[Array[Int]]("stringBuilder").map(_.map(collectedStrings))
        hasDocumentLocator           <- c.getOrElse[Boolean]("hasDocumentLocator")(false)
        _                            <- c.getOrElse[Iterable[a.Mark]]("marks")(Nil) // decoding registers marks as side effect!
      } yield {

        a.eventBufferPosition          = eventBufferPosition
        a.eventBuffer                  = eventBuffer
        a.charBufferPosition           = charBufferPosition
        a.charBuffer                   = charBuffer
        a.intBufferPosition            = intBufferPosition
        a.intBuffer                    = intBuffer
        a.lineBufferPosition           = lineBufferPosition
        a.lineBuffer                   = lineBuffer
        a.systemIdBufferPosition       = systemIdBufferPosition
        a.systemIdBuffer               = systemIdBuffer
        a.attributeCountBufferPosition = attributeCountBufferPosition
        a.attributeCountBuffer         = attributeCountBuffer
        a.attributeCount               = attributeCount
        a.stringBuilder                = new ju.ArrayList[String](ju.Arrays.asList(stringBuilder*))
        a.hasDocumentLocator           = hasDocumentLocator && false // XXX TODO: don't use location due to bug AND we don't need it

        a
      }
    }

    // TODO: Later must be optimized by sharing based on hash!
    implicit val decodeNamespaceMapping: Decoder[NamespaceMapping] = (c: HCursor) =>
      for {
        hash    <- c.get[String]("hash")
        mapping <- c.get[Map[String, String]]("mapping")
      } yield
        NamespaceMapping(hash, mapping)

    implicit val decodeQName: Decoder[dom.QName] = (c: HCursor) =>
      for {
        localName <- c.get[String]("localName")
        prefix    <- c.getOrElse[String]("prefix")("")
        uri       <- c.getOrElse[String]("uri")("")
      } yield
        dom.QName(localName: String, prefix: String, uri: String)

    implicit val decodeDocumentInfo: Decoder[StaticXPath.DocumentNodeInfoType] = (c: HCursor) => {

      val docOpt =
        c.value.asString map
          (XFormsCrossPlatformSupport.stringToTinyTree(XPath.GlobalConfiguration, _, handleXInclude = false, handleLexical = false))

      docOpt.toRight(DecodingFailure("missing XML", Nil))
    }

    implicit val decodeCommonBinding: Decoder[CommonBinding] = (c: HCursor) =>
      for {
        bindingElemId               <- c.get[Option[String]]("bindingElemId")
        bindingElemNamespaceMapping <- c.get[Int]("bindingElemNamespaceMapping")
        directName                  <- c.get[Option[Int]]("directName")
        containerElementName        <- c.getOrElse[String]("containerElementName")("div")
        modeBinding                 <- c.getOrElse[Boolean]("modeBinding")(false)
        modeValue                   <- c.getOrElse[Boolean]("modeValue")(false)
        modeExternalValue           <- c.getOrElse[Boolean]("modeExternalValue")(false)
        modeJavaScriptLifecycle     <- c.getOrElse[Boolean]("modeJavaScriptLifecycle")(false)
        modeLHHA                    <- c.getOrElse[Boolean]("modeLHHA")(false)
        modeFocus                   <- c.getOrElse[Boolean]("modeFocus")(false)
        modeItemset                 <- c.getOrElse[Boolean]("modeItemset")(false)
        modeSelection               <- c.getOrElse[Boolean]("modeSelection")(false)
        modeHandlers                <- c.getOrElse[Boolean]("modeHandlers")(false)
        standardLhhaAsSeq           <- c.getOrElse[Seq[LHHA]]("standardLhhaAsSeq")(Nil)
        allowMinimalLabelHint       <- c.getOrElse[Boolean]("allowMinimalLabelHint")(false)
        labelFor                    <- c.getOrElse[Option[String]]("labelFor")(None)
        formatOpt                   <- c.getOrElse[Option[String]]("formatOpt")(None)
        serializeExternalValueOpt   <- c.getOrElse[Option[String]]("serializeExternalValueOpt")(None)
        deserializeExternalValueOpt <- c.getOrElse[Option[String]]("deserializeExternalValueOpt")(None)
        cssClasses                  <- c.get[String]("cssClasses")
        allowedExternalEvents       <- c.getOrElse[Set[String]]("allowedExternalEvents")(Set.empty)
        constantInstances           <- c.getOrElse[Iterable[((Int, Int), StaticXPath.DocumentNodeInfoType)]]("constantInstances")(Nil)
      } yield
        CommonBinding(
          bindingElemId,
          NamespaceMapping(collectedNamespaces(bindingElemNamespaceMapping)),
          directName map collectedQNames,
          containerElementName,
          modeBinding,
          modeValue,
          modeExternalValue,
          modeJavaScriptLifecycle,
          modeLHHA,
          modeFocus,
          modeItemset,
          modeSelection,
          modeHandlers,
          false, // processed at compilation time
          standardLhhaAsSeq,
          allowMinimalLabelHint,
          labelFor,
          formatOpt,
          serializeExternalValueOpt,
          deserializeExternalValueOpt,
          cssClasses,
          allowedExternalEvents,
          constantInstances.toMap,
          None, // processed at compilation time
          None  // processed at compilation time
        )

    // This is only used by `decodeScope`, with the assumption that we
    // decode `Scope`s in order.
    val parentScopesById = mutable.Map[String, Scope]()

    implicit val decodeScope: Decoder[Scope] = (c: HCursor) =>
      for {
        parentRef      <- c.get[Option[String]]("parentRef")
        scopeId        <- c.get[String]("scopeId")
        simplyPrefixed <- c.getOrElse[Iterable[String]]("simplyPrefixed")(Nil)
        other          <- c.getOrElse[Iterable[String]]("other")(Nil)
      } yield {

        val r = new Scope(parentRef.map(parentScopesById), scopeId)

        val prefix = r.fullPrefix

        simplyPrefixed foreach (staticId   => r += staticId -> (prefix + staticId))
        other          foreach (prefixedId => r += XFormsId.getStaticIdFromId(prefixedId) -> prefixedId)

        parentScopesById += r.scopeId -> r

        r
      }

    implicit val decodeConcreteBinding: Decoder[ConcreteBinding] = (c: HCursor) =>
      for {
        innerScope   <- c.get[Int]("innerScopeRef").map(collectedScopes)
        templateTree <- c.get[SAXStore]("templateTree")
      } yield
        ConcreteBinding(
          innerScope,
          templateTree,
          Map.empty // replaced later
        )

    implicit val decodeLHHAValue         : Decoder[LHHAValue]         = deriveDecoder

    implicit lazy val decodeElement: Decoder[dom.Element] = (c: HCursor) =>
      for {
        nameIndex   <- c.get[Int]("name")
        attsIndexes <- c.getOrElse[List[(Int, String)]]("atts")(Nil)
        ns          <- c.getOrElse[List[(String, String)]]("ns")(Nil)
        children <- {

          val childIt =
            if (c.value.asObject.exists(_.contains("children")))
              c.downField("children").values.iterator.flatten map {
                case s if s.isString => s.asString.map(dom.Text.apply).toRight(throw new IllegalArgumentException)
                case s if s.isObject => decodeElement.decodeJson(s)
                case s               => throw new IllegalArgumentException
              }
            else
              Iterator.empty

            Right(childIt map (_.getOrElse(throw new NoSuchElementException))) // TODO: `.get`; ideally should get the first error
        }
      } yield {
        val r = dom.Element(collectedQNames(nameIndex))
        ns foreach { case (prefix, uri) => r.addNamespace(prefix, uri) }
        attsIndexes foreach { case (index, value) => r.addAttribute(collectedQNames(index), value) }
        children foreach r.add
        r
      }

    // Dummy as the source must not contain the `om.Item` case
    implicit val decodeOmItem: Decoder[om.Item] = (c: HCursor) =>
      throw new NotImplementedError("decodeOmItem")

    implicit def eitherDecoder[A, B](implicit a: Decoder[A], b: Decoder[B]): Decoder[Either[A, B]] = (c: HCursor) =>
      if (c.value.asObject.exists(_.contains("left")))
        c.get[A]("left").map(Left.apply)
      else
        c.get[B]("right").map(Right.apply)

    //decodeValueNode.asInstanceOf[Decoder[Item.ValueNode]]
    implicit val decodeValueNode: Decoder[Item.ValueNode] = (c: HCursor) =>
      for {
        label      <- c.get[LHHAValue]("label")
        attributes <- c.get[List[(dom.QName, String)]]("attributes") // TODO: QName
        position   <- c.get[Int]("position")
        help       <- c.get[Option[LHHAValue]]("help")
        hint       <- c.get[Option[LHHAValue]]("hint")
        value      <- c.get[String]("value")
      } yield {
        Item.ValueNode(label, help, hint, Left(value), attributes)(position)
      }

    implicit val decodeItemset: Decoder[Itemset] = (c: HCursor) =>
      for {
        multiple <- c.get[Boolean]("multiple")
        hasCopy  <- c.get[Boolean]("hasCopy")
        children <- c.getOrElse[Iterable[Item.ValueNode]]("children")(Nil) // TODO: ChoiceNode
      } yield {
        val r = new Itemset(multiple, hasCopy)
        children foreach r.addChildItem
        r
      }

    implicit val decodeMapSet: Decoder[MapSet[String, InstancePath]] = (c: HCursor) => {

      def splitAnalysisPath(path: String): List[String] =
        path.splitTo[List]("/") map { e =>
          val isAtt = e.startsWith("@")
          val code = (if (isAtt) e.substring(1) else e).toInt

          val qName = collectedQNames(code)
          val fp = namePool.allocateFingerprint(qName.namespace.uri, qName.localName)

          if (isAtt) "@" + fp.toString else fp.toString
        }

      def convertPaths(path: String): String =
        splitAnalysisPath(path).mkString("/")

      def convertMap(m: mutable.LinkedHashMap[String, mutable.LinkedHashSet[InstancePath]]): Iterable[(String, mutable.LinkedHashSet[InstancePath])] = {
        m.view.mapValues { set =>
          set.map {
            case ip @ InstancePath(_, _, "") => ip
            case InstancePath(m, i, p) =>
              InstancePath(m, i, convertPaths(p))
          }
        }
      }

      for {
        map <- c.as[mutable.LinkedHashMap[String, mutable.LinkedHashSet[InstancePath]]]
      } yield {
        val ms = new MapSet[String, InstancePath]
        ms.map ++= convertMap(map)
        ms
      }
    }

    implicit val decodeXPathAnalysis: Decoder[XPathAnalysis] = (c: HCursor) =>
      for {
        _valueDependentPaths <- c.getOrElse[MapSet[String, InstancePath]]("valueDependentPaths")(MapSet.empty)
        _returnablePaths     <- c.getOrElse[MapSet[String, InstancePath]]("returnablePaths")(MapSet.empty)
        _dependentModels     <- c.getOrElse[Set[String]]("dependentModels")(Set.empty)
      } yield
        new XPathAnalysis {
          val xpathString            = "N/A"
          val figuredOutDependencies = true
          val valueDependentPaths    = _valueDependentPaths
          val returnablePaths        = _returnablePaths
          val dependentModels   : collection.Set[String] = _dependentModels
          val dependentInstances: collection.Set[String] = Set.empty
        }

    var currentIndex = 0

    val decodeAnalysisElement: Decoder[CompactElement] = (c: HCursor) =>
      for {
        nameIndex   <- c.get[Int]("name")
        attsIndexes <- c.getOrElse[List[(Int, String)]]("atts")(Nil)
      } yield {
        val rawAtts =
          if (attsIndexes.isEmpty) {
            ElementAnalysis.EmptyRawAtts
          } else {
            val arr = new Array[AnyRef](attsIndexes.size * 2)
            var i   = 0
            attsIndexes.foreach { case (index, value) =>
              arr(i)     = collectedQNames(index)
              arr(i + 1) = value
              i += 2
            }
            arr
          }
        new CompactElement(collectedQNames(nameIndex), rawAtts, null)
      }

    implicit lazy val decodeElementAnalysis: Decoder[ElementAnalysis] = (c: HCursor) =>
      for {
        element             <- c.get[CompactElement]("element")(decodeAnalysisElement)
        prefixedId          <- c.get[String]("prefixedId")
        namespaceMapping    <- c.get[Int]("nsRef").map(nsRef => NamespaceMapping(collectedNamespaces(nsRef)))
        scopeIndex          <- c.get[Int]("scopeRef")
        containerScopeIndex <- c.getOrElse[Int]("containerScopeRef")(scopeIndex)
        modelOptRef         <- c.get[Option[String]]("modelRef")
        bindingAnalysis     <- c.getOrElse[Option[XPathAnalysis]]("bindingAnalysis")(None)
        valueAnalysis       <- c.getOrElse[Option[XPathAnalysis]]("valueAnalysis")(None)
      } yield {

        import org.orbeon.xforms.XFormsNames.*

        val index = currentIndex
        currentIndex += 1

        val staticId       = XFormsId.getStaticIdFromId(prefixedId)
        val scope          = collectedScopes(scopeIndex)
        val containerScope = collectedScopes(containerScopeIndex)

        // TODO: Review how we do this. Maybe we should use a map to builders, like `ControlAnalysisFactory`.
        val newControl =
          element.getQName match {

            case _ if c.value.asObject.exists(_.contains("commonBindingRef")) =>

              val componentControl =
                for {
                  commonBindingRef <- c.get[Int]("commonBindingRef")
                  commonBinding    = collectedCommonBindings(commonBindingRef)
                  concreteBinding  <- c.get[ConcreteBinding]("binding")
                } yield {
                  val componentControl =
                    (commonBinding.modeValue, commonBinding.modeLHHA) match {
                      case (false, false) => new ComponentControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope, true, commonBinding)
                      case (false, true)  => new ComponentControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope, true, commonBinding) with                          StaticLHHASupport {
                        override def allowMinimalLabelHint: Boolean = this.commonBinding.allowMinimalLabelHint
                      }
                      case (true,  false) => new ComponentControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope, true, commonBinding) with ValueComponentTrait
                      case (true,  true)  => new ComponentControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope, true, commonBinding) with ValueComponentTrait with StaticLHHASupport {
                        override def allowMinimalLabelHint: Boolean = this.commonBinding.allowMinimalLabelHint
                      }
                    }

                  // We don't serialize the attributes separately as we have them on the bound element, so we
                  // copy them again here.
                  val boundAtts =
                    (if (staticId ne null) Map(ID_QNAME -> staticId) else Map.empty[dom.QName, String]) ++
                      element.attributeIterator.map(att => att.getQName -> att.getValue)
                  componentControl.setConcreteBinding(
                    concreteBinding.copy(boundElementAtts = boundAtts)
                  )

                  componentControl
                }

              componentControl.getOrElse(throw new NoSuchElementException) // XXX TODO

            case XFORMS_MODEL_QNAME            =>

              val model =
                for {
                  bindInstances                    <- c.getOrElse[Iterable[String]]("bindInstances")(Nil)
                  computedBindExpressionsInstances <- c.getOrElse[Iterable[String]]("computedBindExpressionsInstances")(Nil)
                  validationBindInstances          <- c.getOrElse[Iterable[String]]("validationBindInstances")(Nil)
                  figuredAllBindRefAnalysis        <- c.getOrElse[Boolean]("figuredAllBindRefAnalysis")(true)
                  recalculateOrder                 <- c.getOrElse[Option[Iterable[String]]]("recalculateOrder")(None)
                  defaultValueOrder                <- c.getOrElse[Option[Iterable[String]]]("defaultValueOrder")(None)
                  schemas                          <- c.getOrElse[List[dom.Element]]("schemas")(Nil)
                } yield {
                  if (schemas.nonEmpty) {
                    schemas.foreach { schemaElem =>
                      val existingNs = schemaElem.allInScopeNamespacesAsStrings
                      namespaceMapping.mapping.foreach { case (prefix, uri) =>
                        if (! existingNs.contains(prefix))
                          schemaElem.addNamespace(prefix, uri)
                      }
                    }
                  }

                  val model = new Model(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
                  if (schemas.nonEmpty)
                    model.inlineSchemaElements = schemas

                  model.bindInstances                    ++= bindInstances
                  model.computedBindExpressionsInstances ++= computedBindExpressionsInstances
                  model.validationBindInstances          ++= validationBindInstances
                  model.figuredAllBindRefAnalysis        = figuredAllBindRefAnalysis

                  if (recalculateOrder.isDefined || defaultValueOrder.isDefined) {
                    collectedModelOrderings += prefixedId -> (recalculateOrder map (_.toList), defaultValueOrder map (_.toList))
                  }

                  model
                }

              model.getOrElse(throw new NoSuchElementException) // XXX TODO

            case XFORMS_SUBMISSION_QNAME       => new Submission            (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_INPUT_QNAME            => new InputControl          (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_TEXTAREA_QNAME         => new TextareaControl       (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_SECRET_QNAME           => new SecretControl         (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_TRIGGER_QNAME          => new TriggerControl        (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_SWITCH_QNAME           => new SwitchControl         (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_GROUP_QNAME            => new GroupControl          (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_UPLOAD_QNAME           =>

              val uploadControl =
                for {
                    multiple             <- c.getOrElse[Boolean]("multiple")(false)
                    mediatypeBinding     <- c.getOrElse[Option[SingleItemBinding]]("mediatypeBinding")(None)
                    filenameBinding      <- c.getOrElse[Option[SingleItemBinding]]("filenameBinding")(None)
                    sizeBinding          <- c.getOrElse[Option[SingleItemBinding]]("sizeBinding")(None)
                    hashAlgorithmBinding <- c.getOrElse[Option[SingleItemBinding]]("hashAlgorithmBinding")(None)
                    hashValueBinding     <- c.getOrElse[Option[SingleItemBinding]]("hashValueBinding")(None)
                } yield
                  new UploadControl(
                    index,
                    element,
                    controlStack.headOption,
                    None,
                    staticId,
                    prefixedId,
                    namespaceMapping,
                    scope,
                    containerScope
                  )(
                    multiple             = multiple,
                    mediatypeBinding     = mediatypeBinding,
                    filenameBinding      = filenameBinding,
                    sizeBinding          = sizeBinding,
                    hashAlgorithmBinding = hashAlgorithmBinding,
                    hashValueBinding     = hashValueBinding,
                  )

              uploadControl.getOrElse(throw new NoSuchElementException) // XXX TODO

            case XXFORMS_DIALOG_QNAME          => new DialogControl         (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XXFORMS_ATTRIBUTE_QNAME       => new AttributeControl      (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_REPEAT_QNAME           => new RepeatControl         (index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_REPEAT_ITERATION_QNAME => new RepeatIterationControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)

            case XFORMS_CASE_QNAME =>

              val caseControl =
                for {
                  valueExpression <- c.getOrElse[Option[String]]("valueExpression")(None)
                  valueLiteral    <- c.getOrElse[Option[String]]("valueLiteral")(None)
                } yield
                  new CaseControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope,
                    valueExpression,
                    valueLiteral
                  )

              caseControl.getOrElse(throw new NoSuchElementException) // XXX TODO

            case XFORMS_INSTANCE_QNAME =>

              implicit val decodeBasicCredentials: Decoder[BasicCredentials] = deriveDecoder

              val instance =
                for {
                  readonly                <- c.getOrElse[Boolean]("readonly")(false)
                  cache                   <- c.getOrElse[Boolean]("cache")(false)
                  timeToLive              <- c.getOrElse[Long]("timeToLive")(-1L)
                  exposeXPathTypes        <- c.getOrElse[Boolean]("exposeXPathTypes")(false)
                  indexIds                <- c.getOrElse[Boolean]("indexIds")(false)
                  indexClasses            <- c.getOrElse[Boolean]("indexClasses")(false)
                  isLaxValidation         <- c.getOrElse[Boolean]("isLaxValidation")(false)
                  isStrictValidation      <- c.getOrElse[Boolean]("isStrictValidation")(false)
                  isSchemaValidation      <- c.getOrElse[Boolean]("isSchemaValidation")(false)
                  credentials             <- c.getOrElse[Option[BasicCredentials]]("credentials")(None)
                  excludeResultPrefixes   <- c.getOrElse[Set[String]]("excludeResultPrefixes")(Set.empty)
                  useInlineContent        <- c.getOrElse[Boolean]("useInlineContent")(true)
                  useExternalContent      <- c.getOrElse[Boolean]("useExternalContent")(false)
                  instanceSource          <- c.getOrElse[Option[String]]("instanceSource")(None)
                  inlineRootElemOpt       <- c.getOrElse[Option[dom.Element]]("inlineRootElem")(None)
                  mirror                  <- c.getOrElse[Boolean]("mirror")(false)
//                  inlineRootElemStringOpt <- c.get[Option[String]]("inlineRootElem")
                } yield {

                  val r =
                    new Instance(
                      index,
                      element,
                      controlStack.headOption,
                      None,
                      staticId,
                      prefixedId,
                      namespaceMapping,
                      scope,
                      containerScope,
                      InstanceMetadata(
                        readonly              = readonly,
                        cache                 = cache,
                        timeToLive            = timeToLive,
                        handleXInclude        = false, // not serialized
                        exposeXPathTypes      = exposeXPathTypes,
                        indexIds              = indexIds,
                        indexClasses          = indexClasses,
                        isLaxValidation       = isLaxValidation,
                        isStrictValidation    = isStrictValidation,
                        isSchemaValidation    = isSchemaValidation,
                        credentials           = credentials,
                        excludeResultPrefixes = excludeResultPrefixes,
                        inlineRootElemOpt     = inlineRootElemOpt,
//                        inlineRootElemOpt     = inlineRootElemStringOpt.map(s => XFormsCrossPlatformSupport.readOrbeonDom(s).getRootElement),
                        useInlineContent      = useInlineContent,
                        useExternalContent    = useExternalContent,
                        instanceSource        = instanceSource,
                        dependencyURL         = None, // not serialized
                        mirror                = mirror
                      )
                    )
                  r.useExternalContent
                  r
                }

              instance.getOrElse(throw new NoSuchElementException) // XXX TODO

            case XFORMS_BIND_QNAME =>

              val xpathMipLocationData = ElementAnalysis.createLocationData(element)

              implicit val decodeTypeMIP: Decoder[StaticBind.TypeMIP] = (c: HCursor) =>
                for {
                  id            <- c.get[String]("id")
                  datatypeIndex <- c.get[Int]("datatype")
                } yield
                  new StaticBind.TypeMIP(id, collectedQNames(datatypeIndex))

              implicit val decodeWhitespaceMIP: Decoder[StaticBind.WhitespaceMIP] = (c: HCursor) =>
                for {
                  id         <- c.get[String]("id")
                  policy     <- c.get[Whitespace.Policy]("policy")
                } yield
                  new StaticBind.WhitespaceMIP(id, policy)

              implicit val decodeNonRelevantMIP: Decoder[StaticBind.NonRelevantMIP] = (c: HCursor) =>
                for {
                  id         <- c.get[String]("id")
                  policy     <- c.get[org.orbeon.xforms.NonRelevantPolicy]("policy")
                } yield
                  new StaticBind.NonRelevantMIP(id, policy)

              implicit val decodeXPathMipName: Decoder[MipName.XPath] = (c: HCursor) =>
                implicitly[Decoder[dom.QName]].apply(c).map(s => MipName.fromQName(s).asInstanceOf[MipName.XPath])

              implicit val decodeXPathMIP: Decoder[StaticBind.XPathMIP] = (c: HCursor) =>
                for {
                  id         <- c.get[String]("id")
                  name       <- c.get[MipName.XPath]("name")
                  level      <- c.getOrElse[ValidationLevel]("level")(ValidationLevel.ErrorLevel)
                  expression <- c.get[String]("expression")
                  nsRefOpt   <- c.getOrElse[Option[Int]]("nsRef")(None)
                  analysis   <- c.getOrElse[Option[XPathAnalysis]]("analysis")(None)
                } yield {
                  val mipNamespaceMapping = nsRefOpt.map(nsRef => NamespaceMapping(collectedNamespaces(nsRef))).getOrElse(namespaceMapping)
                  StaticBind.XPathMIP(id, name, level, expression, mipNamespaceMapping, null, functionLibrary) |!>
                    (_.analysis = analysis.getOrElse(new NegativeAnalysis(expression)))
                }

              // This will lose the prefix, is that ok?
              implicit val decodeCustomMipNameKey: KeyDecoder[MipName.Custom] =
                (a: String) => dom.QName.fromMaybeWellFormedClarkName(a).map(qName => MipName.Custom(qName))

              val staticBind =
                for {
                  nameOpt                     <- c.getOrElse[Option[String]]("nameOpt")(None)
                  typeMIPOpt                  <- c.getOrElse[Option[StaticBind.TypeMIP]]("typeMIPOpt")(None)
                  whitespaceMipOpt            <- c.getOrElse[Option[StaticBind.WhitespaceMIP]]("whitespaceMipOpt")(None)
                  nonRelevantMipOpt                 <- c.getOrElse[Option[StaticBind.NonRelevantMIP]]("nonRelevantMipOpt")(None)
                  nonRelevantRemovesUnboundChildren <- c.getOrElse[Boolean]("nonRelevantRemovesUnboundChildren")(false)
                  mirroredChildBindRefs             <- c.getOrElse[List[String]]("mirroredChildBindRefs")(Nil)
                  customMIPNameToXPathMIP           <- c.getOrElse[Map[MipName.Custom, List[StaticBind.XPathMIP]]]("customMIPNameToXPathMIP")(Map.empty)
                  mipNameToXPathMIP                 <- c.getOrElse[Iterable[(MipName.XPath, List[StaticBind.XPathMIP])]]("mipNameToXPathMIP")(Nil)
                } yield
                  new StaticBind(
                    index,
                    element,
                    controlStack.headOption,
                    None,
                    staticId,
                    prefixedId,
                    namespaceMapping,
                    scope,
                    containerScope
                  )(
                    nameOpt,
                    typeMIPOpt,
                    whitespaceMipOpt,
                    nonRelevantMipOpt,
                    mipNameToXPathMIP,
                    customMIPNameToXPathMIP,
                    StaticBind.getBindTree(controlStack.headOption)
                  ) |!> { sb =>
                    sb.nonRelevantRemovesUnboundChildren = nonRelevantRemovesUnboundChildren
                    if (mirroredChildBindRefs.nonEmpty)
                      collectedMirroredBindRefs += sb -> mirroredChildBindRefs
                  }

            //              var figuredAllBindRefAnalysis: Boolean = false

              staticBind.getOrElse(throw new NoSuchElementException) // XXX TODO

            case XFORMS_OUTPUT_QNAME | XXFORMS_TEXT_QNAME =>

              val output =
                for {
                  isImageMediatype     <- c.getOrElse[Boolean]("isImageMediatype")(false)
                  isVideoMediatype     <- c.getOrElse[Boolean]("isVideoMediatype")(false)
                  isAudioMediatype     <- c.getOrElse[Boolean]("isAudioMediatype")(false)
                  isHtmlMediatype      <- c.getOrElse[Boolean]("isHtmlMediatype")(false)
                  isDownloadAppearance <- c.getOrElse[Boolean]("isDownloadAppearance")(false)
                  staticValue          <- c.getOrElse[Option[String]]("staticValue")(None)
                  mediatypeBinding     <- c.getOrElse[Option[SingleItemBinding]]("mediatypeBinding")(None)
                  filenameBinding      <- c.getOrElse[Option[SingleItemBinding]]("filenameBinding")(None)
                  sizeBinding          <- c.getOrElse[Option[SingleItemBinding]]("sizeBinding")(None)
                  hashAlgorithmBinding <- c.getOrElse[Option[SingleItemBinding]]("hashAlgorithmBinding")(None)
                  hashValueBinding     <- c.getOrElse[Option[SingleItemBinding]]("hashValueBinding")(None)
                } yield
                  new OutputControl(
                    index,
                    element,
                    controlStack.headOption,
                    None,
                    staticId,
                    prefixedId,
                    namespaceMapping,
                    scope,
                    containerScope
                  )(
                    isImageMediatype     = isImageMediatype,
                    isVideoMediatype     = isVideoMediatype,
                    isAudioMediatype     = isAudioMediatype,
                    isHtmlMediatype      = isHtmlMediatype,
                    isDownloadAppearance = isDownloadAppearance,
                    staticValue          = staticValue,
                    mediatypeBinding     = mediatypeBinding,
                    filenameBinding      = filenameBinding,
                    sizeBinding          = sizeBinding,
                    hashAlgorithmBinding = hashAlgorithmBinding,
                    hashValueBinding     = hashValueBinding
                  )

              output.getOrElse(throw new NoSuchElementException) // XXX TODO

            case XFORMS_SELECT_QNAME | XFORMS_SELECT1_QNAME =>

              val select =
                for {
                  staticItemset     <- c.getOrElse[Option[Itemset]]("staticItemset")(None)
                  singleItemItemset <- c.getOrElse[Boolean]("singleItemItemset")(false)
                  useCopy           <- c.getOrElse[Boolean]("useCopy")(false)
                  mustEncodeValues  <- c.getOrElse[Option[Boolean]]("mustEncodeValues")(None)
                  itemsetAnalysis   <- c.getOrElse[Option[XPathAnalysis]]("itemsetAnalysis")(None)
                } yield
                  new SelectionControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)(
                    staticItemset,
                    singleItemItemset,
                    useCopy,
                    mustEncodeValues
                  ) |!> (_.itemsetAnalysis = itemsetAnalysis)

              select.getOrElse(throw new NoSuchElementException) // XXX TODO

            case qName if LHHA.QNamesSet(qName) =>

              val lhha =
                for {
                  expressionOrConstant      <- c.get[Either[String, String]]("expressionOrConstant")
                  isPlaceholder             <- c.getOrElse[Boolean]("isPlaceholder")(false)
                  containsHTML              <- c.getOrElse[Boolean]("containsHTML")(false)
                  hasLocalMinimalAppearance <- c.getOrElse[Boolean]("hasLocalMinimalAppearance")(false)
                  hasLocalFullAppearance    <- c.getOrElse[Boolean]("hasLocalFullAppearance")(false)
                  hasLocalLeftAppearance    <- c.getOrElse[Boolean]("hasLocalLeftAppearance")(false)
                  forValidationId           <- c.getOrElse[Option[String]]("forValidationId")(None)
                } yield
                  new LHHAAnalysis(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope,
                    expressionOrConstant,
                    isPlaceholder,
                    containsHTML,
                    hasLocalMinimalAppearance,
                    hasLocalFullAppearance,
                    hasLocalLeftAppearance,
                    forValidationId
                  )

              lhha.getOrElse(throw new NoSuchElementException) // XXX TODO

            case qName: dom.QName if EventHandler.isAction(qName) =>

              if (c.value.asObject.exists(_.contains("isEventHandler")) || EventHandler.isEventHandler(element)) {

                val eventHandler =
                  for {
                    keyText                <- c.getOrElse[Option[String]]("keyText")(None)
                    keyModifiers           <- c.getOrElse[Set[Modifier]]("keyModifiers")(Set.empty)
                    eventNames             <- c.getOrElse[Set[String]]("eventNames")(Set.empty)
                    isAllEvents            <- c.getOrElse[Boolean]("isAllEvents")(false)
                    isCapturePhaseOnly     <- c.getOrElse[Boolean]("isCapturePhaseOnly")(false)
                    isTargetPhase          <- c.getOrElse[Boolean]("isTargetPhase")(true)
                    isBubblingPhase        <- c.getOrElse[Boolean]("isBubblingPhase")(true)
                    propagate              <- c.getOrElse[Propagate]("propagate")(Propagate.Continue)
                    isPerformDefaultAction <- c.getOrElse[Perform]("isPerformDefaultAction")(Perform.Perform)
                    isPhantom              <- c.getOrElse[Boolean]("isPhantom")(false)
                    isIfNonRelevant        <- c.getOrElse[Boolean]("isIfNonRelevant")(false)
                    isXBLHandler           <- c.getOrElse[Boolean]("isXBLHandler")(false)
                    observersPrefixedIds   <- c.getOrElse[Set[String]]("observersPrefixedIds")(Set.empty)
                    targetPrefixedIds      <- c.getOrElse[Set[String]]("targetPrefixedIds")(Set.empty)
                  } yield {
                    // NOTE: See comment in `MessageActionBuilder` about the duplication, etc.
                    val eh =
                      if (EventHandler.isContainerAction(element.getQName))
                        new EventHandler(
                          index,
                          element,
                          controlStack.headOption,
                          None,
                          staticId,
                          prefixedId,
                          namespaceMapping,
                          scope,
                          containerScope,
                          keyText,
                          Set.empty,//keyModifiers,
                          eventNames,
                          isAllEvents,
                          isCapturePhaseOnly,
                          isTargetPhase,
                          isBubblingPhase,
                          propagate,
                          isPerformDefaultAction,
                          isPhantom,
                          isIfNonRelevant,
                          isXBLHandler
                        ) with WithChildrenTrait
                      else if (isMessageAction(element.getQName) || isValueAction(element.getQName))
                        new EventHandler(
                          index,
                          element,
                          controlStack.headOption,
                          None,
                          staticId,
                          prefixedId,
                          namespaceMapping,
                          scope,
                          containerScope,
                          keyText,
                          keyModifiers,
                          eventNames,
                          isAllEvents,
                          isCapturePhaseOnly,
                          isTargetPhase,
                          isBubblingPhase,
                          propagate,
                          isPerformDefaultAction,
                          isPhantom,
                          isIfNonRelevant,
                          isXBLHandler
                        ) with WithExpressionOrConstantTrait {
                          val expressionOrConstant: Either[String, String] = c.get[Either[String, String]]("expressionOrConstant").getOrElse(throw new NoSuchElementException) // XXX TODO
                        }
                      else
                        new EventHandler(
                          index,
                          element,
                          controlStack.headOption,
                          None,
                          staticId,
                          prefixedId,
                          namespaceMapping,
                          scope,
                          containerScope,
                          keyText,
                          keyModifiers,
                          eventNames,
                          isAllEvents,
                          isCapturePhaseOnly,
                          isTargetPhase,
                          isBubblingPhase,
                          propagate,
                          isPerformDefaultAction,
                          isPhantom,
                          isIfNonRelevant,
                          isXBLHandler
                        )
                    eh.observersPrefixedIds = observersPrefixedIds
                    eh.targetPrefixedIds    = targetPrefixedIds

                    eh
                  }

                eventHandler.getOrElse(throw new NoSuchElementException) // XXX TODO

              } else {
                if (EventHandler.isContainerAction(element.getQName))
                  new ElementAnalysis(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope) with ActionTrait with WithChildrenTrait
                else if (isMessageAction(element.getQName) || isValueAction(element.getQName))
                  new ElementAnalysis(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope) with ActionTrait with WithExpressionOrConstantTrait {
                    val expressionOrConstant: Either[String, String] = c.get[Either[String, String]]("expressionOrConstant").getOrElse(throw new NoSuchElementException) // XXX TODO
                  }
                else
                  new ElementAnalysis(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope) with ActionTrait
              }

            case qName if VariableAnalysis.VariableQNames(qName) =>

              val variable =
                for {
                  name                 <- c.get[String]("name")
                  expressionOrConstant <- c.get[Either[String, String]]("expressionOrConstant")
                } yield {
                  if (controlStack.headOption exists (_.localName == XFORMS_MODEL_QNAME.localName))
                    new ModelVariable(
                      index,
                      element,
                      controlStack.headOption,
                      None,
                      staticId,
                      prefixedId,
                      namespaceMapping,
                      scope,
                      containerScope,
                      name,
                      expressionOrConstant
                    )
                  else
                    new VariableControl(
                      index,
                      element,
                      controlStack.headOption,
                      None,
                      staticId,
                      prefixedId,
                      namespaceMapping,
                      scope,
                      containerScope,
                      name,
                      expressionOrConstant
                    )
                }

              variable.getOrElse(throw new NoSuchElementException) // XXX TODO

            // Itemsets
            case XFORMS_CHOICES_QNAME | XFORMS_ITEM_QNAME | XFORMS_ITEMSET_QNAME =>
              new ElementAnalysis(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope) with WithChildrenTrait
            case XFORMS_HEADER_QNAME =>
              new HeaderControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case XFORMS_VALUE_QNAME | XFORMS_NAME_QNAME =>

              val nestedNameOrValueControl =
                for {
                  expressionOrConstant <- c.get[Either[String, String]]("expressionOrConstant")
                } yield
                  new NestedNameOrValueControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope, expressionOrConstant)

              nestedNameOrValueControl.getOrElse(throw new NoSuchElementException) // XXX TODO

            case XFORMS_COPY_QNAME =>
              new ElementAnalysis(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope) with RequiredSingleNode

            // Roots
            case XBL_TEMPLATE_QNAME =>
              new ContainerControl(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope)
            case ROOT_QNAME =>
              new RootControl(index, element, staticId, prefixedId, namespaceMapping, scope, containerScope, None)
            case _ =>
              new ElementAnalysis(index, element, controlStack.headOption, None, staticId, prefixedId, namespaceMapping, scope, containerScope) {}
          }

        Index.indexNewControl(newControl)

        // Set XPath analysis
        newControl.contextAnalysis = None
        newControl.bindingAnalysis = bindingAnalysis
        newControl.valueAnalysis   = valueAnalysis

        // We can't set `Model`s immediately, so we store the mapping and do it once the whole tree has been built
        modelOptRef foreach { modelRef =>
          collectedModelRefs += modelRef -> (newControl :: collectedModelRefs.getOrElse(modelRef, Nil))
        }

        newControl match {
          case withChildren: WithChildrenTrait =>
            controlStack ::= withChildren
            c.getOrElse[Iterable[ElementAnalysis]]("children")(Nil) foreach withChildren.addChildren
            controlStack = controlStack.tail
          case _ =>
        }

        newControl
      }

    implicit val decodeScriptType     : Decoder[ScriptType]      = deriveDecoder
    implicit val decodeShareableScript: Decoder[ShareableScript] = deriveDecoder
    implicit val decodeStaticScript   : Decoder[StaticScript]    = deriveDecoder

    implicit val decodeTopLevelPartAnalysis: Decoder[TopLevelPartAnalysisImpl] = (c: HCursor) =>
      for {
        startScope          <- c.get[Int]("startScopeRef").map(collectedScopes)
        topLevelControls    <- c.get[Iterable[ElementAnalysis]]("topLevelControls")
        scriptsByPrefixedId <- c.get[Map[String, StaticScript]]("scriptsByPrefixedId")
        uniqueJsScripts     <- c.get[List[ShareableScript]]("uniqueJsScripts")
        globals             <- c.get[List[SAXStore]]("globals")
      } yield
        TopLevelPartAnalysisImpl(
          startScope,
          topLevelControls,
          scriptsByPrefixedId,
          uniqueJsScripts,
          globals,
          Index.controlAnalysisMap,
          Index.controlTypes,
          Index.lhhas,
          Index.eventHandlers,
          Index.models,
          Index.attributes,
          Index.select1Groups,
          Index.namespaces,
          functionLibrary
        )

    implicit val decodeProperty: Decoder[PropertyParams] = (c: HCursor) =>
      for {
        name        <- c.get[String]("name")
        typeQName   <- c.get[Int]("type")
        stringValue <- c.get[String]("value")
        namespaces  <- c.get[Int]("namespaces")
        profiles    <- c.getOrElse[List[String]]("profiles")(Nil)
      } yield
        PropertyParams(collectedNamespaces(namespaces), name, collectedQNames(typeQName), stringValue, profiles)

    implicit val decodeXFormsStaticState: Decoder[XFormsStaticState] = (c: HCursor) =>
      for {
        strings             <- c.get[IndexedSeq[String]]("strings")
        _ = {
          collectedStrings = strings
        }
        namespaces           <- c.get[IndexedSeq[Map[String, String]]]("namespaces")
        _ = {
          collectedNamespaces = namespaces
        }
        qNames               <- c.get[IndexedSeq[dom.QName]]("qnames")
        _ = {
          collectedQNames = qNames
        }
        nonDefaultProperties <- c.get[Map[String, (String, Boolean)]]("nonDefaultProperties")
        properties           <- c.get[Iterable[PropertyParams]]("properties")
        commonBindings       <- c.get[IndexedSeq[CommonBinding]]("commonBindings")
        _ = {
          collectedCommonBindings = commonBindings
        }
        scopes               <- c.get[IndexedSeq[Scope]]("scopes")
        _ = {
          collectedScopes = scopes
        }
        topLevelPart         <- c.get[TopLevelPartAnalysisImpl]("topLevelPart")
        template             <- c.get[SAXStore]("template")
      } yield {

        // Do this *after* the top-level template has been deserialized
        topLevelPart.marks = collectedSAXStoreMarks

        PropertyLoader.setServerPropertyStore(
          SimplePropertyStore(
            PropertySet(
              properties,
              eTag = System.currentTimeMillis().toString
            ),
            Map.empty
          )
        )

        // Set collected `Model` information on elements
        for {
          (modelRef, elems) <- collectedModelRefs
          modelOpt          = Index.controlAnalysisMap.get(modelRef).flatMap(_.narrowTo[Model])
          elem              <- elems
        } locally {
          elem.model = modelOpt
          // https://github.com/orbeon/orbeon-forms/issues/6670
          PartAnalysisSupport.setLangOnElement(topLevelPart.getAttributeControl, elem)
        }

        // Set language on root element
        // https://github.com/orbeon/orbeon-forms/issues/6879
        topLevelPart
          .getTopLevelControls
          .collectFirst { case r: RootControl => r }
          .foreach { rootControlAnalysis =>
            rootControlAnalysis.lang =
              PartAnalysisSupport.findLangRefFromChildren(topLevelPart.getAttributeControl, rootControlAnalysis)
                .getOrElse(LangRef.None)
          }

        // Set collected `Model` orderings
        for {
          (modelRef, (recalculateOrder, defaultValueOrder)) <- collectedModelOrderings
          model <- Index.controlAnalysisMap.get(modelRef) flatMap (_.narrowTo[Model])
        } locally {
          model.recalculateOrder  = recalculateOrder  map (_ map model.bindsById toList)
          model.defaultValueOrder = defaultValueOrder map (_ map model.bindsById toList)
        }

        // Resolve mirrored child bind references
        for {
          (staticBind, childBindRefs) <- collectedMirroredBindRefs
        } locally {
          staticBind.mirroredChildBinds =
            childBindRefs.flatMap(Index.controlAnalysisMap.get(_).flatMap(_.narrowTo[StaticBind]))
          if (staticBind.mirroredChildBinds.exists(_.hasEmptyNonRelevantInSubtree)) {
            staticBind.bindTree.hasEmptyNonRelevantBind = true
            staticBind.bindTree.mustRecalculate         = true
          }
        }

        // Connect dependent models
        PartAnalysisSupport.connectDependentModels(Index.models, Index.controlAnalysisMap(_).asInstanceOf[Model])

        // Compact all ElementAnalysis instances on the client as well so `_compileElement` is released
        Index.controlAnalysisMap.valuesIterator.foreach { c =>
          val ownXmlBaseOpt = c.compileElementOpt.flatMap(_.attributeValueOpt(XMLConstants.XML_BASE_QNAME)).filterNot { s =>
            s == "." &&
              ElementAnalysis
                .ancestorsIterator(c, includeSelf = false)
                .flatMap(_.attributeValueOpt(XMLConstants.XML_BASE_QNAME))
                .nextOption()
                .contains(".")
          }
          c.compactForRuntime(ownXmlBaseOpt)
        }

        XFormsStaticStateImpl(
          nonDefaultProperties,
          Int.MaxValue,
          topLevelPart,
          AnnotatedTemplate(template).some,
          resourceResolverOpt
        ) // TODO: serialize `globalMaxSizeProperty` from server
      }

    decode[XFormsStaticState](jsonString) match {
      case Left(error) =>
        println(error.getMessage)
        throw error
      case Right(result) => result
    }
  }
}

object XFormsStaticStateImpl {

  def apply(
    _nonDefaultProperties        : Map[String, (String, Boolean)],
    globalMaxSizePerFileProperty : Int,
    _topLevelPart                : TopLevelPartAnalysis,
    _template                    : Option[AnnotatedTemplate],
    _resourceResolverOpt         : Option[ResourceResolver],
  )(implicit
    _logger                      : IndentedLogger
  ): XFormsStaticState = {

    val staticProperties = new XFormsStaticStateStaticPropertiesImpl(_nonDefaultProperties, globalMaxSizePerFileProperty) {
      def isPEFeatureEnabled(featureRequested: Boolean, featureName: String): Boolean = featureRequested
    }

    val dynamicProperties = new XFormsStaticStateDynamicPropertiesImpl(_nonDefaultProperties, _topLevelPart)

    new XFormsStaticState {

      def getIndentedLogger: IndentedLogger = _logger

      def digest: String = "" // XXX TODO
      def encodedState: String = "" // XXX TODO

      val topLevelPart: TopLevelPartAnalysis = _topLevelPart
      val template: Option[AnnotatedTemplate] = _template

      def isHTMLDocument: Boolean = true // TODO

      // TODO: serialize/deserialize
      val sanitizeInput: String => String = identity // XXX TODO

      def nonDefaultProperties: Map[String, (String, Boolean)] = _nonDefaultProperties

      // Delegate (Scala 3's `export` would be nice!)
      // export staticProperties._
      // export dynamicProperties._
      def isPEFeatureEnabled(featureRequested: Boolean, featureName: String): Boolean =
        staticProperties.isPEFeatureEnabled(featureRequested, featureName)

      def isClientStateHandling               : Boolean          = staticProperties.isClientStateHandling
      def isServerStateHandling               : Boolean          = staticProperties.isServerStateHandling
      def isXPathAnalysis                     : Boolean          = staticProperties.isXPathAnalysis
      def isCalculateDependencies             : Boolean          = staticProperties.isCalculateDependencies
      def singleUseStaticState                : Boolean          = staticProperties.singleUseStaticState
      def allowErrorRecoveryOnInit            : Boolean          = staticProperties.allowErrorRecoveryOnInit
      def isInlineResources                   : Boolean          = staticProperties.isInlineResources
      def uploadMaxSizePerFile                : MaximumSize      = staticProperties.uploadMaxSizePerFile
      def uploadMaxSizeAggregatePerControl    : MaximumSize      = staticProperties.uploadMaxSizeAggregatePerControl
      def uploadMaxSizeAggregatePerForm       : MaximumSize      = staticProperties.uploadMaxSizeAggregatePerForm
      def staticProperty       (name: String) : Any              = staticProperties.staticProperty       (name)
      def staticStringProperty (name: String) : String           = staticProperties.staticStringProperty (name)
      def staticBooleanProperty(name: String) : Boolean          = staticProperties.staticBooleanProperty(name)
      def staticIntProperty    (name: String) : Int              = staticProperties.staticIntProperty    (name)
      def allowedExternalEvents               : Set[String]      = staticProperties.allowedExternalEvents
      def propertyProfileOpt                  : Option[String]   = staticProperties.propertyProfileOpt

      def propertyMaybeAsExpression(name: String) : Either[Any, StaticXPath.CompiledExpression] = dynamicProperties.propertyMaybeAsExpression(name)

      def baselineAssets: XFormsAssets = XFormsAssets(Nil, Nil)
      def bindingAssets: XBLAssets = XBLAssets(Nil, Nil)

      private val uriCache = mutable.Map[URI, URI]()

      def fromUriCacheOrElse(uri: URI, compute: => URI): URI =
        uriCache.getOrElseUpdate(uri, compute)

      def clearUriCache(): Unit = {
        uriCache.values
          .filter(_.getScheme == "blob") // should be the case for all URIs in the cache
          .foreach(uri => {
            debug(s"revoking blob URL: `$uri`")
            org.scalajs.dom.URL.revokeObjectURL(uri.toString)
          })
        uriCache.clear()
      }

      val resourceResolverOpt: Option[ResourceResolver] = _resourceResolverOpt
    }
  }
}

abstract class TopLevelPartAnalysisImpl
  extends TopLevelPartAnalysis
    with PartModelAnalysis
    with PartControlsAnalysis
    with PartEventHandlerAnalysis {

  // TODO: Consider making this work in the JavaScript environment. However it is not a priority.
  def getStaticXPathErrors: List[(String, Option[Throwable], XPathErrorDetails)] = Nil

  // This is set after construction because we deserialize the template and the `TopLevelPartAnalysis` separately
  var marks: Map[String, SAXStore#Mark] = Map.empty

  def getMark(prefixedId: String): Option[SAXStore#Mark] =
    marks.get(prefixedId)
}

object TopLevelPartAnalysisImpl {

  def apply(
    _startScope          : Scope,
    _topLevelControls    : Iterable[ElementAnalysis],
    _scriptsByPrefixedId : Map[String, StaticScript],
    _uniqueJsScripts     : List[ShareableScript],
    _globals             : List[SAXStore],
    _controlAnalysisMap  : mutable.LinkedHashMap[String, ElementAnalysis],
    _controlTypes        : mutable.HashMap[String, mutable.LinkedHashMap[String, ElementAnalysis]],
    lhhas                : mutable.Buffer[LHHAAnalysis],
    eventHandlers        : mutable.Buffer[EventHandler],
    models               : mutable.Buffer[Model],
    attributes           : mutable.Buffer[AttributeControl],
    select1Groups        : mutable.Map[String, mutable.Buffer[SelectionControl]],
    namespaces           : Map[String, NamespaceMapping],
    _functionLibrary     : FunctionLibrary)(implicit
    logger               : IndentedLogger
  ): TopLevelPartAnalysisImpl = {

    val partAnalysis =
      new TopLevelPartAnalysisImpl {

        def bindingIncludes: Set[String] = Set.empty // XXX TODO

        def bindingsIncludesAreUpToDate: Boolean = true

        def debugOutOfDateBindingsIncludes: String = "" // XXX TODO

        override val controlAnalysisMap: mutable.LinkedHashMap[String, ElementAnalysis] = _controlAnalysisMap
        override val controlTypes: mutable.HashMap[String, mutable.LinkedHashMap[String, ElementAnalysis]] = _controlTypes

        val startScope: Scope = _startScope

        def findControlAnalysis(prefixedId: String): Option[ElementAnalysis] =
          controlAnalysisMap.get(prefixedId)

        def wrapElement(elem: dom.Element): om.NodeInfo =
          NodeInfoFactory.elementInfo(elem)

        def parent: Option[PartAnalysis] = None
        def isTopLevelPart: Boolean = true
        def isDesignTimePart: Boolean = false

        val functionLibrary: FunctionLibrary = _functionLibrary

        def getNamespaceMapping(prefixedId: String): Option[NamespaceMapping] =
          namespaces.get(prefixedId)

        def hasControls: Boolean =
          getTopLevelControls.nonEmpty || _globals.nonEmpty

        override val getTopLevelControls: List[ElementAnalysis] = _topLevelControls.toList

        def getNamespaceMapping(prefix: String, element: dom.Element): NamespaceMapping = {

          val id = element.idOrThrow
          val prefixedId = if (prefix ne null) prefix + id else id

          getNamespaceMapping(prefixedId) getOrElse
            (throw new IllegalStateException(s"namespace mappings not cached for prefix `$prefix` on element `${element.toDebugString}`"))
        }

        def iterateGlobals: Iterator[Global] = _globals.map(Global(_, null)).iterator

        def allXblAssetsMaybeDuplicates: Iterable[(dom.QName, XBLAssets)] = Nil

        def containingScope(prefixedId: String): Scope = throw new NotImplementedError("containingScope")

        def scopeForPrefixedId(prefixedId: String): Scope =
          findControlAnalysis(prefixedId) map
            (_.scope)                     getOrElse
            (throw new IllegalStateException(s"missing scope information for $prefixedId"))

        def scriptsByPrefixedId: Map[String, StaticScript] = _scriptsByPrefixedId
        def uniqueJsScripts: List[ShareableScript] = _uniqueJsScripts
      }

    for (model <- models)
      partAnalysis.indexModel(model)

    for (lhha <- lhhas)
      PartAnalysisSupport.attachToControl(partAnalysis.findControlAnalysis, lhha)

    partAnalysis.registerEventHandlers(eventHandlers)
    partAnalysis.indexAttributeControls(attributes)
    partAnalysis.indexSelect1Groups(select1Groups)

    partAnalysis
  }
}
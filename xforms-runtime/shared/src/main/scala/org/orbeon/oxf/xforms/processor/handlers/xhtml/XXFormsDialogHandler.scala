package org.orbeon.oxf.xforms.processor.handlers.xhtml

import cats.syntax.option.*
import org.orbeon.oxf.xforms.analysis.ElementAnalysis
import org.orbeon.oxf.xforms.analysis.controls.{LHHA, StaticLHHASupport}
import org.orbeon.oxf.xforms.control.XFormsControl
import org.orbeon.oxf.xforms.control.controls.XXFormsDialogControl
import org.orbeon.oxf.xforms.processor.handlers.{HandlerContext, XFormsBaseHandler}
import org.orbeon.oxf.xml.SaxSupport.*
import org.orbeon.oxf.xml.{XMLConstants, XMLReceiver, XMLUtils}
import org.orbeon.xforms.XFormsNames
import org.xml.sax.Attributes
import org.xml.sax.helpers.AttributesImpl


/**
 * Handle xxf:dialog.
 *
 * TODO: Subclasses per appearance.
 */
class XXFormsDialogHandler(
  uri             : String,
  localname       : String,
  qName           : String,
  attributes      : Attributes,
  elementAnalysis : ElementAnalysis,
  handlerContext  : HandlerContext
) extends
  XFormsBaseHandlerXHTML(
    uri,
    localname,
    qName,
    attributes,
    handlerContext,
    repeating  = false,
    forwarding = true
  ) {

  override def start(): Unit = {

    val effectiveDialogId = handlerContext.getEffectiveId(attributes)
    val dialogXFormsControl = containingDocument.getControlByEffectiveId(effectiveDialogId).asInstanceOf[XXFormsDialogControl]

    // Find classes to add
    // NOTE: attributes logic duplicated in `XXFormsDialogControl`
    // Get values statically so we can handle the case of the repeat template
    // TODO: 2020-02-27: There are no more repeat templates. Check this.

    // TODO: Pass `dialogXFormsControl` instead of `null`?
    val classes = getInitialClasses(uri, localname, attributes, elementAnalysis, null, incrementalDefault = false, staticLabel = None)
    classes.append(" xforms-dialog-")

    val explicitLevel = attributes.getValue("level")

    val level =
      if (explicitLevel eq null)
        if (XFormsControl.appearances(elementAnalysis).contains(XFormsNames.XFORMS_MINIMAL_APPEARANCE_QNAME))
          "modeless"
        else
          "modal"
      else
        explicitLevel

    classes.append(level)
    classes.append(" xforms-dialog-close-")
    classes.append(! dialogXFormsControl.extensionAttributeValue(XFormsNames.CLOSE_QNAME).contains("false"))
    classes.append(" xforms-dialog-draggable-false")
    classes.append(" xforms-dialog-visible-")
    classes.append(dialogXFormsControl.isDialogVisible)

    val xhtmlPrefix = handlerContext.findXHTMLPrefix
    val dialogQName = XMLUtils.buildQName(xhtmlPrefix, "dialog")
    val divQName    = XMLUtils.buildQName(xhtmlPrefix, "div")

    implicit val receiver: XMLReceiver = handlerContext.controller.output

    val labelValueOpt =
      if (dialogXFormsControl != null)
        dialogXFormsControl.getLabel(handlerContext.collector)
      else
        None

    // The head shows the label and gives the dialog its accessible name. Its id follows the scheme of other label ids,
    // so it can't collide with a control id. When the label changes, the client replaces the content of the head, so
    // the name follows.
    val headIdOpt =
      elementAnalysis match {
        case s: StaticLHHASupport if s.hasDirectLhha(LHHA.Label) =>
          XFormsBaseHandler.getLHHACIdWithNs(containingDocument, effectiveDialogId, XFormsBaseHandlerXHTML.LHHACodes(LHHA.Label)).some
        case _ =>
          None
      }

    val dialogAtts = XFormsBaseHandler.getIdClassXHTMLAttributes(containingDocument, attributes, classes.toString, effectiveDialogId.some)

    // Keep a name given by the author
    if (dialogAtts.getValue("aria-labelledby") == null && dialogAtts.getValue("aria-label") == null)
      headIdOpt.foreach(dialogAtts.addOrReplace("aria-labelledby", _))

    receiver.startElement(XMLConstants.XHTML_NAMESPACE_URI, "dialog", dialogQName, dialogAtts)

    // Child `xh:div` for label
    val headAtts = new AttributesImpl
    headAtts.addOrReplace(XFormsNames.CLASS_QNAME, "xxforms-dialog-head")
    headIdOpt.foreach(headAtts.addOrReplace(XFormsNames.ID_QNAME, _))
    receiver.startElement(XMLConstants.XHTML_NAMESPACE_URI, "div", divQName, headAtts)
    XFormsBaseHandlerXHTML.outputLabelTextIfNotEmpty(labelValueOpt, xhtmlPrefix, mustOutputHTMLFragment = false, Option(dialogXFormsControl.getLocationData))
    receiver.endElement(XMLConstants.XHTML_NAMESPACE_URI, "div", divQName)

    // Child `xh:div` for body
    receiver.startElement(XMLConstants.XHTML_NAMESPACE_URI, "div", divQName, newAttributes(XFormsNames.CLASS_QNAME, "xxforms-dialog-body"))
  }

  override def end(): Unit = {
    val xhtmlPrefix = handlerContext.findXHTMLPrefix
    val dialogQName = XMLUtils.buildQName(xhtmlPrefix, "dialog")
    val divQName = XMLUtils.buildQName(xhtmlPrefix, "div")
    val contentHandler = handlerContext.controller.output
    contentHandler.endElement(XMLConstants.XHTML_NAMESPACE_URI, "div", divQName)
    contentHandler.endElement(XMLConstants.XHTML_NAMESPACE_URI, "dialog", dialogQName)
  }
}
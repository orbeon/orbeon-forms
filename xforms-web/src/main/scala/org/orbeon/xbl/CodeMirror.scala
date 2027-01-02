package org.orbeon.xbl

import io.udash.wrappers.jquery.JQueryPromise
import org.orbeon.facades
import org.orbeon.oxf.util.StringUtils.OrbeonStringOps
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.facade.XBLCompanion
import org.orbeon.xforms.{AjaxClient, AjaxEvent, DocumentAPI, KeyboardShortcuts, XFormsXbl}
import org.scalajs.dom
import org.scalajs.dom.{ResizeObserver, html}
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.|


object CodeMirror {

  XFormsXbl.declareCompanion("fr|code-mirror", js.constructorOf[CodeMirrorCompanion])

  class CodeMirrorCompanion(containerElem: html.Element) extends XBLCompanion {

    private var editor                   : facades.CodeMirror          = null
    private var searchBarOpt             : Option[CodeMirrorSearchBar] = None
    private var handlers                 : js.Dictionary[js.Function]  = js.Dictionary()
    private var resizeObserverOpt        : Option[ResizeObserver]      = None
    private var hasFocus                 : Boolean                     = false
    private var isInternalFocusMove      : Boolean                     = false
    private var isReadOnlyState          : Boolean                     = false
    private var userChangedSinceLastBlur : Boolean                     = false
    private var lastExternalValue        : String                      = ""

    private var containerFocusOutFn      : Option[js.Function1[dom.FocusEvent, Unit]]    = None
    private var containerKeyDownFn       : Option[js.Function1[dom.KeyboardEvent, Unit]] = None
    private var dialogElemOpt            : Option[html.Element]                          = None
    private var dialogKeyDownFn          : Option[js.Function1[dom.KeyboardEvent, Unit]] = None
    private var dialogClickFn            : Option[js.Function1[dom.MouseEvent, Unit]]    = None

    override def init(): Unit = {
      val editorElement = containerElem.querySelectorT(".xbl-fr-code-mirror-editor")
      val theme         = editorElement.dataset.get("codeMirrorTheme").flatMap(_.trimAllToOpt).getOrElse("default")
      val mediatype     = editorElement.dataset.get("codeMirrorMediatype").flatMap(_.trimAllToOpt).getOrElse("application/xml")
      val isAppleOs     = KeyboardShortcuts.isAppleOs

      this.editor = new facades.CodeMirror(
        editorElement,
        js.Dictionary(
          "mode"         -> mediatype,
          "lineNumbers"  -> true,
          "lineWrapping" -> true,
          "indentUnit"   -> 4,
          "theme"        -> theme,
          "foldGutter"   -> true,
          "gutters"      -> js.Array("CodeMirror-linenumbers", "CodeMirror-foldgutter"),
          "extraKeys"    -> js.Dictionary(
            "Ctrl-Q"        -> ((cm: js.Dynamic) => cm.foldCode(cm.getCursor())),
            "Cmd-Enter"     -> js.Any.fromFunction0(userCmdCtrlEnter _),
            "Ctrl-Enter"    -> js.Any.fromFunction0(userCmdCtrlEnter _),
            "Cmd-F"         -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.open(showReplace = false))),
            "Ctrl-F"        -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.open(showReplace = false))),
            "Cmd-Alt-F"     -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.open(showReplace = true))),
            "Ctrl-H"        -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.open(showReplace = true))),
            "Shift-Ctrl-F"  -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.open(showReplace = true))),
            "Cmd-G"         -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.navigate(backwards = false))),
            "Shift-Cmd-G"   -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.navigate(backwards = true))),
            "Ctrl-G"        -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.navigate(backwards = false))),
            "Shift-Ctrl-G"  -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.navigate(backwards = true))),
            "F3"            -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.navigate(backwards = false))),
            "Shift-F3"      -> js.Any.fromFunction0(() => searchBarOpt.foreach(_.navigate(backwards = true))),
            "Esc"           -> (false: js.Any)
          )
        )
      )

      this.isReadOnlyState = isMarkedReadonly
      val searchBar = new CodeMirrorSearchBar(
        editorElement     = editorElement,
        editor            = this.editor,
        isReadOnly        = () => this.isReadOnlyState,
        isAppleOs         = isAppleOs,
        withInternalFocus = withInternalFocusMove,
        onOpenStateChange = isOpen =>
          this.dialogElemOpt.foreach { dialogElem =>
            dialogElem.querySelectorAllT("[data-fr-code-mirror-find]").foreach { btn =>
              if (isOpen) btn.setAttribute("hidden", "")
              else        btn.removeAttribute("hidden")
            }
          }
      )
      this.searchBarOpt = Some(searchBar)

      this.handlers = js.Dictionary(
        "change" -> this.codeMirrorChange _,
        "focus"  -> this.codeMirrorFocus _,
        "blur"   -> this.codeMirrorBlur _
      )

      this.handlers.foreach { case (key, value) => this.editor.on(key, value) }

      val onContainerFocusOut: js.Function1[dom.FocusEvent, Unit] = (e: dom.FocusEvent) => {
        if (! this.isInternalFocusMove) {
          val related = Option(e.relatedTarget).collect { case n: dom.Node => n }
          val stillInside = related.exists(containerElem.contains)
          if (! stillInside) {
            this.hasFocus = false
            flushUserChangesIfNeeded()
          }
        }
      }
      containerElem.addEventListener("focusout", onContainerFocusOut)
      this.containerFocusOutFn = Some(onContainerFocusOut)

      // CodeMirror 5 calls preventDefault() on handled shortcuts without calling stopPropagation().
      // Stop propagation here so Mousetrap and enclosing dialog keydown listeners don't double-handle them.
      val onContainerKeyDown: js.Function1[dom.KeyboardEvent, Unit] = (e: dom.KeyboardEvent) => {
        if (e.key == "Escape" && searchBar.isOpen) {
          e.preventDefault()
          e.stopPropagation()
          searchBar.close()
        } else if (e.defaultPrevented) {
          e.stopPropagation()
        }
      }
      containerElem.addEventListener("keydown", onContainerKeyDown)
      this.containerKeyDownFn = Some(onContainerKeyDown)

      containerElem.closestOpt("dialog").foreach { dialogElem =>
        this.dialogElemOpt = Some(dialogElem)

        // Populate platform shortcut hint on any Find trigger button in the enclosing dialog
        val shortcutDisplay = if (isAppleOs) "⌘F" else "Ctrl+F"
        dialogElem.querySelectorAllT("[data-fr-code-mirror-find]").foreach { btn =>
          btn.querySelectorOpt("[data-fr-code-mirror-find-shortcut]") match {
            case Some(kbd) =>
              kbd.textContent = shortcutDisplay
            case None =>
              val baseTitle = Option(btn.getAttribute("title")).flatMap(_.trimAllToOpt).getOrElse(
                CodeMirrorSearch.SearchI18n.fromElement(editorElement).find
              )
              if (! baseTitle.contains(shortcutDisplay))
                btn.setAttribute("title", s"$baseTitle ($shortcutDisplay)")
          }
        }

        val onDialogKeyDown: js.Function1[dom.KeyboardEvent, Unit] = (e: dom.KeyboardEvent) => {
          if (isActiveEditorInDialog(dialogElem)) {
            if (e.key == "Escape" && searchBar.isOpen) {
              e.preventDefault()
              e.stopPropagation()
              searchBar.close()
            } else if (CodeMirrorSearch.isFindShortcut(e, isAppleOs)) {
              e.preventDefault()
              e.stopPropagation()
              searchBar.open(showReplace = false)
            } else if (CodeMirrorSearch.isReplaceShortcut(e, isAppleOs)) {
              e.preventDefault()
              e.stopPropagation()
              searchBar.open(showReplace = true)
            } else if (searchBar.isOpen) {
              CodeMirrorSearch.isFindNextOrPrevShortcut(e, isAppleOs).foreach { backwards =>
                e.preventDefault()
                e.stopPropagation()
                searchBar.navigate(backwards)
              }
            }
          }
        }
        dialogElem.addEventListener("keydown", onDialogKeyDown, useCapture = true)
        this.dialogKeyDownFn = Some(onDialogKeyDown)

        val onDialogClick: js.Function1[dom.MouseEvent, Unit] = (e: dom.MouseEvent) => {
          if (isActiveEditorInDialog(dialogElem)) {
            e.target match {
              case el: dom.Element if el.closestOpt("[data-fr-code-mirror-find]").isDefined =>
                e.preventDefault()
                searchBar.open(showReplace = false)
              case _ =>
            }
          }
        }
        dialogElem.addEventListener("click", onDialogClick)
        this.dialogClickFn = Some(onDialogClick)
      }

      val resizeObserver = new ResizeObserver((_, _) =>
        if (this.editor != null && editorElement.clientWidth > 0 && editorElement.clientHeight > 0)
          this.editor.refresh()
      )
      resizeObserver.observe(editorElement)
      this.resizeObserverOpt = Some(resizeObserver)

      this.xformsUpdateReadonly(isMarkedReadonly)
    }

    override def destroy(): Unit = {
      this.dialogElemOpt.foreach { dialogElem =>
        this.dialogKeyDownFn.foreach(fn => dialogElem.removeEventListener("keydown", fn, useCapture = true))
        this.dialogClickFn.foreach(fn => dialogElem.removeEventListener("click", fn))
      }
      this.dialogElemOpt   = None
      this.dialogKeyDownFn = None
      this.dialogClickFn   = None

      this.containerFocusOutFn.foreach(fn => containerElem.removeEventListener("focusout", fn))
      this.containerFocusOutFn = None
      this.containerKeyDownFn.foreach(fn => containerElem.removeEventListener("keydown", fn))
      this.containerKeyDownFn = None

      this.searchBarOpt.foreach(_.destroy())
      this.searchBarOpt = None

      this.resizeObserverOpt.foreach(_.disconnect())
      this.resizeObserverOpt = None
      this.handlers.foreach { case (key, value) => this.editor.off(key, value) }
      this.handlers.clear()
      this.hasFocus                 = false
      this.userChangedSinceLastBlur = false
      this.lastExternalValue        = ""
      this.editor = null
      containerElem.querySelectorT(".xbl-fr-code-mirror-editor").replaceChildren()
    }

    override def xformsFocus(): Unit = this.editor.focus()

    private def isElementVisibleInDialog(el: html.Element, dialogElem: html.Element): Boolean =
      if (dialogElem.getBoundingClientRect().height > 0)
        el.offsetParent != null
      else
        ! el.hasAttribute("hidden") && ! el.hasClass("xforms-disabled")

    private def isActiveEditorInDialog(dialogElem: html.Element): Boolean =
      if (! dialogElem.hasAttribute("open")) {
        false
      } else if (! isElementVisibleInDialog(containerElem, dialogElem)) {
        false
      } else if (containerElem.contains(dom.document.activeElement)) {
        true
      } else {
        // Intercept dialog-wide shortcuts only if this is the sole visible fr:code-mirror in the dialog
        val visibleEditors = dialogElem.querySelectorAllT(".xbl-fr-code-mirror").filter(isElementVisibleInDialog(_, dialogElem))
        visibleEditors.size == 1 && (visibleEditors.head eq containerElem)
      }

    private def withInternalFocusMove(f: () => Unit): Unit = {
      this.isInternalFocusMove = true
      try f()
      finally this.isInternalFocusMove = false
    }

    private def codeMirrorFocus(): Unit = this.hasFocus = true

    private def userCmdCtrlEnter(): Unit =
      sendValueToXForms().foreach { _ =>
        AjaxClient.fireEvent(
          AjaxEvent(
            eventName = "DOMActivate",
            targetId  = this.containerElem.id
          )
        )
      }

    private def flushUserChangesIfNeeded(): Unit =
      if (this.userChangedSinceLastBlur) {
        sendValueToXForms()
        this.userChangedSinceLastBlur = false
      }

    // We update the value on blur, not on change, to be incremental, for performance on large forms.
    // Moving focus between CodeMirror and its own Find/Replace bar stays inside `containerElem` and must not flush.
    private def codeMirrorBlur(_cm: js.Dynamic, event: js.UndefOr[dom.FocusEvent]): Unit =
      if (! this.isInternalFocusMove) {
        val related     = event.toOption.flatMap(e => Option(e.relatedTarget)).collect { case n: dom.Node => n }
        val stillInside = related.exists(containerElem.contains)
        if (! stillInside) {
          this.hasFocus = false
          flushUserChangesIfNeeded()
        }
      }

    private def sendValueToXForms(): Future[Unit] = {
      containerElem.classList.add("xforms-visited")
      DocumentAPI.setValue(
        containerElem.id,
        this.xformsGetValue()
      ).toFuture
    }

    private def codeMirrorChange(codeMirror: js.Dynamic, event: js.Dynamic): Unit = {
      val eventOrigin = event.origin.asInstanceOf[js.UndefOr[String]]
      if (! eventOrigin.contains("setValue")) {
        this.userChangedSinceLastBlur = true
        this.searchBarOpt.foreach(_.onEditorChange())
      }
    }

    override def xformsUpdateReadonly(readonly: Boolean): Unit = {
      this.isReadOnlyState = readonly
      if (readonly) this.editor.setOption("readOnly", "true")
      else          this.editor.setOption("readOnly", false)
      this.searchBarOpt.foreach(_.updateReadOnly())
    }

    override def xformsUpdateValue(newValue: String): js.UndefOr[js.Promise[Unit] | JQueryPromise[js.Function1[js.Any, js.Any], js.Any]] = {
      if (! this.hasFocus) {
        val editor = this.editor
        if (newValue != editor.getValue()) {
          val promise = Promise[Unit]()

          js.timers.setTimeout(0) {
            if (this.editor != null) {
              editor.setValue(newValue)
              editor.refresh() // For the gutter with the line numbers not to show over the content
              this.lastExternalValue = editor.getValue()
              this.searchBarOpt.foreach(_.onExternalValueUpdate(newValue))
            }
            promise.success(())
          }

          js.defined(promise.future.toJSPromise)
            .asInstanceOf[js.UndefOr[js.Promise[Unit] | JQueryPromise[js.Function1[js.Any, js.Any], js.Any]]] // HACK: otherwise this doesn't compile with `-Xsource-features:v2.13.14`
        } else {
          this.lastExternalValue = editor.getValue()
          js.undefined
        }
      } else {
        js.undefined
      }
    }

    def isModifiedSinceExternalUpdate(): Boolean =
      this.editor != null && this.editor.getValue() != this.lastExternalValue

    override def xformsCommitCurrentValue(): Unit =
      if (! this.isReadOnlyState)
        flushUserChangesIfNeeded()

    override def xformsGetValue(): String = this.editor.getValue()
  }
}

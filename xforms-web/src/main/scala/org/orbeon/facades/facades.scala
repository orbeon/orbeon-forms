/**
  * Copyright (C) 2017 Orbeon, Inc.
  *
  * This program is free software you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.facades

import org.scalajs.dom
import org.scalajs.dom.html
import org.scalajs.dom.HTMLLinkElement

import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.annotation.{JSGlobal, JSGlobalScope}


@js.native
trait Mousetrap extends js.Object {
  def bind(command: String, callback: js.Function, mode: String = "keydown", action: js.UndefOr[String] = js.undefined): Unit = js.native
  def unbind(command: String, mode: String = "keydown"): Unit = js.native
}

@js.native
@JSGlobal("Mousetrap")
object Mousetrap extends Mousetrap {
  def apply(elem: html.Element): Mousetrap = js.native
}

@js.native
@JSGlobal("ClipboardJS")
class ClipboardJS(selector: String, config: ClipboardJSConfig) extends js.Object {
  def destroy(): Unit = js.native
  def on(event: String, handler: js.Function1[js.Dynamic, Unit]): ClipboardJS = js.native
}

trait ClipboardJSConfig extends js.Object {
  val target: js.UndefOr[js.Function1[html.Element, dom.Element]] = js.undefined
  val text: js.UndefOr[js.Function1[html.Element, String]] = js.undefined
  val container: js.UndefOr[js.Function1[html.Element, dom.Element]] = js.undefined
}

@js.native
@JSGlobal("bowser")
private object BowserJs extends js.Object {
  def parse(ua: String): BowserParsedResult = js.native
}

@js.native
private trait BowserBrowserDetails extends js.Object {
  val name   : js.UndefOr[String] = js.native
  val version: js.UndefOr[String] = js.native
}

@js.native
private trait BowserOSDetails extends js.Object {
  val name: js.UndefOr[String] = js.native
}

@js.native
private trait BowserPlatformDetails extends js.Object {
  val `type`: js.UndefOr[String] = js.native
}

@js.native
private trait BowserParsedResult extends js.Object {
  val browser : BowserBrowserDetails  = js.native
  val os      : BowserOSDetails       = js.native
  val platform: BowserPlatformDetails = js.native
}

object Bowser {
  private var cached: Option[(js.Any, String, BowserParsedResult)] = None

  private def parsed: Option[BowserParsedResult] =
    if (js.typeOf(js.Dynamic.global.bowser) != "undefined" &&
        js.typeOf(js.Dynamic.global.bowser.parse) == "function") {
      val bowserRef = js.Dynamic.global.bowser.asInstanceOf[js.Any]
      val ua        = dom.window.navigator.userAgent
      cached match {
        case Some((`bowserRef`, `ua`, result)) => Some(result)
        case _ =>
          val result = BowserJs.parse(ua)
          cached = Some((bowserRef, ua, result))
          Some(result)
      }
    } else {
      None
    }

  def msie             : Option[Boolean] = parsed.map(_.browser.name.contains("Internet Explorer"))
  def msedge           : Option[Boolean] = parsed.map(_.browser.name.contains("Microsoft Edge"))
  def ios              : Option[Boolean] = parsed.map(_.os.name.contains("iOS"))
  def mobile           : Option[Boolean] = parsed.map(_.platform.`type`.contains("mobile"))
  def name             : String          = parsed.flatMap(_.browser.name.toOption).getOrElse("")
  def version          : String          = parsed.flatMap(_.browser.version.toOption).getOrElse("")
  def majorMinorVersion: Option[Double]  = version.split("\\.").take(2).mkString(".").toDoubleOption
  def osname           : Option[String]  = parsed.flatMap(_.os.name.toOption)
}

object HTMLFacades {

  implicit class HTMLLinkElementOps(private val link: HTMLLinkElement) extends AnyVal {
    def onloadF: Future[Unit] = {
      val promise = Promise[Unit]()
      link.asInstanceOf[js.Dynamic].onload = () => promise.success(())
      promise.future
    }
  }
}

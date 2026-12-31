/**
 * Copyright (C) 2026 Orbeon, Inc.
 *
 * This program is free software; you can redistribute it and/or modify it under the terms of the
 * GNU Lesser General Public License as published by the Free Software Foundation; either version
 * 2.1 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 */
package org.orbeon.oxf.fr

import org.orbeon.connection.ConnectionContextProvider
import org.orbeon.oxf.logging.{LoggingContextConfig, LoggingContextSupport}

import java.net.URI
import java.util as ju


case class FormRunnerConnectionContext(appForm: AppForm)

/**
 * Propagates the calling Form Runner form's immutable `AppForm` across asynchronous internal HTTP
 * connections so internal services such as `DatabaseServiceRoute` can enforce per-form policies
 * using unspoofable server-side context.
 */
class FormRunnerConnectionContextProvider extends ConnectionContextProvider[FormRunnerConnectionContext] {

  def getContext(extension: ju.Map[String, Any]): FormRunnerConnectionContext =
    FormRunnerConnectionContextProvider.currentAppFormOpt
      .orElse(FormRunnerParamsOpt().map(_.appForm))
      .filter(_.isSpecificAppForm)
      .map(FormRunnerConnectionContext.apply)
      .orNull

  def pushContext(
    ctx      : FormRunnerConnectionContext,
    url      : URI,
    method   : String,
    headers  : ju.Map[String, Array[String]],
    extension: ju.Map[String, Any]
  ): Unit =
    FormRunnerConnectionContextProvider.pushAppForm(ctx.appForm)

  def popContext(ctx: FormRunnerConnectionContext): Unit =
    FormRunnerConnectionContextProvider.popAppForm()
}

object FormRunnerConnectionContextProvider {

  private val appFormStack = new ThreadLocal[List[AppForm]]

  def currentAppFormOpt: Option[AppForm] =
    Option(appFormStack.get()).flatMap(_.headOption)

  def withAppForm[T](appForm: AppForm)(body: => T): T = {
    pushAppForm(appForm)
    try {
      if (appForm.isSpecificAppForm && LoggingContextConfig.isContextEnabled(LoggingContextConfig.findPropertySet()))
        LoggingContextSupport.withOrbeonContext(List("app" -> appForm.app, "form" -> appForm.form))(body)
      else
        body
    } finally
      popAppForm()
  }

  private[fr] def pushAppForm(appForm: AppForm): Unit = {
    val tail = Option(appFormStack.get()).getOrElse(Nil)
    appFormStack.set(appForm :: tail)
  }

  private[fr] def popAppForm(): Unit =
    Option(appFormStack.get()) match {
      case Some(_ :: tail) if tail.nonEmpty =>
        appFormStack.set(tail)
      case _ =>
        appFormStack.remove()
    }
}

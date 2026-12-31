/**
 * Copyright (C) 2015 Orbeon, Inc.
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
package org.orbeon.oxf.servlet

import org.orbeon.oxf.externalcontext.CredentialsSupport
import org.orbeon.oxf.fr.{FormRunner, FormRunnerAuth}
import org.orbeon.oxf.http.Headers
import org.orbeon.oxf.logging.{LoggingContextConfig, LoggingContextSupport}
import org.orbeon.oxf.properties.{PropertyLoader, PropertySet}
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.PathUtils.splitQueryDecodeParams
import org.orbeon.oxf.util.StringUtils.*
import org.slf4j.LoggerFactory


// For backward compatibility
class FormRunnerAuthFilter extends JavaxFormRunnerAuthFilter

class JavaxFormRunnerAuthFilter   extends JavaxFilter  (new FormRunnerAuthFilterImpl)
class JakartaFormRunnerAuthFilter extends JakartaFilter(new FormRunnerAuthFilterImpl)

class FormRunnerAuthFilterImpl extends Filter {

  import FormRunnerAuthFilterImpl.*

  private case class FilterSettings(contentSecurityPolicy: Option[String])

  private var settingsOpt: Option[FilterSettings] = None

  override def init(filterConfig: FilterConfig): Unit = {
    logger.info("initializing")
    val settings = FilterSettings(Option(filterConfig.getInitParameter("content-security-policy")) flatMap (_.trimAllToOpt))
    logger.info(s"configuring: $settings")
    settingsOpt = Some(settings)
  }

  override def destroy(): Unit = {
    logger.info(s"destroying")
    settingsOpt = None
  }

  def doFilter(req: ServletRequest, res: ServletResponse, chain: FilterChain): Unit = {

    // Set `Content-Security-Policy` response header if configured
    settingsOpt flatMap (_.contentSecurityPolicy) foreach { value =>
      res.asInstanceOf[HttpServletResponse].setHeader("Content-Security-Policy", value)
    }

    implicit val propertySet: PropertySet = PropertyLoader.getPropertyStore(None).globalPropertySet

    val httpReq = req.asInstanceOf[HttpServletRequest]
    val httpRes = res.asInstanceOf[HttpServletResponse]

    val headerEntries =
      if (LoggingContextConfig.isHttpHeadersEnabled(propertySet))
        httpReq
          .headerNamesWithValues
          .map { case (name, values) =>
            s"orbeon-incoming-http-header-${name.toLowerCase}" -> values.head
          }
          .toList
      else
        Nil

    LoggingContextSupport.withMdc(headerEntries) {
      chain.doFilter(amendRequest(httpReq), amendResponse(httpReq, httpRes))
    }
  }
}

object FormRunnerAuthFilterImpl {

  private val logger = LoggerFactory.getLogger("org.orbeon.filter.form-runner-auth")

  val KeepFormSessionParam = FormRunner.KeepFormSessionParam

  def isService(servletRequest: HttpServletRequest): Boolean =
    servletRequest.getRequestPathInfo.startsWith("/fr/service/")

  private def isStatelessService(servletRequest: HttpServletRequest): Boolean =
    isService(servletRequest) && ! preserveSessionRequestedWithToken(servletRequest)

  private def hasValidToken(servletRequest: HttpServletRequest): Boolean = {
    val incomingToken = servletRequest.headerFirstValueOpt(Headers.OrbeonToken)
    val appToken      = Option(servletRequest.getServletContext)
      .flatMap(ctx => Option(ctx.getAttribute(Headers.OrbeonTokenLower)))
      .collect { case token: String => token }

    incomingToken.isDefined && incomingToken == appToken
  }

  def preserveSessionRequestedWithToken(servletRequest: HttpServletRequest): Boolean = {
    val path = servletRequest.getRequestPathInfo
    val url  = Option(servletRequest.getQueryString).fold(path)(qs => s"$path?$qs")

    splitQueryDecodeParams(url)._2.contains(KeepFormSessionParam -> "true") && hasValidToken(servletRequest)
  }

  def amendResponse(servletRequest: HttpServletRequest, servletResponse: HttpServletResponse): HttpServletResponse =
    if (isStatelessService(servletRequest))
      new StatelessHttpServletResponse(servletResponse)
    else
      servletResponse

  def amendRequest(servletRequest: HttpServletRequest)(implicit propertySet: PropertySet): HttpServletRequest = {

    logger.debug(s"incoming headers:\n${servletRequest.headersAsStringForDebug}")

    val isService           = this.isService(servletRequest)
    val isMcpStatefulUpdate = servletRequest.getRequestPathInfo == "/xforms-server" && hasValidToken(servletRequest)

    // The Form Runner service path is hardcoded but that's ok. When we are filtering a service, we don't retrieve the
    // credentials, which would be provided by the container or by incoming headers. Instead, credentials are provided
    // directly with `Orbeon-*` headers. See https://github.com/orbeon/orbeon-forms/issues/2275
    // For service calls, do not create or use a session (#6780), unless the session must be preserved.
    val requestWithAmendedHeaders =
      if (isService || isMcpStatefulUpdate) {
        // A. Service calls or stateful MCP update calls (which require a session)
        val getHttpHeaders = (name: String) => servletRequest.headerValuesList(name)
        val credentialsOpt = FormRunnerAuth.fromHeaderValues(
          credentialsOpt = servletRequest.headerFirstValueOpt(Headers.OrbeonCredentials),
          usernameOpt    = servletRequest.headerFirstValueOpt(Headers.OrbeonUsername),
          rolesList      = getHttpHeaders(Headers.OrbeonRoles),
          groupOpt       = servletRequest.headerFirstValueOpt(Headers.OrbeonGroup),
        )
        CredentialsSupport.storeCredentialsInRequest(
          servletRequest.setAttribute,
          servletRequest.removeAttribute,
          credentialsOpt
        )
        if (isStatelessService(servletRequest)) {
          new StatelessHttpServletRequest(servletRequest)
        } else {
          CredentialsSupport.storeCredentialsInSession(
            new ServletSessionImpl(servletRequest.getSession(true)),
            credentialsOpt
          )
          servletRequest
        }

      } else {
        val createSession = ! (servletRequest.isFont || servletRequest.isSourceMap || servletRequest.isOptions)
        if (! createSession) {
          // B. Fonts, source maps, or `OPTIONS` requests
          // 1. Do not create a session
          // 2. Don't amend headers
          servletRequest
        } else {
          val httpSession    = new ServletSessionImpl(servletRequest.getSession(true))
          val getHttpHeaders = (name: String) => servletRequest.headerValuesList(name)

          trait CustomHeaders extends RequestRemoveHeaders with RequestPrependHeaders  {
            override def headersToRemoveAsSet: Set[String] = FormRunnerAuth.AllAuthHeaderNames
            val headersToPrependAsMap = FormRunnerAuth.getCredentialsAsHeadersUseSession(
              userRoles    = servletRequest,
              getAttribute = servletRequest.getAttribute,
              session      = httpSession,
              getHeader    = getHttpHeaders
            ).toMap
          }

          new HttpServletRequestWrapper(servletRequest) with CustomHeaders
        }
      }

    logger.debug(s"amended headers:\n${requestWithAmendedHeaders.headersAsStringForDebug}")

    requestWithAmendedHeaders
  }
}

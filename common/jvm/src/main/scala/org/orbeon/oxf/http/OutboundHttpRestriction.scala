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
package org.orbeon.oxf.http

import org.orbeon.connection.ConnectionContextProvider
import org.orbeon.oxf.util.IpAddressClassifier

import java.net.{InetAddress, URI}
import java.util as ju


/**
 * Layer-agnostic outbound HTTP restriction hook enforced by `ApacheHttpClient` across initial
 * connections, HTTP 30x redirects, and DNS resolution (propagated across async connection threads
 * via `OutboundHttpRestrictionConnectionContextProvider`).
 */
object OutboundHttpRestriction {

  case class Policy(
    isUriAllowed   : URI => Boolean,
    allowPrivateIps: Boolean
  )

  sealed trait ContextFrame
  object ContextFrame {
    case object Unrestricted           extends ContextFrame
    case class  Restricted(p: Policy)  extends ContextFrame
  }

  private val frameStack = new ThreadLocal[List[ContextFrame]]

  def currentPolicyOpt: Option[Policy] =
    Option(frameStack.get()).flatMap(_.headOption).flatMap {
      case ContextFrame.Restricted(p) => Some(p)
      case ContextFrame.Unrestricted  => None
    }

  private[http] def currentFrameOpt: Option[ContextFrame] =
    Option(frameStack.get()).flatMap(_.headOption)

  def withPolicy[T](policy: Policy)(body: => T): T =
    withFrame(ContextFrame.Restricted(policy))(body)

  def withPolicyOpt[T](policyOpt: Option[Policy])(body: => T): T =
    policyOpt match {
      case Some(policy) => withPolicy(policy)(body)
      case None         => body
    }

  def withoutRestriction[T](body: => T): T =
    withFrame(ContextFrame.Unrestricted)(body)

  def verifyUriAllowed(uri: URI): Unit =
    currentPolicyOpt.foreach { policy =>
      if (! policy.isUriAllowed(uri))
        throw new OutboundHttpBlockedException(
          Some(uri),
          s"Outbound HTTP request to `$uri` is not allowed by HTTP services policy"
        )
      if (! policy.allowPrivateIps) {
        val host = Option(uri.getHost).getOrElse("")
        if (IpAddressClassifier.isKnownNonPublicHost(host))
          throw new OutboundHttpBlockedException(
            Some(uri),
            s"Outbound HTTP request to non-public host `$host` is not allowed"
          )
      }
    }

  def verifyResolvedAddressesAllowed(host: String, addresses: Array[InetAddress]): Unit =
    currentPolicyOpt.foreach { policy =>
      if (! policy.allowPrivateIps) {
        if (IpAddressClassifier.isKnownNonPublicHost(host))
          throw new OutboundHttpBlockedException(
            None,
            s"Outbound HTTP request to non-public host `$host` is not allowed"
          )
        if ((addresses eq null) || addresses.isEmpty || addresses.exists(a => IpAddressClassifier.isNonPublicIpBytes(a.getAddress)))
          throw new OutboundHttpBlockedException(
            None,
            s"Outbound HTTP request to `$host` resolved to a disallowed non-public IP address"
          )
      }
    }

  private[http] def withFrame[T](frame: ContextFrame)(body: => T): T = {
    pushFrame(frame)
    try
      body
    finally
      popFrame()
  }

  private[http] def pushFrame(frame: ContextFrame): Unit = {
    val tail = Option(frameStack.get()).getOrElse(Nil)
    frameStack.set(frame :: tail)
  }

  private[http] def popFrame(): Unit =
    Option(frameStack.get()) match {
      case Some(_ :: tail) if tail.nonEmpty =>
        frameStack.set(tail)
      case _ =>
        frameStack.remove()
    }
}

class OutboundHttpRestrictionConnectionContextProvider
  extends ConnectionContextProvider[OutboundHttpRestriction.ContextFrame] {

  def getContext(extension: ju.Map[String, Any]): OutboundHttpRestriction.ContextFrame =
    OutboundHttpRestriction.currentFrameOpt.orNull

  def pushContext(
    ctx      : OutboundHttpRestriction.ContextFrame,
    url      : URI,
    method   : String,
    headers  : ju.Map[String, Array[String]],
    extension: ju.Map[String, Any]
  ): Unit =
    OutboundHttpRestriction.pushFrame(ctx)

  def popContext(ctx: OutboundHttpRestriction.ContextFrame): Unit =
    OutboundHttpRestriction.popFrame()
}

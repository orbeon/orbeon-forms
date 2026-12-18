/**
  * Copyright (C) 2026 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.fr

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.io.IOUtils.useAndClose

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.{ConcurrentLinkedQueue, Executors}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


case class CapturedHttpRequest(
  method     : String,
  path       : String,
  rawQueryOpt: Option[String],
  headers    : Map[String, List[String]],
  body       : Array[Byte]
) {
  def headerValueOpt(name: String): Option[String] =
    headers.collectFirst {
      case (k, v :: _) if k.equalsIgnoreCase(name) => v
    }

  def contentTypeLower: String =
    headerValueOpt("Content-Type").getOrElse("").toLowerCase

  def bodyUtf8: String =
    new String(body, StandardCharsets.UTF_8)
}

/**
  * Lightweight in-process HTTP receiver bound on `0.0.0.0:<port>` so a Dockerized Orbeon Forms Tomcat container
  * can POST binary (`application/pdf`, `image/tiff`) or XML payloads via `http://host.docker.internal:<port>/...`
  * without relying on external internet endpoints.
  */
class HttpCaptureServer private (
  server  : HttpServer,
  received: ConcurrentLinkedQueue[CapturedHttpRequest]
) {

  def port: Int =
    server.getAddress.getPort

  def clear(): Unit =
    received.clear()

  def capturedRequests: List[CapturedHttpRequest] =
    received.iterator().asScala.toList

  def awaitRequests(
    minCount: Int            = 1,
    timeout : FiniteDuration = 20.seconds
  ): List[CapturedHttpRequest] =
    eventually(150.millis, timeout) {
      val current = capturedRequests
      assert(
        current.size >= minCount,
        s"Expected at least $minCount captured HTTP request(s), got ${current.size}"
      )
      current
    }

  def stop(): Unit =
    server.stop(0)
}

object HttpCaptureServer {

  def withServer[T](
    port              : Int    = 0,
    responseStatusCode: Int    = 200,
    responseBodyUtf8  : String = "CAPTURE_OK"
  )(
    body: HttpCaptureServer => T
  ): T = {
    val queue    = new ConcurrentLinkedQueue[CapturedHttpRequest]()
    val server   = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0)
    val executor = Executors.newCachedThreadPool()
    server.setExecutor(executor)

    server.createContext(
      "/",
      (exchange: HttpExchange) => {
        val reqBytes = useAndClose(exchange.getRequestBody)(_.readAllBytes())
        val hdrs     =
          exchange.getRequestHeaders.entrySet().asScala.map { entry =>
            entry.getKey -> entry.getValue.asScala.toList
          }.toMap
        val uri      = exchange.getRequestURI
        queue.add(
          CapturedHttpRequest(
            method      = exchange.getRequestMethod,
            path        = Option(uri.getPath).getOrElse("/"),
            rawQueryOpt = Option(uri.getRawQuery),
            headers     = hdrs,
            body        = reqBytes
          )
        )

        val respBytes = responseBodyUtf8.getBytes(StandardCharsets.UTF_8)
        exchange.getResponseHeaders.set("Content-Type", "text/plain; charset=utf-8")
        exchange.sendResponseHeaders(responseStatusCode, respBytes.length.toLong)
        useAndClose(exchange.getResponseBody)(_.write(respBytes))
      }
    )

    server.start()
    val wrapper = new HttpCaptureServer(server, queue)
    try {
      body(wrapper)
    } finally {
      try wrapper.stop()
      finally executor.shutdownNow()
    }
  }
}

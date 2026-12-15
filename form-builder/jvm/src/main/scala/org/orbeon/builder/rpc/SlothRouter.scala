package org.orbeon.builder.rpc

import sloth.*

import scala.concurrent.Future
import chameleon.ext.circe.*
import io.circe.generic.auto.*
import cats.implicits.*
import io.circe.Json
import org.orbeon.fr.rpc.SlothRouterBase
import org.orbeon.oxf.util.CoreCrossPlatformSupport.executionContext


object SlothRouter extends SlothRouterBase {
  // Routes Form Builder MCP and client RPC calls (including cell alignment and form title updates)
  override val ResponseEventName: String = "fb-rpc-response"
  override protected val router: RouterCo[Json, Future] =
    Router[Json, Future]
      .route[FormBuilderRpcApi](FormBuilderRpcApiImpl)
}


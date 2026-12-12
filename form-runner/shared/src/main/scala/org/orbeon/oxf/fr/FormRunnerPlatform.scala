package org.orbeon.oxf.fr

import org.log4s
import org.orbeon.oxf.fr.permission.Operations
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.xforms.function.XFormsFunction


trait FormRunnerPlatform {
  def configCheck(): Set[(String, log4s.LogLevel)]
  protected def decryptPrivateModeOperations(encryptedPrivateModeMetadataOpt: Option[String]): Option[Operations]
  protected def isKeepFormSessionAuthorized(xfc: XFormsFunction.Context): Boolean
  def refreshFormContentHashIfPresent(doc: DocumentNodeInfoType): Unit = ()
}

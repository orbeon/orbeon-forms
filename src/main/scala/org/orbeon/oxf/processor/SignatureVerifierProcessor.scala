/**
 * Copyright (C) 2010 Orbeon, Inc.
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
package org.orbeon.oxf.processor

import org.orbeon.dom.{Document, Element}
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.common.OXFException
import org.orbeon.oxf.pipeline.api.PipelineContext
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{Base64, SecureUtils}
import org.orbeon.oxf.xml.XMLReceiver
import org.orbeon.oxf.xml.dom.{IOSupport, LocationSAXWriter}

import java.security.spec.X509EncodedKeySpec
import java.security.{KeyFactory, NoSuchAlgorithmException, NoSuchProviderException, Signature, SignatureException}
import scala.annotation.tailrec
import scala.util.chaining.*


object SignatureVerifierProcessor {

  val SIGNATURE_DATA_URI       = "http://www/orbeon.com/oxf/signature"
  val SIGNATURE_PUBLIC_KEY_URI = "http://www/orbeon.com/oxf/signature/public-key"
  val INPUT_PUBLIC_KEY         = "public-key"

  sealed abstract class SignatureAlgorithm(
    val keyAlgorithm       : String,
    val signatureAlgorithm : String,
    val defaultKeySize     : Int,
    val preference         : Int
  )

  object SignatureAlgorithm {
    case object Dsa extends SignatureAlgorithm("DSA", "SHA1withDSA",   1024, preference = 1)
    case object Rsa extends SignatureAlgorithm("RSA", "SHA256withRSA", 3072, preference = 2)

    val Default: SignatureAlgorithm = Dsa

    def fromOptStringOpt(algOpt: Option[String]): Option[SignatureAlgorithm] =
      algOpt.flatMap(_.trimAllToOpt) match {
        case None | Some("DSA") | Some("SHA1withDSA")   => Some(Dsa)
        case Some("RSA")        | Some("SHA256withRSA") => Some(Rsa)
        case Some(_)                                    => None
      }

    def fromOptString(algOpt: Option[String]): SignatureAlgorithm =
      fromOptStringOpt(algOpt).getOrElse(
        throw new OXFException(s"Unsupported signature algorithm: `${algOpt.flatMap(_.trimAllToOpt).getOrElse("")}`")
      )
  }

  private def isAlgorithmUnavailable(t: Throwable): Boolean =
    t match {
      case _: NoSuchAlgorithmException | _: NoSuchProviderException =>
        true
      case _ if t.getClass.getName == "org.bouncycastle.crypto.fips.FipsUnapprovedOperationError" =>
        true
      case _ =>
        Option(t.getCause).exists(c => (c ne t) && isAlgorithmUnavailable(c))
    }

  private def verifyCandidate(
    sigAlgorithm : SignatureAlgorithm,
    sigElem      : Element,
    pubElem      : Element,
    dataBytes    : Array[Byte]
  ): Either[Throwable, Unit] = {
    val pubKeySpec = new X509EncodedKeySpec(Base64.decode(pubElem.getStringValue.trimAllToEmpty))

    val signatureOrUnavailable: Either[Throwable, Signature] =
      try {
        val keyFactory =
          SecureUtils.preferredProviderOpt("KeyFactory", sigAlgorithm.keyAlgorithm) match {
            case Some(provider) => KeyFactory.getInstance(sigAlgorithm.keyAlgorithm, provider)
            case None           => KeyFactory.getInstance(sigAlgorithm.keyAlgorithm)
          }
        val pubKey = keyFactory.generatePublic(pubKeySpec)

        Right(
          (SecureUtils.preferredProviderOpt("Signature", sigAlgorithm.signatureAlgorithm) match {
            case Some(provider) => Signature.getInstance(sigAlgorithm.signatureAlgorithm, provider)
            case None           => Signature.getInstance(sigAlgorithm.signatureAlgorithm)
          }).tap(_.initVerify(pubKey))
        )
      } catch {
        case t: Throwable if isAlgorithmUnavailable(t) =>
          Left(t)
      }

    signatureOrUnavailable.flatMap { signature =>
      val signatureString = sigElem.getStringValue.trimAllToEmpty

      // Verify signature and throw in case of failure
      try {
        signature.update(dataBytes)
        if (! signature.verify(Base64.decode(signatureString)))
          throw new OXFException("Signature verification failed")
        Right(())
      } catch {
        case t: Throwable if isAlgorithmUnavailable(t) =>
          Left(t)
        case e: SignatureException =>
          throw e
        case _: Exception =>
          // A number of things can fail above, including Base64 decoding
          // NOTE: We don't pass the cause so that we can match on SignatureException as root Exception
          throw new SignatureException("Signature verification failed")
      }
    }
  }
}

class SignatureVerifierProcessor extends ProcessorImpl {

  import SignatureVerifierProcessor.*

  addInputInfo(new ProcessorInputOutputInfo(ProcessorImpl.INPUT_DATA, SIGNATURE_DATA_URI))
  addInputInfo(new ProcessorInputOutputInfo(INPUT_PUBLIC_KEY, SIGNATURE_PUBLIC_KEY_URI))
  addOutputInfo(new ProcessorInputOutputInfo(ProcessorImpl.OUTPUT_DATA))

  override def createOutput(name: String): ProcessorOutput =
    addOutput(
      name,
      new ProcessorOutputImpl(this, name) {
        override def readImpl(context: PipelineContext, xmlReceiver: XMLReceiver): Unit = {

          val dataDoc  = readInputAsOrbeonDom(context, ProcessorImpl.INPUT_DATA)
          val sigElems = dataDoc.getRootElement.elements("signature")

          val recognizedSigs =
            sigElems.flatMap { sigElem =>
              SignatureAlgorithm.fromOptStringOpt(sigElem.attributeValueOpt("algorithm")).map(_ -> sigElem)
            }

          if (recognizedSigs.isEmpty) {
            val algNames =
              sigElems
                .map(_.attributeValueOpt("algorithm").flatMap(_.trimAllToOpt).getOrElse(SignatureAlgorithm.Default.signatureAlgorithm))
                .distinct
                .mkString(", ")
            throw new OXFException(s"Unsupported signature algorithm: `$algNames`")
          }

          val pubElemsByAlg = {
            val pubDoc  = readCacheInputAsOrbeonDom(context, INPUT_PUBLIC_KEY)
            val pubRoot = pubDoc.getRootElement
            val pubElems =
              if (pubRoot.getName == "public-keys") pubRoot.elements("public-key") else List(pubRoot)
            pubElems
              .flatMap(e => SignatureAlgorithm.fromOptStringOpt(e.attributeValueOpt("algorithm")).map(_ -> e))
              .groupBy(_._1)
              .view
              .mapValues(_.head._2)
              .toMap
          }

          val sortedCandidates =
            recognizedSigs
              .flatMap { case (sigAlgorithm, sigElem) =>
                pubElemsByAlg.get(sigAlgorithm).map((sigAlgorithm, sigElem, _))
              }
              .sortBy { case (sigAlgorithm, _, _) => -sigAlgorithm.preference }
              .toList

          if (sortedCandidates.isEmpty) {
            val algNames = recognizedSigs.map(_._1.signatureAlgorithm).distinct.mkString(", ")
            throw new OXFException(s"No public key found for signature algorithm: `$algNames`")
          }

          val signedDataDoc =
            Document()
              .tap(_.add(dataDoc.getRootElement.elements("data").head.elements.head.detach()))

          val dataBytes = IOSupport.domToStringJava(signedDataDoc).getBytes(CharsetNames.Utf8)

          @tailrec
          def verifyNext(
            remaining : List[(SignatureAlgorithm, Element, Element)],
            lastError : Option[Throwable]
          ): Unit =
            remaining match {
              case Nil =>
                lastError match {
                  case Some(err) =>
                    throw new OXFException("No signature could be verified with available cryptographic providers", err)
                  case None =>
                    throw new OXFException("No supported signature found")
                }
              case (sigAlgorithm, sigElem, pubElem) :: tail =>
                verifyCandidate(sigAlgorithm, sigElem, pubElem, dataBytes) match {
                  case Right(()) => ()
                  case Left(err) => verifyNext(tail, Some(err))
                }
            }

          verifyNext(sortedCandidates, None)

          // Signature verification passed
          (new LocationSAXWriter)
            .tap(_.setContentHandler(xmlReceiver))
            .tap(_.write(signedDataDoc))
        }
      }
    )
}

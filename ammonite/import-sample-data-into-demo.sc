// On demo: `amm ammonite/import-sample-data-into-demo.sc https://demo.orbeon.com/demo username password`
// Locally: `amm ammonite/import-sample-data-into-demo.sc http://localhost:8080/orbeon`
import mainargs.main

import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.{Arrays, Base64}
import javax.xml.crypto.OctetStreamData
import javax.xml.crypto.dsig.{CanonicalizationMethod, XMLSignatureFactory}
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec

@main
def main(
  base        : String,
  usernameOpt : Option[String],
  passwordOpt : Option[String]
): Unit = {

  val root                = os.pwd / os.RelPath("data/orbeon/fr")
  val crudEndPoint        = s"$base/fr/service/persistence/crud/"
  val xmlSignatureFactory = XMLSignatureFactory.getInstance("DOM")

  // Use `HttpClient` directly with HTTP/1.1 and `BodyPublishers.ofFile` instead of `requests.put`:
  // when a data attachment already exists, `PersistenceProxy` returns `204 No Content` without reading the
  // request body, which causes `requests.put`'s `PipedInputStream`/`PipedOutputStream` over HTTP/2 to deadlock
  // once the ~64 KB HTTP/2 flow-control window fills up.
  val httpClient =
    HttpClient.newBuilder()
      .version(HttpClient.Version.HTTP_1_1)
      .connectTimeout(Duration.ofSeconds(10))
      .build()

  def canonicalizeXml(bytes: Array[Byte]): Array[Byte] =
    xmlSignatureFactory
      .newCanonicalizationMethod(CanonicalizationMethod.INCLUSIVE_WITH_COMMENTS, null.asInstanceOf[C14NMethodParameterSpec])
      .transform(new OctetStreamData(new ByteArrayInputStream(bytes)), null)
      .asInstanceOf[OctetStreamData]
      .getOctetStream
      .readAllBytes()

  def sameContent(isXml: Boolean, diskBytes: Array[Byte], serverBytes: Array[Byte]): Boolean =
    if (isXml)
      Arrays.equals(canonicalizeXml(diskBytes), canonicalizeXml(serverBytes))
    else
      Arrays.equals(diskBytes, serverBytes)

  def sendRequest[T](
    method       : String,
    uri          : URI,
    headers      : Map[String, String],
    bodyPublisher: HttpRequest.BodyPublisher,
    bodyHandler  : HttpResponse.BodyHandler[T]
  ): HttpResponse[T] = {
    val builder =
      HttpRequest.newBuilder()
        .uri(uri)
        .timeout(Duration.ofSeconds(30))
        .method(method, bodyPublisher)
    headers.foreach { case (k, v) => builder.header(k, v) }
    httpClient.send(builder.build(), bodyHandler)
  }

  val authHeaderOpt =
    for {
      username <- usernameOpt
      password <- passwordOpt
    } yield {
      val credentials = s"$username:$password"
      val encoded     = Base64.getEncoder.encodeToString(credentials.getBytes(StandardCharsets.UTF_8))
      "Authorization" -> s"Basic $encoded"
    }

  os.walk(root)
    .filter(os.isFile)
    .filterNot(_.ext == "DS_Store")
    .filterNot(_.baseName.contains("copy"))
    .filterNot(_.ext.endsWith("~"))
    // Ensure `form/` is imported before `data/`, and `form.xhtml`/`data.xml` before attachments
    .sortBy { p =>
      val rel = p.relativeTo(root)
      (rel.segments.contains("data"), (p / os.up).toString, p.last != "form.xhtml" && p.last != "data.xml", p.last)
    }
    .foreach { p =>

      val rel                = p.relativeTo(root)
      val uri                = URI.create(crudEndPoint + rel)
      val isData             = rel.segments.contains("data")
      val isAttachment       = p.last != "form.xhtml" && p.last != "data.xml"
      val isXml              = p.ext == "xml" || p.ext == "xhtml"
      val defaultFormVersion = 1

      val getHeaders =
        authHeaderOpt.toMap ++
          (if (isData) Map.empty else Map("Orbeon-Form-Definition-Version" -> defaultFormVersion.toString))

      val getResponse =
        sendRequest(
          method        = "GET",
          uri           = uri,
          headers       = getHeaders,
          bodyPublisher = HttpRequest.BodyPublishers.noBody(),
          bodyHandler   = HttpResponse.BodyHandlers.ofByteArray()
        )

      val isUnchanged =
        getResponse.statusCode() == 200 && sameContent(isXml, os.read.bytes(p), getResponse.body())

      if (isUnchanged) {
        println(s"skipping unchanged file: $rel")
      } else {
        val effectiveFormVersion =
          if (isData && getResponse.statusCode() == 200)
            getResponse.headers().firstValue("Orbeon-Form-Definition-Version").orElse(defaultFormVersion.toString)
          else
            defaultFormVersion.toString

        val writeHeaders =
          Map("Orbeon-Form-Definition-Version" -> effectiveFormVersion) ++ authHeaderOpt

        if (isAttachment && getResponse.statusCode() == 200) {
          println(s"deleting attachment: $rel")

          val deleteResponse =
            sendRequest(
              method        = "DELETE",
              uri           = uri,
              headers       = writeHeaders,
              bodyPublisher = HttpRequest.BodyPublishers.noBody(),
              bodyHandler   = HttpResponse.BodyHandlers.discarding()
            )
          println(s"${deleteResponse.statusCode()}")
        }

        println(s"processing file: $rel")

        val mediatype = p.ext match {
          case "jpg"           => "image/jpeg"
          case "xml" | "xhtml" => "application/xml"
          case _               => "application/octet-stream"
        }

        val putResponse =
          sendRequest(
            method        = "PUT",
            uri           = uri,
            headers       = writeHeaders + ("Content-Type" -> mediatype),
            bodyPublisher = HttpRequest.BodyPublishers.ofFile(p.toNIO),
            bodyHandler   = HttpResponse.BodyHandlers.discarding()
          )
        println(s"${putResponse.statusCode()}")
      }
    }
}
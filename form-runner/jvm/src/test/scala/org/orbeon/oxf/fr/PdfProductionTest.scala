package org.orbeon.oxf.fr

import cats.syntax.option.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.text.PDFTextStripper
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.http.StatusCode
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xml.XMLConstants
import org.scalatest.funspec.AnyFunSpecLike

import java.io.File
import java.nio.file.Files
import scala.jdk.CollectionConverters.IterableHasAsScala
import scala.sys.process.*
import scala.util.chaining.*


class PdfProductionTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  // Data for the `tests/pdf-production` form: a Feedback form with a WebP photo attachment
  private val PdfProductionDocumentId = "9eff349bfd95aab8d4d5e048bd25a815"

  // Data for the `tests/pdf-a-attachment` form: a single attachment control, whose value is shown with a mediatype icon
  private val PdfAAttachmentDocumentId = "5f1c7998b2d34e6f8a90c1d2e3f40718"

  // Data for the `issue/8054` form: image attachments with a CMYK JPEG and TIFF, a PNG and TIFF with an ICC v4 profile,
  // a 16-bit PNG and TIFF, and a 16-bit PNG with transparency
  private val Issue8054DocumentId = "8054a1b2c3d4e5f60718293a4b5c6d7e"

  // Data for the `tests/pdf-required-star` form: a required text field, single checkbox and toggle switch
  private val PdfRequiredStarDocumentId = "a1b2c3d4e5f60718293a4b5c6d7e8f90"

  // Data for the `issue/8055` form: a text field, whose label and value contain a U+FEFF character, and an explanation
  // which contains one too
  private val Issue8055DocumentId = "8055a1b2c3d4e5f60718293a4b5c6d7e"

  // Data for the `tests/pdf-a-alert` form: three text fields, with an error, a warning and an info alert
  private val PdfAAlertDocumentId = "a1e70f06a7b8c9d0e1f2a3b4c5d6e7f8"

  private val ShowRequiredProperty =
    PropertyParams(Map.empty, "oxf.fr.detail.static-readonly-required.*.*", XMLConstants.XS_BOOLEAN_QNAME, "true")

  private val ShowAlertProperty =
    PropertyParams(Map.empty, "oxf.fr.detail.static-readonly-alert.*.*", XMLConstants.XS_BOOLEAN_QNAME, "true")

  private def isRequiredStar(c: Char): Boolean =
    c == '\uF005' || c == '\u2B50'

  private def requiredStars(pdf: Array[Byte]): String =
    useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdf))) { pdd =>
      (new PDFTextStripper).getText(pdd).filter(isRequiredStar)
    }

  // Horizontal space, in points, between each required star and the closest glyph to its right on the same line, the
  // first one of the label. Don't rely on the order of the glyphs in the PDF.
  private def requiredStarGaps(pdf: Array[Byte]): List[Float] = {
    val all = pdfTextPositions(pdf)
    all.filter(_.getUnicode.exists(isRequiredStar)).flatMap { star =>
      val starEnd = star.getXDirAdj + star.getWidthDirAdj
      // Start from the middle of the star, so that a label which overlaps the star still counts, with a negative gap
      all
        .filter(p => (p ne star) && ! p.getUnicode.isBlank && math.abs(p.getYDirAdj - star.getYDirAdj) < 3f && p.getXDirAdj >= star.getXDirAdj + star.getWidthDirAdj / 2)
        .map(_.getXDirAdj - starEnd)
        .minOption
    }
  }

  describe("Form Runner PDF production") {

    it("automatic PDF must contain metadata and data text") {

      val ExpectedMetadataMatches = List(
        "Orbeon Demo: Feedback Form",
        "First Name",
        "Last Name",
        "Email",
        "Phone Number",
        "Order Number",
        "Topic",
        "Questions and Comments",
        "Orbeon Demo: Feedback Form 1 / 1"
      )

      val ExpectedDataMatches = List(
        "Homer",
        "Simpson",
        "chunkylover53@aol.com",
        "(939) 555-0113",
        "O888",
        "Returns",
        "D'oh!",
        "Photo",
      )

      val (_, content, _) =
        runFormRunnerReturnContent("tests", "pdf-production", "pdf", documentId = PdfProductionDocumentId.some)

      withTestExternalContext { _ =>

        val extractedText =
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(content.stream))) { pdd =>
            (new PDFTextStripper)
              .tap(_.setSortByPosition(true))
              .pipe(_.getText(pdd))
          }

        ExpectedMetadataMatches.iterator ++ ExpectedDataMatches.iterator foreach { word =>
          assert(extractedText.contains(word))
        }
      }
    }

    it("#7394: automatic PDF must not contain an interactive form") {

      val (_, content, _) =
        runFormRunnerReturnContent("tests", "pdf-production", "pdf", documentId = PdfProductionDocumentId.some)

      useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(content.stream))) { pdd =>
        assert(pdd.getDocumentCatalog.getAcroForm(null) eq null)
        assert(! pdd.getPages.asScala.exists(_.getAnnotations.asScala.exists(_.getSubtype == "Widget")))
      }
    }

    it("PDF must contain WebP image attachment") {
      val (_, content, _) =
        runFormRunnerReturnContent("tests", "pdf-production", "pdf", documentId = PdfProductionDocumentId.some)
      withTestExternalContext { _ =>
        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(content.stream))) { pdd =>
          // The test that follows assumes there is only one page
          assert(pdd.getPages.getCount == 1)
          // Look for 2 images: the logo and our WebP image
          val imageCount = pdd.getPage(0).getResources.getXObjectNames.asScala.size
          assert(imageCount == 2)
        }
      }
    }

    it("stateless PDF export service must contain WebP image attachment without a session") {
      assume(Version.isPE)

      val (_, content, response) =
        runFormRunnerReturnContent(
          app        = "tests",
          form       = "pdf-production",
          mode       = "export",
          documentId = PdfProductionDocumentId.some,
          query      = List("export-format" -> "pdf"),
          background = true
        )
      assert(response.statusCode == StatusCode.Ok)
      withTestExternalContext { _ =>
        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(content.stream))) { pdd =>
          assert(pdd.getPages.getCount == 1)
          // Look for 2 images: the logo and our WebP image
          val imageCount = pdd.getPage(0).getResources.getXObjectNames.asScala.size
          assert(imageCount == 2)
        }
      }
    }

    it("#8289: automatic PDF must include value of formatted text area with character counter") {
      val (_, content, _) =
        runFormRunnerReturnContent("issue", "8289", "pdf")

      withTestExternalContext { _ =>
        val extractedText =
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(content.stream))) { pdd =>
            (new PDFTextStripper)
              .tap(_.setSortByPosition(true))
              .pipe(_.getText(pdd))
          }

        assert(extractedText.contains("Formatted Text With Counter"))
        assert(extractedText.contains("Formatted with counter value"))
      }
    }

    it("PDF template for PTA form must contain data text") {
      assume(Version.isPE)

      val ExpectedMatches = List(
        "Name of PTA Unit: Springfield PTA",
        "Address of Unit: 742 Evergreen Terrace",
        "Unit Number: 12345",
        "Submitted by: Homer Simpson",
        "Phone: (939) 555-0113",
        "Position: Parent",
        "Date submitted: 1/1/2023",
        "Email: chunkylover53@aol.com",
        "Check #: 1",
        "Per Capita Dues for: 12 Members",
        "$ 57.00",
        "$ 125.00",
        "$ 1.00",
        "$ 183.00",
      )

      val (_, content, _) =
        runFormRunnerReturnContent("orbeon", "pta-remittance", "pdf", documentId = "aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5".some)

      withTestExternalContext { _ =>

        val extractedText =
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(content.stream))) { pdd =>
            (new PDFTextStripper)
              .tap(_.setSortByPosition(true))
              .pipe(_.getText(pdd))
          }

        ExpectedMatches.iterator foreach { word =>
          assert(extractedText.contains(word))
        }
      }
    }

    it("PDF template output for most form controls must contain data text") {
      assume(Version.isPE)

      val ExpectedMatches = List(
        // Text Field
        "a23599e2da5cd2afca30670a801e465c7993f0ae",
        // Text Field with Character Counter
        "1a7f1efa91c4835191b6551376c2ceef93f1b36e",
        // Text Field with Clipboard Copy
        "85c20808a5e73558375b86e2ea4ce4e1b3e4c642",
        // Plain Text Area
        "Lorem ipsum dolor sit amet, consectetur",
        "adipiscing elit. Nam condimentum quam ut orci",
        "efficitur, sit amet elementum nunc lobortis.",
        "Sed consequat viverra varius. In at turpis",
        "rutrum, ultricies lorem sed, scelerisque justo.",
        // Plain Text Area with Character Counter
        "Nulla pretium, justo at gravida suscipit, mi felis",
        "malesuada ligula, nec placerat libero felis a",
        "nibh. Pellentesque fermentum rutrum aliquam.",
        "Ut eleifend velit id tellus tempor mollis.",
        // Plain Text Area with Resizing
        "Pellentesque orci ex, venenatis id nunc non,",
        "commodo imperdiet magna. Sed faucibus",
        "enim in nunc laoreet, vitae aliquam neque",
        "mattis. Duis a nibh et magna auctor maximus",
        "aliquam nec enim. Nunc convallis laoreet",
        // Plain Text Area with Clipboard Copy
        "Sed consectetur ante ut mauris dictum,",
        "tincidunt tincidunt sapien feugiat. Maecenas",
        "fermentum sagittis nisl et fringilla. Sed at",
        "cursus turpis. Aliquam erat volutpat. Aliquam",
        "erat volutpat. Pellentesque tristique euismod",
        "sem sed commodo.",
//        "Music is an art form whose medium is sound.",
//        "Common elements of music are pitch (which",
//        "Greek µ (mousike)",
//        "From Wikipedia",
        // TODO: Formatted Text Area
        // TODO: Explanatory Text
        // Calculated value
        "686614dd52e678010d2ad24a5ff04e0160b1fb02",
        // Calculated value with Clipboard Copy
        "3dbf71213d81e2e21a15fbdb2426abd650ffb5d5",
        // Number
        "299,792,458 m/s",
        // Currency
        "$ 10.99",
        // Email address
        "info@orbeon.com",
        // US Phone Number
        "(555) 555-5555",
        // US State
        "CA - California",
        // US SSN
        "•••-••-1120",
        // US EIN
        "00-1234567",
        // LEI
        "F50EOCWSQFAUVO9Q8Z97",
        // ISIN
        "US0378331005",
        // Date
        "4/11/2025",
        // Time
        "6:29:45 pm",
        // TODO: Date and Time
        // TODO: Dropdown Date
        // TODO: Fields Date
        // TODO: Dropdown
        // TODO: Dropdown with "Other"
        // TODO: Dropdown with Search
        // US State
        "Antarctica",
        // TODO: Dynamic Dropdown with Search
        // TODO: Radio Buttons
        // TODO: Radio Buttons with "Other"
        // TODO: Checkboxes
        // TODO: Scrollable Checkboxes
        // TODO: Single Checkbox
        // TODO: Yes/No Answer
        // TODO: Image Attachment
        // TODO: Handwritten Signature
      )

      val (_, content, _) =
        runFormRunnerReturnContent("issue", "5670-1", "pdf", documentId = "4d07137a0f4f0f5c70ce68053fe8b8e93e78c7fe".some)

      withTestExternalContext { _ =>

        val extractedText =
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(content.stream))) { pdd =>
            (new PDFTextStripper)
              .tap(_.setSortByPosition(true))
              .pipe(_.getText(pdd))
          }

        ExpectedMatches.iterator foreach { word =>
          assert(extractedText.contains(word))
        }
      }
    }

    it("#7214: automatic PDF must contain correct Unicode diacritics") {

      // Form data:         U+0054 U+0068 U+006F U+006D U+0061 U+0073 U+030C U+0063 U+0068 U+000A ("Thomašch")
      // Normalized output: U+0054 U+0068 U+006F U+006D U+0061 U+0161        U+0063 U+0068 U+000A ("Thomašch")

      // Using code points below to make sure the string is not modified by tools (editors, etc.)
      val ExpectedDataMatches = List(
        String.valueOf(
          Array("0054", "0068", "006F", "006D", "0061", "0161", "0063", "0068", "000A")
            .map(Integer.parseInt(_, 16))
            .flatMap(Character.toChars)
        ),
      )

      val (_, content, _) =
        runFormRunnerReturnContent("issue", "7214", "pdf", documentId = "6c989a0cb3e3e2d9334c5a2e985b4bc9a27e164c".some)

      withTestExternalContext { _ =>

        val extractedText =
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(content.stream))) { pdd =>
            (new PDFTextStripper)
              .tap(_.setSortByPosition(true))
              .pipe(_.getText(pdd))
          }

        ExpectedDataMatches.iterator foreach { word =>
          assert(extractedText.contains(word))
        }
      }
    }
  }

  describe("Form Runner PDF required star") {

    it("must not show without `oxf.fr.detail.static-readonly-required`") {
      val (_, content, _) =
        runFormRunnerReturnContent("tests", "pdf-required-star", "pdf", documentId = PdfRequiredStarDocumentId.some)
      assert(requiredStars(content.body).isEmpty)
    }

    it("must show with `oxf.fr.detail.static-readonly-required`") {
      val (_, content, _) =
        runFormRunnerReturnContent(
          "tests",
          "pdf-required-star",
          "pdf",
          documentId = PdfRequiredStarDocumentId.some,
          attributes = propertiesOverride(ShowRequiredProperty)
        )
      // One star each for the text field, the single checkbox and the toggle switch
      assert(requiredStars(content.body) == "\uF005" * 3)
    }

    it("must be separated from the label") {
      val (_, content, _) =
        runFormRunnerReturnContent(
          "tests",
          "pdf-required-star",
          "pdf",
          documentId = PdfRequiredStarDocumentId.some,
          attributes = propertiesOverride(ShowRequiredProperty)
        )
      val gaps = requiredStarGaps(content.body)
      assert(gaps.size == 3 && gaps.forall(_ > 1f), s"gaps in points: $gaps")
    }
  }

  describe("Form Runner PDF/A production") {

    def pdfAProperty(flavour: String) =
      PropertyParams(Map.empty, "oxf.fr.pdf.pdf/a", XMLConstants.XS_STRING_QNAME, flavour)

    for (flavour <- List("1a", "1b", "2a", "2b", "2u", "3a", "3b", "3u")) {
      it(s"automatic PDF must be a valid PDF/A-$flavour") {

        assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

        val (_, content, _) =
          runFormRunnerReturnContent(
            "tests",
            "pdf-production",
            "pdf",
            documentId = PdfProductionDocumentId.some,
            attributes = propertiesOverride(pdfAProperty(flavour))
          )

        val (compliant, report) = PdfAValidator.validate(content.body, flavour)
        assert(compliant, s"veraPDF report:\n$report")
      }
    }

    it("automatic PDF without `oxf.fr.pdf.pdf/a` must not be a valid PDF/A-1b") {

      assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

      val (_, content, _) =
        runFormRunnerReturnContent("tests", "pdf-production", "pdf", documentId = PdfProductionDocumentId.some)

      val (compliant, report) = PdfAValidator.validate(content.body, "1b")
      assert(! compliant)
      assert(report.startsWith("NOT COMPLIANT"), s"veraPDF report:\n$report")
    }

    // The attachment mediatype icon is a Font Awesome glyph, which PDF/A-2a and 3a reject without an ActualText entry
    describe("attachment mediatype icon") {

      def pdfContent(flavour: Option[String]) =
        runFormRunnerReturnContent(
          "tests",
          "pdf-a-attachment",
          "pdf",
          documentId = PdfAAttachmentDocumentId.some,
          attributes = flavour.map(f => propertiesOverride(pdfAProperty(f))).getOrElse(Map.empty)
        )._2

      def hasFontAwesome(pdf: Array[Byte]): Boolean =
        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdf))) { pdd =>
          pdd.getPages.asScala.exists { page =>
            val resources = page.getResources
            resources.getFontNames.asScala.exists(name => resources.getFont(name).getName.contains("FontAwesome"))
          }
        }

      it("must show in a PDF which is not a PDF/A") {
        assert(hasFontAwesome(pdfContent(None).body))
      }

      for (flavour <- List("1a", "1b", "2b", "2u", "3b", "3u")) {
        it(s"must show in a PDF/A-$flavour, which must be valid") {

          assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

          val pdf = pdfContent(flavour.some).body
          assert(hasFontAwesome(pdf))

          val (compliant, report) = PdfAValidator.validate(pdf, flavour)
          assert(compliant, s"veraPDF report:\n$report")
        }
      }

      for (flavour <- List("2a", "3a")) {
        it(s"must not show in a PDF/A-$flavour, which must be valid") {

          assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

          val pdf = pdfContent(flavour.some).body
          assert(! hasFontAwesome(pdf))

          val (compliant, report) = PdfAValidator.validate(pdf, flavour)
          assert(compliant, s"veraPDF report:\n$report")
        }
      }
    }

    // CMYK images are not allowed in a PDF/A whose output intent is sRGB, and 16-bit images and images with an ICC v4
    // profile are not allowed in a PDF/A-1
    describe("#8054: CMYK images, 16-bit images and images with an ICC v4 profile") {

      def pdfContent(flavour: Option[String]): Array[Byte] =
        runFormRunnerReturnContent(
          "issue",
          "8054",
          "pdf",
          documentId = Issue8054DocumentId.some,
          attributes = flavour.map(f => propertiesOverride(pdfAProperty(f))).getOrElse(Map.empty)
        )._2.body

      // Color space and bits per component of each image
      def images(pdf: Array[Byte]): List[(String, Int)] =
        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdf))) { pdd =>
          for {
            page      <- pdd.getPages.asScala.toList
            resources = page.getResources
            name      <- resources.getXObjectNames.asScala.toList
            image     <- resources.getXObject(name).some.collect { case image: PDImageXObject => image }
          } yield
            image.getColorSpace.getName -> image.getBitsPerComponent
        }

      // The 16-bit PNG with transparency is the only image of 7 by 5 pixels: color space, bits per component, and whether
      // it has a soft mask, that is transparency
      def transparentImage(pdf: Array[Byte]): Option[(String, Int, Boolean)] =
        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdf))) { pdd =>
          (
            for {
              page      <- pdd.getPages.asScala.toList
              resources = page.getResources
              name      <- resources.getXObjectNames.asScala.toList
              image     <- resources.getXObject(name).some.collect { case image: PDImageXObject => image }
              if image.getWidth == 7 && image.getHeight == 5
            } yield
              (image.getColorSpace.getName, image.getBitsPerComponent, image.getSoftMask ne null)
          ).headOption
        }

      val AttachmentCount = 7

      it("must be kept as they are in a PDF which is not a PDF/A") {
        val attachments = images(pdfContent(None)).filter(_ != ("DeviceRGB", 8))
        assert(attachments.sorted == List("DeviceCMYK" -> 8, "DeviceCMYK" -> 8, "DeviceRGB" -> 16, "DeviceRGB" -> 16, "DeviceRGB" -> 16, "ICCBased" -> 8, "ICCBased" -> 8))
        assert(transparentImage(pdfContent(None)).contains(("DeviceRGB", 16, true)))
      }

      for (flavour <- List("1a", "1b", "2a", "2b", "2u", "3a", "3b", "3u")) {
        it(s"must be converted to 8-bit sRGB in a PDF/A-$flavour, which must be valid") {

          assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

          val pdf = pdfContent(flavour.some)

          val (compliant, report) = PdfAValidator.validate(pdf, flavour)
          assert(compliant, s"veraPDF report:\n$report")

          val allImages = images(pdf)
          assert(allImages.size >= AttachmentCount)
          assert(allImages.forall(_ == ("DeviceRGB", 8)))

          // PDF/A-1 doesn't allow transparency (#7998), PDF/A-2 and PDF/A-3 do: the conversion must keep it
          assert(transparentImage(pdf).contains(("DeviceRGB", 8, ! flavour.startsWith("1"))))
        }
      }
    }

    // The required star is a Font Awesome glyph too: in PDF/A-2a and 3a, it uses U+2B50, which is not in the Private Use Area
    describe("required star") {
      for (flavour <- List("1a", "1b", "2a", "2b", "2u", "3a", "3b", "3u")) {
        it(s"must show in a PDF/A-$flavour, which must be valid") {

          assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

          val pdf =
            runFormRunnerReturnContent(
              "tests",
              "pdf-required-star",
              "pdf",
              documentId = PdfRequiredStarDocumentId.some,
              attributes = propertiesOverride(pdfAProperty(flavour), ShowRequiredProperty)
            )._2.body

          val expectedStar = if (Set("2a", "3a")(flavour)) "\u2B50" else "\uF005"
          assert(requiredStars(pdf) == expectedStar * 3)

          val (compliant, report) = PdfAValidator.validate(pdf, flavour)
          assert(compliant, s"veraPDF report:\n$report")
        }
      }
    }

    // The alert icons are Font Awesome glyphs too, which PDF/A-2a and 3a reject without an ActualText entry
    describe("alert icon") {

      def extractedText(flavour: Option[String]): (Array[Byte], String) = {
        val pdf =
          runFormRunnerReturnContent(
            "tests",
            "pdf-a-alert",
            "pdf",
            documentId = PdfAAlertDocumentId.some,
            attributes = propertiesOverride(ShowAlertProperty :: flavour.map(pdfAProperty).toList: _*)
          )._2.body
        (pdf, useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdf)))((new PDFTextStripper).getText))
      }

      // Icons of the error, warning and info alerts
      def alertIcons(text: String): String =
        text.filter(Set('', '', '')).sorted

      val AllAlertIcons = ""
      val AlertTexts    = List("Error alert", "Warning alert", "Info alert")

      it("must show in a PDF which is not a PDF/A") {
        val (_, text) = extractedText(None)
        assert(alertIcons(text) == AllAlertIcons)
      }

      for (flavour <- List("1a", "1b", "2b", "2u", "3b", "3u")) {
        it(s"must show in a PDF/A-$flavour, which must be valid") {

          assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

          val (pdf, text) = extractedText(flavour.some)
          assert(alertIcons(text) == AllAlertIcons)

          val (compliant, report) = PdfAValidator.validate(pdf, flavour)
          assert(compliant, s"veraPDF report:\n$report")
        }
      }

      for (flavour <- List("2a", "3a")) {
        it(s"must not show in a PDF/A-$flavour, which must be valid, with the alert text") {

          assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

          val (pdf, text) = extractedText(flavour.some)
          assert(alertIcons(text).isEmpty)
          AlertTexts.foreach(alertText => assert(text.contains(alertText)))

          val (compliant, report) = PdfAValidator.validate(pdf, flavour)
          assert(compliant, s"veraPDF report:\n$report")
        }
      }
    }

    // U+FEFF characters (zero width no-break space, BOM) are not allowed in the text of a PDF/A-2a, 2u, 3a or 3u: we
    // always remove them
    describe("#8055: U+FEFF characters in text") {

      def extractedText(flavour: Option[String]): (Array[Byte], String) = {
        val pdf =
          runFormRunnerReturnContent(
            "issue",
            "8055",
            "pdf",
            documentId = Issue8055DocumentId.some,
            attributes = flavour.map(f => propertiesOverride(pdfAProperty(f))).getOrElse(Map.empty)
          )._2.body
        (pdf, useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdf)))((new PDFTextStripper).getText))
      }

      it("must be removed from a PDF which is not a PDF/A") {
        val (_, text) = extractedText(None)
        assert(! text.contains('\uFEFF'))
        List("Label8055", "Value8055", "Explanation8055").foreach { expected =>
          assert(text.contains(expected))
        }
      }

      for (flavour <- List("1a", "1b", "2a", "2b", "2u", "3a", "3b", "3u")) {
        it(s"must be removed from a PDF/A-$flavour, which must be valid") {

          assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

          val (pdf, text) = extractedText(flavour.some)

          val (compliant, report) = PdfAValidator.validate(pdf, flavour)
          assert(compliant, s"veraPDF report:\n$report")

          assert(! text.contains('\uFEFF'))
          List("Label8055", "Value8055", "Explanation8055").foreach { expected =>
            assert(text.contains(expected))
          }
        }
      }
    }

    // #8053: on each page, the border of a box which spans many pages was drawn whole, then clipped, with coordinates
    // above 32767, which PDF/A-1 doesn't allow (fixed in openhtmltopdf 1.1.117)
    describe("#8053: long document") {
      for (flavour <- List("1a", "1b")) {
        it(s"must be a valid PDF/A-$flavour") {

          assume(PdfAValidator.isAvailable, "the PDF/A validator classpath is only set when running tests with sbt")

          val pdf =
            runFormRunnerReturnContent(
              "issue",
              "8053",
              "pdf",
              attributes = propertiesOverride(pdfAProperty(flavour))
            )._2.body

          // The problem showed beyond about 46 pages
          val pageCount = useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdf)))(_.getNumberOfPages)
          assert(pageCount > 50, s"page count: $pageCount")

          val (compliant, report) = PdfAValidator.validate(pdf, flavour)
          assert(compliant, s"veraPDF report:\n$report")
        }
      }
    }
  }
}

// Run PdfAValidatorMain in a separate JVM, as veraPDF depends on Saxon-HE, which shares its packages with Orbeon's Saxon
object PdfAValidator {

  private val ClasspathPropertyName = "orbeon.test.pdfa-validator.classpath"

  def isAvailable: Boolean =
    Option(System.getProperty(ClasspathPropertyName)).exists(_.nonEmpty)

  def validate(pdf: Array[Byte], flavour: String): (Boolean, String) = {
    val file = File.createTempFile("pdfa-", ".pdf")
    try {
      Files.write(file.toPath, pdf)
      val java   = new File(System.getProperty("java.home"), "bin/java").getAbsolutePath
      val output = new StringBuilder
      val exitCode =
        Process(
          List(
            java,
            "-Xmx256m",
            "-cp",
            System.getProperty(ClasspathPropertyName),
            "org.orbeon.pdfa.PdfAValidatorMain",
            file.getAbsolutePath,
            flavour
          )
        ).!(ProcessLogger(line => output.append(line).append('\n')))

      (exitCode == 0, output.toString)
    } finally
      file.delete()
  }
}

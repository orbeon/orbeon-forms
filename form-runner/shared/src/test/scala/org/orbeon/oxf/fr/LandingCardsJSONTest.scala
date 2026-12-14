package org.orbeon.oxf.fr

import org.scalatest.funspec.AnyFunSpecLike


class LandingCardsJSONTest extends AnyFunSpecLike {

  import LandingCard.*
  import LocalizedString.*

  describe("Parsing LandingCardsJSON") {

    val json = """
      [
        {
          "card-type": "quick-links"
        },
        {
          "card-type": "quick-links",
          "title": "landing.titles.admin",
          "links": "admin"
        },
        {
          "card-type": "published-forms",
          "title": {
            "en": "My demo forms",
            "fr": "Mes formulaires de démonstration"
          },
          "description": {
            "en": "A collection of forms demonstrating various features of Orbeon Forms.",
            "fr": "Une collection de formulaires démontrant diverses fonctionnalités d'''Orbeon Forms."
          },
          "thumbnail": "my-thumbnail.svg",
          "app": "acme-demo"
        },
        {
          "card-type": "published-forms",
          "title": "landing.titles.demo-forms",
          "description": "landing.descriptions.demo-forms",
          "thumbnail": "/apps/fr/style/images/orbeon/sports-car.svg",
          "app": "orbeon-demos",
          "link-to": "new",
          "sort-by": "title"
        },
        {
          "card-type": "published-forms",
          "title": "landing.titles.demo-features",
          "description": "landing.descriptions.demo-features",
          "thumbnail": "/apps/fr/style/images/orbeon/checkboxes.svg",
          "app": "orbeon-features",
          "link-to": "summary",
          "sort-by": "last-modified"
        },
        {
          "card-type": "published-forms",
          "title": "landing.titles.published-forms",
          "description": "landing.descriptions.published-forms",
          "thumbnail": "/apps/fr/style/images/orbeon/book.svg"
        },
        {
          "card-type": "form-data",
          "title": "landing.titles.form-builder-forms",
          "description": "landing.descriptions.form-builder-forms",
          "thumbnail": "/apps/fr/style/images/orbeon/library.svg",
          "app": "orbeon",
          "form": "builder",
          "version": 1
        },
        {
          "card-type": "form-data",
          "app": "orbeon-demos",
          "form": "bookshelf",
          "version": 1
        }
      ]
    """

    val expected: List[LandingCard] =
      List(
        QuickLinks(),
        QuickLinks(
          title = Some(ByResource("landing.titles.admin")),
          links = List(QuickLinkToken.Admin)
        ),
        PublishedForms(
          title       = ByLanguage(Map("en" -> "My demo forms", "fr" -> "Mes formulaires de démonstration")),
          description = Some(ByLanguage(Map("en" -> "A collection of forms demonstrating various features of Orbeon Forms.", "fr" -> "Une collection de formulaires démontrant diverses fonctionnalités d'''Orbeon Forms."))),
          thumbnail   = Some("my-thumbnail.svg"),
          app         = Some("acme-demo"),
          linkTo      = Nil,
          sort        = None
        ),
        PublishedForms(
          title       = ByResource("landing.titles.demo-forms"),
          description = Some(ByResource("landing.descriptions.demo-forms")),
          thumbnail   = Some("/apps/fr/style/images/orbeon/sports-car.svg"),
          app         = Some("orbeon-demos"),
          linkTo      = List(LinkTo.New),
          sort        = Some((SortBy.Title, None))
        ),
        PublishedForms(
          title       = ByResource("landing.titles.demo-features"),
          description = Some(ByResource("landing.descriptions.demo-features")),
          thumbnail   = Some("/apps/fr/style/images/orbeon/checkboxes.svg"),
          app         = Some("orbeon-features"),
          linkTo      = List(LinkTo.Summary),
          sort        = Some((SortBy.LastModified, None))
        ),
        PublishedForms(
          title       = ByResource("landing.titles.published-forms"),
          description = Some(ByResource("landing.descriptions.published-forms")),
          thumbnail   = Some("/apps/fr/style/images/orbeon/book.svg"),
          app         = None,
          linkTo      = Nil,
          sort        = None
        ),
        FormData(
          title = Some(ByResource("landing.titles.form-builder-forms")),
          description = Some(ByResource("landing.descriptions.form-builder-forms")),
          thumbnail = Some("/apps/fr/style/images/orbeon/library.svg"),
          app = "orbeon",
          form = "builder",
          version = Some(1)
        ),
        FormData(
          title = None,
          description = None,
          thumbnail = None,
          app = "orbeon-demos",
          form = "bookshelf",
          version = Some(1)
        )
      )

    it("must parse the json correctly") {
      assert(LandingCardsJSON.parseString(json).toOption.flatten.map(_._1).contains(expected))
    }

    it("must parse and serialize quick-links options correctly") {
      val quickLinksJson =
        """[
          |  {"card-type": "quick-links"},
          |  {"card-type": "quick-links", "links": null, "layout": null},
          |  {"card-type": "quick-links", "links": "", "layout": "   "},
          |  {"card-type": "quick-links", "links": "main", "layout": "tiles"},
          |  {"card-type": "quick-links", "title": "landing.titles.admin", "links": "admin", "layout": "list"},
          |  {"card-type": "quick-links", "title": {"en": "Tools"}, "description": {"en": "Server tools"}, "links": ["forms-admin", "configuration", "admin-console", "forms-analytics"]},
          |  {"card-type": "quick-links", "links": "form-builder-new form-builder-forms published-forms form-runner-admin"}
          |]""".stripMargin

      val cards = LandingCardsJSON.parseString(quickLinksJson).get.get._1.collect { case q: QuickLinks => q }
      assert(cards == List(
        QuickLinks(),
        QuickLinks(),
        QuickLinks(),
        QuickLinks(links = List(QuickLinkToken.Main), layout = Some(QuickLinksLayout.Tiles)),
        QuickLinks(title = Some(ByResource("landing.titles.admin")), links = List(QuickLinkToken.Admin), layout = Some(QuickLinksLayout.List)),
        QuickLinks(
          title       = Some(ByLanguage(Map("en" -> "Tools"))),
          description = Some(ByLanguage(Map("en" -> "Server tools"))),
          links       = List(QuickLinkToken.FormsAdmin, QuickLinkToken.Configuration, QuickLinkToken.AdminConsole, QuickLinkToken.FormsAnalytics)
        ),
        QuickLinks(
          links = List(QuickLinkToken.FormBuilderNew, QuickLinkToken.FormBuilderSummary, QuickLinkToken.PublishedForms, QuickLinkToken.FormsAdmin)
        )
      ))

      val serialized = LandingCardsJSON.serializeToJson(cards)
      val reparsed   = LandingCardsJSON.parseString(serialized.noSpaces).get.get._1.collect { case q: QuickLinks => q }
      assert(reparsed == cards)
    }

    it("must fail with invalid quick-links options") {
      val invalidLink = """[{"card-type": "quick-links", "links": "unknown-link"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidLink).get)

      val invalidLinksType = """[{"card-type": "quick-links", "links": 123}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidLinksType).get)

      val invalidArrayElem = """[{"card-type": "quick-links", "links": ["forms-admin", 42]}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidArrayElem).get)

      val invalidLayout = """[{"card-type": "quick-links", "layout": "carousel"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidLayout).get)

      val invalidLayoutType = """[{"card-type": "quick-links", "layout": true}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidLayoutType).get)
    }

    it("must fail with invalid json") {
      val invalidJson = "{ invalid }"
      assert(LandingCardsJSON.parseString(invalidJson).isFailure)
    }

    it("must fail with an unknown card type") {
      val invalidJson = """[{"card-type": "unknown"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson).get)
    }

    it("must fail if required field is missing") {
      val invalidJson = """[{"card-type": "published-forms"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson).get)
    }

    it("must fail with an unknown link-to") {
      val invalidJson1 = """[{"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": "unknown"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson1).get)
      val invalidJson2 = """[{"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": "new unknown"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson2).get)
    }

    it("must fail if link-to is not a string") {
      val invalidJson = """[{"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": 123}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson).get)
    }

    it("must parse and serialize link-to tokens correctly") {
      val json =
        """[
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th"},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": null},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": ""},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": "   "},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": "new"},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": "summary"},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": "new summary"},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "link-to": "summary new"}
          |]""".stripMargin

      val cards = LandingCardsJSON.parseString(json).get.get._1.collect { case p: PublishedForms => p }
      assert(cards.map(_.linkTo) == List(
        Nil,
        Nil,
        Nil,
        Nil,
        List(LinkTo.New),
        List(LinkTo.Summary),
        List(LinkTo.New, LinkTo.Summary),
        List(LinkTo.Summary, LinkTo.New)
      ))

      val serialized = LandingCardsJSON.serializeToJson(cards)
      val reparsed = LandingCardsJSON.parseString(serialized.noSpaces).get.get._1.collect { case p: PublishedForms => p }
      assert(reparsed == cards)
    }

    it("must fail with an unknown sort-by") {
      val invalidJson = """[{"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-by": "unknown"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson).get)
    }

    it("must fail if sort-by is not a string") {
      val invalidJson = """[{"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-by": 123}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson).get)
    }

    it("must parse explicit sort-direction correctly") {
      val json =
        """[
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-by": "title",            "sort-direction": "descending"},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-by": "last-modified",    "sort-direction": "ascending"},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-by": "created",          "sort-direction": "asc"},
          |  {"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-by": "application-name", "sort-direction": "desc"}
          |]""".stripMargin
      val cards = LandingCardsJSON.parseString(json).get.get._1.collect { case p: PublishedForms => p }
      assert(cards.map(_.sort) == List(
        Some((SortBy.Title, Some(SortDirection.Descending))),
        Some((SortBy.LastModified, Some(SortDirection.Ascending))),
        Some((SortBy.Created, Some(SortDirection.Ascending))),
        Some((SortBy.AppName, Some(SortDirection.Descending)))
      ))
    }

    it("must fail with an unknown sort-direction") {
      val invalidJson = """[{"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-by": "title", "sort-direction": "sideways"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson).get)
    }

    it("must fail if sort-direction is not a string") {
      val invalidJson = """[{"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-by": "title", "sort-direction": 456}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson).get)
    }

    it("must fail if sort-direction is present without sort-by") {
      val invalidJson = """[{"card-type": "published-forms", "title": "t", "description": "d", "thumbnail": "th", "sort-direction": "ascending"}]"""
      assertThrows[IllegalArgumentException](LandingCardsJSON.parseString(invalidJson).get)
    }

    it("must parse legacy tokens correctly") {
      val legacy = LandingCardsJSON.legacyTokensToCaseClasses("quick-links admin demo-forms published-forms form-builder-forms")
      assert(legacy.collect { case q: QuickLinks => q } == List(
        QuickLinks(),
        QuickLinks(
          title = Some(ByResource("landing.titles.admin")),
          links = List(QuickLinkToken.Admin)
        )
      ))
      assert(legacy.collect { case p: PublishedForms => p.linkTo } == List(
        List(LinkTo.Summary),
        List(LinkTo.New),
        List(LinkTo.Summary)
      ))
      assert(legacy.collect { case f: FormData => (f.title, f.description, f.thumbnail) } == List(
        (
          Some(ByResource("landing.titles.form-builder-forms")),
          Some(ByResource("landing.descriptions.form-builder-forms")),
          Some("/apps/fr/style/images/orbeon/library.svg")
        )
      ))
    }

    it("must serialize correctly") {
      val jsonFromJsonString  = LandingCardsJSON.parseString(json).toOption.flatten.get._2
      val jsonFromCaseClasses = LandingCardsJSON.serializeToJson(expected)
      assert(jsonFromJsonString == jsonFromCaseClasses)

      // Test serialization with explicit sort-direction
      val cardWithDirection = PublishedForms(
        title = ByResource("t"), description = Some(ByResource("d")), thumbnail = Some("th"), app = None, linkTo = Nil,
        sort = Some((SortBy.Title, Some(SortDirection.Descending)))
      )
      val serialized = LandingCardsJSON.serializeToJson(List(cardWithDirection))
      val reparsed = LandingCardsJSON.parseString(serialized.noSpaces).get.get._1
      assert(reparsed == List(cardWithDirection))
    }

    it("must allow optional description and thumbnail on published-forms") {
      val minimalJson =
        """[
          |  {"card-type": "published-forms", "title": {"_": "HR Forms"}},
          |  {"card-type": "published-forms", "title": "landing.titles.published-forms", "description": null, "thumbnail": "   "}
          |]""".stripMargin

      val cards = LandingCardsJSON.parseString(minimalJson).get.get._1.collect { case p: PublishedForms => p }
      assert(cards == List(
        PublishedForms(title = ByLanguage(Map("_" -> "HR Forms")), description = None, thumbnail = None),
        PublishedForms(title = ByResource("landing.titles.published-forms"), description = None, thumbnail = None)
      ))

      val roundTrip = LandingCardsJSON.parseString(LandingCardsJSON.serializeToJson(cards).noSpaces).get.get._1
      assert(roundTrip == cards)
    }

    it("must omit the Quick Links, Admin, and Bookshelf cards from DefaultCards and use unified FormsCard + demo cards with includeInProgress") {
      assert(LandingCardsJSON.DefaultCards == List(
        LandingCardsJSON.DemoFormsCard,
        LandingCardsJSON.DemoFeaturesCard,
        LandingCardsJSON.FormsCard
      ))
      assert(! LandingCardsJSON.DefaultCards.contains(LandingCardsJSON.QuickLinksCard))
      assert(! LandingCardsJSON.DefaultCards.contains(LandingCardsJSON.AdminCard))
      assert(! LandingCardsJSON.DefaultCards.contains(LandingCardsJSON.BookshelfCard))
      assert(LandingCardsJSON.DemoFormsCard.includeInProgress)
      assert(LandingCardsJSON.DemoFeaturesCard.includeInProgress)
      assert(LandingCardsJSON.FormsCard.includeInProgress)
      assert(LandingCardsJSON.FormsCard.excludeApps == List("orbeon", "orbeon-demos", "orbeon-features", "orbeon-screenshots"))
      assert(LandingCardsJSON.PublishedFormsCard.excludeApps == List("orbeon", "orbeon-demos", "orbeon-features", "orbeon-screenshots"))
      assert(! LandingCardsJSON.PublishedFormsCard.includeInProgress)
      assert(LandingCardsJSON.FormBuilderFormsCard.titleFields == List("title", "form-name"))
      assert(LandingCardsJSON.FormBuilderFormsCard.pillField.contains("application-name"))
    }

    it("must parse, validate, and serialize title-field and pill-field on form-data") {
      val formDataJson =
        """[
          |  {"card-type": "form-data", "app": "orbeon", "form": "builder", "version": 1, "title-field": "title form-name", "pill-field": "application-name"},
          |  {"card-type": "form-data", "app": "hr", "form": "onboarding", "title-field": ["employee-name", "request-id", "employee-name"]},
          |  {"card-type": "form-data", "app": "orbeon", "form": "bookshelf", "title-field": null, "pill-field": "   "}
          |]""".stripMargin

      val cards = LandingCardsJSON.parseString(formDataJson).get.get._1.collect { case f: FormData => f }
      assert(cards.map(f => (f.titleFields, f.pillField)) == List(
        (List("title", "form-name"), Some("application-name")),
        (List("employee-name", "request-id"), None),
        (Nil, None)
      ))

      val serialized = LandingCardsJSON.serializeToJson(cards)
      val reparsed   = LandingCardsJSON.parseString(serialized.noSpaces).get.get._1.collect { case f: FormData => f }
      assert(reparsed == cards)

      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "form-data", "app": "hr", "form": "onboarding", "pill-field": "department"}]""").get
      }
      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "form-data", "app": "hr", "form": "onboarding", "title-field": "bad/field"}]""").get
      }
      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "form-data", "app": "hr", "form": "onboarding", "title-field": "title", "pill-field": "bad/pill"}]""").get
      }
      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "form-data", "app": "hr", "form": "onboarding", "title-field": 123}]""").get
      }
    }

    it("must parse, validate, and serialize exclude-apps on published-forms") {
      val excludeJson =
        """[
          |  {"card-type": "published-forms", "title": "t", "exclude-apps": "orbeon orbeon-features"},
          |  {"card-type": "published-forms", "title": "t", "exclude-apps": ["orbeon", "orbeon-features", "orbeon"]},
          |  {"card-type": "published-forms", "title": "t", "exclude-apps": null},
          |  {"card-type": "published-forms", "title": "t", "exclude-apps": "   "}
          |]""".stripMargin

      val cards = LandingCardsJSON.parseString(excludeJson).get.get._1.collect { case p: PublishedForms => p }
      assert(cards.map(_.excludeApps) == List(
        List("orbeon", "orbeon-features"),
        List("orbeon", "orbeon-features"),
        Nil,
        Nil
      ))

      val serialized = LandingCardsJSON.serializeToJson(cards)
      val reparsed   = LandingCardsJSON.parseString(serialized.noSpaces).get.get._1.collect { case p: PublishedForms => p }
      assert(reparsed == cards)

      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "published-forms", "title": "t", "app": "hr", "exclude-apps": "orbeon"}]""").get
      }
      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "published-forms", "title": "t", "exclude-apps": "bad/slug"}]""").get
      }
      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "published-forms", "title": "t", "exclude-apps": 123}]""").get
      }
    }

    it("must parse, validate, and serialize include-in-progress and show-edit-link on published-forms") {
      val unionJson =
        """[
          |  {"card-type": "published-forms", "title": "t"},
          |  {"card-type": "published-forms", "title": "t", "include-in-progress": true},
          |  {"card-type": "published-forms", "title": "t", "include-in-progress": false, "show-edit-link": true},
          |  {"card-type": "published-forms", "title": "t", "include-in-progress": true,  "show-edit-link": false}
          |]""".stripMargin

      val cards = LandingCardsJSON.parseString(unionJson).get.get._1.collect { case p: PublishedForms => p }
      assert(cards.map(p => (p.includeInProgress, p.showEditLink)) == List(
        (false, None),
        (true,  None),
        (false, Some(true)),
        (true,  Some(false))
      ))

      val serialized = LandingCardsJSON.serializeToJson(cards)
      val reparsed   = LandingCardsJSON.parseString(serialized.noSpaces).get.get._1.collect { case p: PublishedForms => p }
      assert(reparsed == cards)

      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "published-forms", "title": "t", "include-in-progress": "yes"}]""").get
      }
      assertThrows[IllegalArgumentException] {
        LandingCardsJSON.parseString("""[{"card-type": "published-forms", "title": "t", "show-edit-link": 1}]""").get
      }
    }
  }
}

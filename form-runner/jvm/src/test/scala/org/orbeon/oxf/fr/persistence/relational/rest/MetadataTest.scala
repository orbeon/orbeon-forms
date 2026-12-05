/**
 * Copyright (C) 2014 Orbeon, Inc.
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
package org.orbeon.oxf.fr.persistence.relational.rest

import org.orbeon.oxf.fr.persistence.relational.Provider
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.test.{ResourceManagerSupport, XMLSupport}
import org.orbeon.oxf.util.CoreCrossPlatformSupport
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.oxf.xml.dom.IOSupport
import org.scalatest.funspec.AnyFunSpecLike

class MetadataTest extends ResourceManagerSupport with XMLSupport with AnyFunSpecLike {

  describe("RequestReader metadata extraction") {

    it("must extract form metadata XML") {

    implicit val propertySet: PropertySet = CoreCrossPlatformSupport.properties

    val is = ResourceManagerWrapper.instance.getContentAsStream("/org/orbeon/oxf/fr/form-with-metadata.xhtml")

    val (_, metadataOpt) = RequestReader.dataAndMetadataAsString(Provider.MySQL, is, metadata = true)

    val expected =
      <metadata>
        <title xml:lang="en">ACME Order Form</title>
        <title xml:lang="fr">Formulaire de commande ACME</title>
        <permissions>
          <permission operations="read update delete">
            <group-member/>
          </permission>
          <permission operations="read update delete">
            <owner/>
          </permission>
          <permission operations="create"/>
        </permissions>
        <available>false</available>
      </metadata>.toDocument

    assertXMLDocumentsIgnoreNamespacesInScope(expected, metadataOpt map IOSupport.readOrbeonDom get)
  }
  }
}

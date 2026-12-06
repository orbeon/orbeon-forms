package org.orbeon.oxf.xforms.library

import org.orbeon.saxon.functions.{FunctionLibrary, FunctionLibraryList}


object TestFunctionLibrary {
  val instance: FunctionLibrary = {
    val list = new FunctionLibraryList
    list.addFunctionLibrary(XFormsFunctionLibrary)
    list.addFunctionLibrary(XXFormsFunctionLibrary)
    list
  }
}

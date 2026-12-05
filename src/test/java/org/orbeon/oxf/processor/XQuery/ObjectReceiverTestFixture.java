/**
 * Copyright (C) 2012 Orbeon, Inc.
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
package org.orbeon.oxf.processor.XQuery;

import java.net.URI;
import java.util.Vector;

public class ObjectReceiverTestFixture extends ObjectReceiver {

    public String publicString;
    public int intValue = -1;
    public boolean booleanValue = false;
    public URI uri;

    public class Foo extends ObjectReceiver {
        public String string;
        public boolean booleanValue = false;
        public Vector<String> repeatableString;
        public Vector<Integer> repeatableInt;
        public Vector<Bar> repeatableBar;
        public Bar bar;

        public Foo() {}

        public class Bar extends ObjectReceiver {
            public String string;

            public Bar() {}
        }
    }

    public Foo foo;
}

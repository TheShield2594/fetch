package com.fetch.tv.core.util

// The portable parser is checked against java.net.URI in UriPartsParityTest.
actual fun parseUri(text: String): UriParts? = portableParseUri(text)

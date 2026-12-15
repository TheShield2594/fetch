package com.fetch.tv.core.util

// The portable parser is checked against OkHttp's HttpUrl in WebUrlParityTest.
actual fun String.toWebUrlOrNull(): WebUrl? = portableWebUrlOrNull(this)

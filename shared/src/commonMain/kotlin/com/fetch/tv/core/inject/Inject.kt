package com.fetch.tv.core.inject

/** `javax.inject.Inject` on the JVM, so Hilt and Dagger see the real annotation. */
@Target(AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FUNCTION, AnnotationTarget.FIELD)
expect annotation class Inject()

/** `javax.inject.Singleton` on the JVM. */
@Target(AnnotationTarget.CLASS)
expect annotation class Singleton()

package com.fetch.tv.core.inject

@Target(AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FUNCTION, AnnotationTarget.FIELD)
actual annotation class Inject

@Target(AnnotationTarget.CLASS)
actual annotation class Singleton

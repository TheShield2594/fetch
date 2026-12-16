// A small C API over Google's RE2 for Kotlin/Native (cinterop), so the Apple targets match
// user- and addon-authored patterns in linear time, as RE2/J does on the JVM. See RegexGuard.
//
// Strings are UTF-8 with an explicit length: a NUL inside a pattern or a text doesn't end it.
#ifndef FETCH_RE2_H
#define FETCH_RE2_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct fetch_re2 fetch_re2;

// [pattern] compiled, or NULL when RE2 refuses it (bad syntax, lookaround, backreferences, too
// big). Errors are never logged. Free with fetch_re2_delete.
fetch_re2 *fetch_re2_new(const char *pattern, size_t pattern_length, int ignore_case);

// 1 when the pattern matches anywhere in [text], 0 when it doesn't. Safe from any thread.
int fetch_re2_partial_match(const fetch_re2 *regex, const char *text, size_t text_length);

void fetch_re2_delete(fetch_re2 *regex);

#ifdef __cplusplus
}
#endif

#endif

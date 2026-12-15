// See fetch_re2.h.
#include "fetch_re2.h"

#include <new>

#include "re2/re2.h"

struct fetch_re2 {
    explicit fetch_re2(re2::StringPiece pattern, const RE2::Options &options) : regex(pattern, options) {}
    RE2 regex;
};

extern "C" fetch_re2 *fetch_re2_new(const char *pattern, size_t pattern_length, int ignore_case) {
    RE2::Options options;
    options.set_log_errors(false);
    options.set_case_sensitive(!ignore_case);
    fetch_re2 *compiled = new (std::nothrow) fetch_re2(re2::StringPiece(pattern, pattern_length), options);
    if (compiled == nullptr) return nullptr;
    if (!compiled->regex.ok()) {
        delete compiled;
        return nullptr;
    }
    return compiled;
}

extern "C" int fetch_re2_partial_match(const fetch_re2 *regex, const char *text, size_t text_length) {
    if (regex == nullptr) return 0;
    return RE2::PartialMatch(re2::StringPiece(text, text_length), regex->regex) ? 1 : 0;
}

extern "C" void fetch_re2_delete(fetch_re2 *regex) {
    delete regex;
}

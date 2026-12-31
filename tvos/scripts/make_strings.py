#!/usr/bin/env python3
"""Translate the Apple TV app with the Android TV app's string resources.

    tvos/scripts/make_strings.py            # writes tvos/Fetch/Localization/<lang>.lproj/Localizable.strings
    tvos/scripts/make_strings.py --report   # also lists the app's English text no language translates

The Apple TV app has no string keys of its own, as the desktop app doesn't: its English is the key
(SwiftUI looks `Text("Play")` up in Localizable.strings under "Play"). Each string literal in
tvos/Fetch/*.swift (and in the kit's and shared Kotlin, whose English reaches the screen as
text) is looked up among the TV's English values (app/src/main/res/values/strings*.xml), exactly
first, then loosely (ignoring case, curly apostrophes, "..." against "…" and a closing full stop or
colon), as the desktop's StringCatalog does; where several keys have that English, the
translation most of them use wins.

The Apple TV's own text, which the TV doesn't have or hasn't translated, comes from tvos/strings:
source.json lists it (the English, with a note for translators) and <lang>.json holds each
language's machine translation. It fills what the TV's translations leave; the TV's win. English
built from parts is written as a key with %@ placeholders ("Remove %@?"), which the app fills with
tr(_:_:); a translation can number them (%1$@) to reorder them. Text in neither stays English.

Counts take the language's plural forms: the app says them with trCount("%ld sources", n), keyed
by the English plural ("other") with %ld for the count, and each language's
Localizable.stringsdict gives the TV's translation of the <plurals> resource with that English
(English's too, so "1 source" reads right). Only plurals whose one argument is the count are taken.
Where the TV hasn't translated it, tvos/strings gives the forms: an entry whose value is an object
of the language's plural categories ({"one": "%ld Ordner", "other": "%ld Ordner"}).

Literals with an interpolation ("Play \\(name)") are left out: their arguments can't be matched
up from here. A literal with %@ placeholders ("Prefer %@") takes the TV's translation of the same
English said with string or number arguments ("Prefer %1$s", "%d"), read as %@; Android text with
any other format specifier is left out. Run by tvos/generate.sh and
tvos/build-ipa.sh before XcodeGen, so the .lproj folders are part of the project; the output isn't
checked in.
"""

import argparse
import glob
import json
import os
import plistlib
import re
import shutil
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
RES = os.path.join(ROOT, "app", "src", "main", "res")
SWIFT = os.path.join(ROOT, "tvos", "Fetch")
OUT = os.path.join(SWIFT, "Localization")
OWN = os.path.join(ROOT, "tvos", "strings")
# English the app shows that its Kotlin gives it: the kit's, and the shared code's (the Skip
# button's "Skip Intro", a trailer's reason). Only what the TV has the same English for is kept.
KOTLIN = [os.path.join(ROOT, "tvos", "kit", "src", "appleMain"), os.path.join(ROOT, "shared", "src", "commonMain")]

# Android's resource folders to Apple's language codes. Apple writes Chinese by script, Norwegian
# Bokmål as nb, and Hebrew and Indonesian with their current ISO 639 codes.
LPROJ = {
    "values-ar": "ar", "values-b+es+419": "es-419", "values-b+sr+Latn": "sr-Latn", "values-bg": "bg",
    "values-bn": "bn", "values-bs": "bs", "values-cs": "cs", "values-da": "da", "values-de": "de",
    "values-el": "el", "values-es": "es", "values-fr": "fr", "values-hi": "hi", "values-hr": "hr",
    "values-hu": "hu", "values-in": "id", "values-it": "it", "values-iw": "he", "values-ja": "ja",
    "values-lt": "lt", "values-nl": "nl", "values-no": "nb", "values-pl": "pl", "values-pt-rBR": "pt-BR",
    "values-pt-rPT": "pt-PT", "values-ro": "ro", "values-ru": "ru", "values-sk": "sk", "values-sl": "sl",
    "values-sq": "sq", "values-sv": "sv", "values-ta": "ta", "values-tr": "tr", "values-uk": "uk",
    "values-vi": "vi", "values-zh-rCN": "zh-Hans", "values-zh-rTW": "zh-Hant",
}


def unescape_android(raw):
    """Android's string-resource unescaping (the desktop's AndroidStrings.unescape)."""
    out = []
    quoted = False
    pending_space = False
    i = 0
    while i < len(raw):
        c = raw[i]
        if c == "\\" and i + 1 < len(raw):
            if pending_space:
                out.append(" ")
                pending_space = False
            n = raw[i + 1]
            i += 2
            if n == "n":
                out.append("\n")
            elif n == "t":
                out.append("\t")
            elif n == "u" and re.fullmatch(r"[0-9a-fA-F]{4}", raw[i:i + 4] or ""):
                out.append(chr(int(raw[i:i + 4], 16)))
                i += 4
            else:
                out.append(n)
            continue
        if c == '"':
            quoted = not quoted
        elif not quoted and c in " \n\r\t":
            pending_space = bool(out)
        else:
            if pending_space:
                out.append(" ")
                pending_space = False
            out.append(c)
        i += 1
    return "".join(out)


def android_strings(path):
    """A strings.xml's <string> resources, name to text, in file order. Missing file: none."""
    if not os.path.exists(path):
        return {}
    strings = {}
    for element in ET.parse(path).getroot():
        name = element.get("name")
        if element.tag == "string" and name:
            strings[name] = unescape_android("".join(element.itertext()))
    return strings


def android_folder_strings(folder):
    """Every <string> resource in a values folder's XML files (strings.xml and the topic files
    beside it, such as strings_stats_calendar.xml), name to text. Missing folder: none."""
    strings = {}
    for path in sorted(glob.glob(os.path.join(folder, "*.xml"))):
        if os.path.basename(path).startswith("strings"):
            strings.update(android_strings(path))
    return strings


def android_plurals(path):
    """A strings.xml's <plurals> resources, name to {quantity: text}. Missing file: none."""
    if not os.path.exists(path):
        return {}
    plurals = {}
    for element in ET.parse(path).getroot():
        name = element.get("name")
        if element.tag == "plurals" and name:
            plurals[name] = {item.get("quantity"): unescape_android("".join(item.itertext()))
                             for item in element if item.tag == "item" and item.get("quantity")}
    return plurals


def android_folder_plurals(folder):
    """Every <plurals> resource in a values folder's strings XML files, as [android_folder_strings]."""
    plurals = {}
    for path in sorted(glob.glob(os.path.join(folder, "*.xml"))):
        if os.path.basename(path).startswith("strings"):
            plurals.update(android_plurals(path))
    return plurals


SWIFT_LITERAL = re.compile(r'(?<!")"((?:[^"\\\n]|\\.)*)"(?!")')


def unescape_swift(body):
    """A Swift string literal's text; None when it interpolates."""
    if "\\(" in body:
        return None

    def replace(match):
        escape = match.group(1)
        if escape.startswith("u{"):
            return chr(int(escape[2:-1], 16))
        return {"n": "\n", "t": "\t", "r": "\r", "0": "\0"}.get(escape, escape)

    return re.sub(r"\\(u\{[0-9a-fA-F]+\}|.)", replace, body)


def unescape_kotlin(body):
    """A Kotlin string literal's text; None when it has a template ($name, ${…})."""
    if re.search(r"(?<!\\)\$[A-Za-z_{]", body):
        return None

    def replace(match):
        escape = match.group(1)
        if len(escape) == 5:
            return chr(int(escape[1:], 16))
        return {"n": "\n", "t": "\t", "r": "\r", "b": "\b"}.get(escape, escape)

    return re.sub(r"\\(u[0-9a-fA-F]{4}|.)", replace, body)


def without_comments(source):
    """[source] less its // comments; the // of an address in a literal ("http://") stays."""
    return re.sub(r'("(?:[^"\\\n]|\\.)*")|//[^\n]*', lambda match: match.group(1) or "", source)


def literals_in(directory, extension, unescape):
    """Every plain string literal with a word in it in the [extension] files under [directory]."""
    found = set()
    for path in sorted(glob.glob(os.path.join(directory, "**", f"*.{extension}"), recursive=True)):
        with open(path, encoding="utf-8") as f:
            source = f.read()
        # Multi-line and raw literals and comments aren't UI text here.
        source = re.sub(r'"""[\s\S]*?"""', "", source)
        source = without_comments(source)
        for match in SWIFT_LITERAL.finditer(source):
            text = unescape(match.group(1))
            if text and re.search(r"[A-Za-z]{2}", text):
                found.add(text)
    return found


def swift_literals(directory):
    return literals_in(directory, "swift", unescape_swift)


def app_literals():
    """The Swift app's literals and the Kotlin ones that can reach its screens."""
    found = swift_literals(SWIFT)
    for directory in KOTLIN:
        found |= literals_in(directory, "kt", unescape_kotlin)
    return found


COUNT_CALL = re.compile(r'\btrCount\(\s*"((?:[^"\\\n]|\\.)*)"')


def count_keys(directory=SWIFT):
    """The English plurals the app counts with: the first argument of each trCount("…", n)."""
    found = set()
    for path in sorted(glob.glob(os.path.join(directory, "**", "*.swift"), recursive=True)):
        with open(path, encoding="utf-8") as f:
            source = without_comments(f.read())
        for match in COUNT_CALL.finditer(source):
            text = unescape_swift(match.group(1))
            if text:
                found.add(text)
    return found


ANDROID_COUNT = re.compile(r"%(?:1\$)?d")


def plural_form(text):
    """An Android plural item in Apple's form: its count (%d, %1$d) as %ld; None when it has any
    other % in it (a second argument can't be filled by trCount)."""
    converted = ANDROID_COUNT.sub("%ld", text)
    return None if re.search(r"%(?!ld)", converted) else converted


def plural_items(items):
    """[items] in Apple's form, or None when one can't be, or there's no "other"."""
    converted = {quantity: plural_form(text) for quantity, text in items.items()}
    if "other" not in converted or any(text is None or not text.strip() for text in converted.values()):
        return None
    return converted


def plural_tables(keys, english, languages, own=None):
    """For each language, English among them, the plural forms of each of [keys] the TV has:
    {language: {key: {quantity: text}}}. Where several <plurals> have that English, the forms
    most of them use win, the first one on a tie. [own] (tvos/strings' plurals, {language: {key:
    forms}}) fills the keys the TV's translation leaves out of a language."""
    own = own or {}
    names_by_key = {}
    for name, items in english.items():
        converted = plural_items(items)
        if converted and converted["other"] in keys:
            names_by_key.setdefault(converted["other"], []).append(name)
    result = {}
    for language, plurals in [("en", english)] + sorted(languages.items()):
        table = {}
        for key, names in sorted(names_by_key.items()):
            forms = [f for f in (plural_items(plurals[n]) for n in names if n in plurals) if f]
            if forms:
                table[key] = max(forms, key=lambda f: (forms.count(f), -forms.index(f)))
            elif key in own.get(language, {}):
                table[key] = own[language][key]
        result[language] = table
    return result


PLURAL_CATEGORIES = {"zero", "one", "two", "few", "many", "other"}


def check_plural(key, forms):
    """Why [forms] can't stand for count [key], or None: CLDR's categories, an "other", and no %
    but the count's %ld."""
    if len(re.findall(r"%", key)) != 1 or "%ld" not in key:
        return "isn't a count: its English needs one %ld and no other %"
    if not isinstance(forms, dict) or "other" not in forms:
        return "has no \"other\" form"
    if set(forms) - PLURAL_CATEGORIES:
        return f"has forms that aren't plural categories: {sorted(set(forms) - PLURAL_CATEGORIES)}"
    for quantity, text in forms.items():
        if not isinstance(text, str) or not text.strip():
            return f"has an empty {quantity!r} form"
        if re.search(r"%(?!ld)", text):
            return f"has a % that isn't the count's %ld in its {quantity!r} form"
    return None


def stringsdict_file(table):
    """A Localizable.stringsdict for [table] ({key: {quantity: text}}), the count read as a long."""
    entries = {}
    for key, forms in table.items():
        rule = {"NSStringFormatSpecTypeKey": "NSStringPluralRuleType", "NSStringFormatValueTypeKey": "ld"}
        rule.update(forms)
        entries[key] = {"NSStringLocalizedFormatKey": "%#@count@", "count": rule}
    return plistlib.dumps(entries, sort_keys=True)


def loose(text):
    """The desktop's loose match: case, curly apostrophes, "..." for "…", a closing . or :."""
    text = text.replace("\u2019", "'").replace("...", "\u2026").strip()
    return re.sub(r"[.:]$", "", text).lower()


def has_format(text):
    return re.search(r"%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[a-zA-Z@%]", text) is not None


ANDROID_ARGUMENT = re.compile(r"%(\d+\$)?[sd]")


def swift_format(text):
    """Android text with string or number arguments (%s, %1$s, %d) in the app's %@ form
    (%@, %1$@), or None when it has any other % in it."""
    converted = ANDROID_ARGUMENT.sub(lambda m: "%" + (m.group(1) or "") + "@", text)
    return None if re.search(r"%(?!(\d+\$)?@)", converted) else converted


def canonical_format(text):
    """[text] with numbered placeholders that come in order (%1$@ … %2$@) written plainly
    (%@ … %@), so "Prefer %1$@" is the same English as "Prefer %@"."""
    numbers = [int(n) for n in re.findall(r"%(\d+)\$@", text)]
    if numbers and numbers == list(range(1, len(numbers) + 1)) and len(numbers) == len(PLACEHOLDER.findall(text)):
        return re.sub(r"%\d+\$@", "%@", text)
    return text


def format_translations(literals, english, languages):
    """The literals with %@ placeholders ("Prefer %@") that the TV says with %s arguments
    ("Prefer %1$s"), in each language: {language: {literal: text}}. Exact matches only."""
    wanted = {literal for literal in literals if PLACEHOLDER.search(literal) and swift_format(literal) == literal}
    keys_by_english = {}
    for key, value in english.items():
        converted = swift_format(value) if has_format(value) else None
        if converted is not None and PLACEHOLDER.search(converted):
            keys_by_english.setdefault(canonical_format(converted), []).append(key)
    result = {}
    for language, strings in languages.items():
        table = {}
        for literal in sorted(wanted):
            keys = keys_by_english.get(canonical_format(literal), [])
            texts = [t for t in (swift_format(strings[k]) for k in keys if strings.get(k)) if t and check_translation(literal, t) is None]
            if texts:
                best = max(texts, key=lambda t: (texts.count(t), -texts.index(t)))
                if best != literal:
                    table[literal] = best
        result[language] = table
    return result


def translations(literals, english, languages):
    """For each language, the literals it translates: {language: {literal: text}}. Literals
    with %@ placeholders come from [format_translations]."""
    exact = {}
    by_loose = {}
    for key, value in english.items():
        exact.setdefault(value, []).append(key)
        by_loose.setdefault(loose(value), []).append(key)
    formatted = format_translations(literals, english, languages)
    result = {}
    for language, strings in languages.items():
        table = dict(formatted.get(language, {}))
        for literal in sorted(literals):
            if has_format(literal):
                continue
            # Exact matches first, loose ones only without them. Where the TV says the same English
            # in several places, the translation most of them use (a section header in capitals
            # shouldn't decide a button), the first one on a tie.
            # Loosely only for text that reads as a label (a capital first), not an identifier
            # such as "audio:"; its closing full stop or colon is kept.
            candidates = [(exact.get(literal, []), "")]
            if literal[:1].isupper():
                candidates.append((by_loose.get(loose(literal), []), literal[-1] if literal[-1] in ".:" else ""))
            for keys, ending in candidates:
                texts = [strings[k] for k in keys if strings.get(k) and not has_format(strings[k])]
                if texts:
                    best = max(texts, key=lambda t: (texts.count(t), -texts.index(t)))
                    if ending and not best.endswith(ending):
                        best += ending
                    if best != literal:
                        table[literal] = best
                    break
        result[language] = table
    return result


PLACEHOLDER = re.compile(r"%(?:(\d+)\$)?@")


def placeholders(text):
    """The arguments [text]'s placeholders use, by number: "%@ and %@" and "%2$@ %1$@" both use {1, 2}."""
    found = PLACEHOLDER.findall(text)
    return {int(number) if number else index + 1 for index, number in enumerate(found)}


def check_translation(key, text):
    """Why [text] can't stand for [key], or None. String(format:) reads every % in it."""
    if not text.strip():
        return "is empty"
    if re.search(r"%(?!(\d+\$)?@)", text):
        return "has a % that isn't a %@ placeholder"
    found = PLACEHOLDER.findall(text)
    if any(found) and not all(found):
        return "mixes numbered and plain placeholders"
    if placeholders(text) != placeholders(key):
        return "doesn't use the same placeholders as the English"
    return None


def own_translations(directory=OWN):
    """tvos/strings: {language: {English: text}}. Raises on text source.json doesn't list and on
    a translation check_translation turns down, so a bad file stops the build, not the app."""
    with open(os.path.join(directory, "source.json"), encoding="utf-8") as f:
        source = json.load(f)
    result = {}
    for path in sorted(glob.glob(os.path.join(directory, "*.json"))):
        language = os.path.splitext(os.path.basename(path))[0]
        if language == "source":
            continue
        with open(path, encoding="utf-8") as f:
            table = json.load(f)
        problems = [f"{key!r} isn't in source.json" for key in table if key not in source]
        problems += [f"{key!r} {why}" for key, text in table.items()
                     if key in source and (why := check_plural(key, text) if isinstance(text, dict) else check_translation(key, text))]
        if problems:
            raise ValueError(f"{os.path.basename(path)}: " + "; ".join(problems))
        result[language] = {key: text for key, text in table.items() if text != key}
    return result


def own_tables(directory=OWN):
    """tvos/strings split into its text and its counts: ({language: {English: text}},
    {language: {English: {quantity: text}}})."""
    own = own_translations(directory)
    texts = {language: {k: v for k, v in table.items() if isinstance(v, str)} for language, table in own.items()}
    plurals = {language: {k: v for k, v in table.items() if isinstance(v, dict)} for language, table in own.items()}
    return texts, plurals


def merge(tables, own):
    """The TV's translations, with the Apple TV's own filling the text they leave out."""
    merged = {}
    for language in sorted(set(tables) | set(own)):
        table = dict(own.get(language, {}))
        table.update(tables.get(language, {}))
        merged[language] = table
    return merged


def escape_strings(text):
    return text.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("\t", "\\t")


def strings_file(table):
    lines = ["/* Generated by tvos/scripts/make_strings.py from the Android TV app's strings and tvos/strings. */", ""]
    for key in sorted(table):
        lines.append(f'"{escape_strings(key)}" = "{escape_strings(table[key])}";')
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--report", action="store_true", help="list the text no language translates")
    args = parser.parse_args(argv)

    english = android_folder_strings(os.path.join(RES, "values"))
    languages = {
        lproj: android_folder_strings(os.path.join(RES, folder)) for folder, lproj in LPROJ.items()
    }
    literals = app_literals()
    own_texts, own_plurals = own_tables()
    tables = merge(translations(literals, english, languages), own_texts)

    counts = count_keys()
    plurals = plural_tables(
        counts,
        android_folder_plurals(os.path.join(RES, "values")),
        {lproj: android_folder_plurals(os.path.join(RES, folder)) for folder, lproj in LPROJ.items()},
        own_plurals,
    )
    # A count the TV has no plural for would read "1 sources": stop the build rather than ship it.
    missing = sorted(counts - set(plurals["en"]))
    if missing:
        raise ValueError("trCount English the TV has no <plurals> for: " + ", ".join(map(repr, missing)))

    shutil.rmtree(OUT, ignore_errors=True)
    # English too, so a TV set to English first and another language second stays in English.
    for lproj, table in [("en", {})] + sorted(tables.items()):
        folder = os.path.join(OUT, f"{lproj}.lproj")
        os.makedirs(folder)
        with open(os.path.join(folder, "Localizable.strings"), "w", encoding="utf-8") as f:
            f.write(strings_file(table))
        if plurals.get(lproj):
            with open(os.path.join(folder, "Localizable.stringsdict"), "wb") as f:
                f.write(stringsdict_file(plurals[lproj]))

    translated = set().union(*(t.keys() for t in tables.values())) if tables else set()
    german = len(tables.get("de", {}))
    print(f"make_strings: {len(tables)} languages; {len(translated)} of the app's text strings translated "
          f"(German: {german}); {len(counts)} counts in each language's plural forms. Written to {os.path.relpath(OUT, ROOT)}.")
    if args.report:
        for text in sorted(swift_literals(SWIFT) - translated - counts):
            print(f"  untranslated: {text!r}")
        for text in sorted(counts):
            missing = sorted(language for language in tables if text not in plurals.get(language, {}))
            if missing:
                print(f"  count with no plural forms in {', '.join(missing)}: {text!r}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

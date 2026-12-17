"""Tests for tvos/scripts/make_strings.py: python3 -m unittest discover -s tvos/scripts/tests"""

import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import make_strings as m  # noqa: E402


class AndroidStringsTest(unittest.TestCase):
    def test_android_escapes_and_whitespace(self):
        self.assertEqual("Don't stop", m.unescape_android("Don\\'t stop"))
        self.assertEqual("a b", m.unescape_android("  a \n   b  "))
        self.assertEqual("keep  two", m.unescape_android('"keep  two"'))
        self.assertEqual("line\nnext", m.unescape_android("line\\nnext"))
        self.assertEqual("é", m.unescape_android("\\u00e9"))

    def test_reads_only_named_strings(self):
        with tempfile.NamedTemporaryFile("w", suffix=".xml", delete=False) as f:
            f.write('<resources><string name="play">Play</string>'
                    '<plurals name="n"><item quantity="one">One</item></plurals>'
                    '<string name="amp">Audio &amp; subtitles</string></resources>')
        try:
            self.assertEqual({"play": "Play", "amp": "Audio & subtitles"}, m.android_strings(f.name))
        finally:
            os.unlink(f.name)
        self.assertEqual({}, m.android_strings("/no/such/strings.xml"))

    def test_a_folder_reads_every_strings_file_but_not_others(self):
        with tempfile.TemporaryDirectory() as folder:
            files = {
                "strings.xml": '<resources><string name="play">Play</string></resources>',
                "strings_stats_calendar.xml": '<resources><string name="calendar_title">Calendar</string></resources>',
                "colors.xml": '<resources><string name="not_text">Nope</string></resources>',
            }
            for name, text in files.items():
                with open(os.path.join(folder, name), "w") as f:
                    f.write(text)
            self.assertEqual({"play": "Play", "calendar_title": "Calendar"}, m.android_folder_strings(folder))
        self.assertEqual({}, m.android_folder_strings("/no/such/values"))


class LiteralsTest(unittest.TestCase):
    def test_swift_literals_skip_interpolation_comments_and_multiline(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "View.swift"), "w") as f:
                f.write('Text("Play")\nText("Play \\(name)")\n// Text("Commented")\n'
                        'let s = """\nMulti\n"""\nButton("Say \\"hi\\"") {}\nText("\\u{2026}ok")\nText("42")\n')
            self.assertEqual({"Play", 'Say "hi"', "\u2026ok"}, m.swift_literals(d))

    def test_kotlin_templates_are_skipped(self):
        self.assertIsNone(m.unescape_kotlin("Season $number"))
        self.assertIsNone(m.unescape_kotlin("Hi ${name}"))
        self.assertEqual("Costs $5", m.unescape_kotlin("Costs \\$5"))
        self.assertEqual("Skip Intro", m.unescape_kotlin("Skip Intro"))
        self.assertEqual("é", m.unescape_kotlin("\\u00e9"))
        self.assertEqual("u", m.unescape_kotlin("\\u"))


class TranslationsTest(unittest.TestCase):
    english = {
        "a": "Play", "b": "Audio", "c": "Audio", "d": "Audio", "e": "Increase Contrast",
        "f": "Sign in", "g": "Play %s", "h": "Remove", "i": "Language:",
    }
    german = {
        "a": "Abspielen", "b": "AUDIO", "c": "Audio", "d": "Audio", "e": "Kontrast erhöhen",
        "f": "Anmelden", "g": "%s abspielen", "h": "Entfernen %1$s", "i": "Sprache:",
    }

    def table(self, literals):
        return m.translations(set(literals), self.english, {"de": self.german})["de"]

    def test_exact_match(self):
        self.assertEqual({"Play": "Abspielen"}, self.table(["Play", "Nowhere on the TV"]))

    def test_the_translation_most_keys_use_wins(self):
        self.assertEqual("Audio", self.table(["Audio"]).get("Audio", "Audio"))
        self.assertNotIn("Audio", self.table(["Audio"]))  # same as the English: nothing to write

    def test_loose_match_for_labels_only_keeping_the_ending(self):
        table = self.table(["Increase contrast", "Sign in.", "sign in", "Language"])
        self.assertEqual("Kontrast erhöhen", table["Increase contrast"])
        self.assertEqual("Anmelden.", table["Sign in."])
        self.assertEqual("Sprache:", table["Language"])
        self.assertNotIn("sign in", table)

    def test_format_specifiers_are_left_out(self):
        self.assertEqual({}, self.table(["Play %s", "Remove", "100%"]))

    def test_placeholders_take_the_tvs_string_arguments_as_at_signs(self):
        english = {"p": "Prefer %1$s", "s": "Skip %1$s and %2$s", "n": "%d episodes", "x": "%.1f GB"}
        german = {"p": "%1$s bevorzugen", "s": "%2$s und %1$s überspringen", "n": "%d Folgen", "x": "%.1f GB"}
        table = m.translations({"Prefer %@", "Skip %@ and %@", "%@ episodes", "%@ GB"}, english, {"de": german})["de"]
        self.assertEqual({"Prefer %@": "%1$@ bevorzugen", "Skip %@ and %@": "%2$@ und %1$@ überspringen", "%@ episodes": "%@ Folgen"}, table)

    def test_a_placeholder_translation_must_keep_the_arguments(self):
        table = m.translations({"Prefer %@"}, {"p": "Prefer %1$s"}, {"de": {"p": "Bevorzugen"}})["de"]
        self.assertEqual({}, table)


class StringsFileTest(unittest.TestCase):
    def test_escapes_and_sorts(self):
        self.assertEqual(
            '/* Generated by tvos/scripts/make_strings.py from the Android TV app\'s strings and tvos/strings. */\n\n'
            '"A \\"quote\\"" = "Line\\nbreak \\\\";\n"B" = "b";\n',
            m.strings_file({"B": "b", 'A "quote"': "Line\nbreak \\"}),
        )

    def test_every_android_language_folder_has_an_apple_code(self):
        res = m.RES
        folders = {f for f in os.listdir(res) if f.startswith("values-") and os.path.exists(os.path.join(res, f, "strings.xml"))}
        self.assertEqual(set(), folders - set(m.LPROJ))


class OwnTranslationsTest(unittest.TestCase):
    source = {"Remove %@?": "", "Couldn't load %@ from %@.": "", "Sleep timer": "", "Mark %1$@ and %1$@": ""}

    def load(self, german):
        with tempfile.TemporaryDirectory() as d:
            for name, table in [("source", self.source), ("de", german)]:
                with open(os.path.join(d, f"{name}.json"), "w", encoding="utf-8") as f:
                    json.dump(table, f, ensure_ascii=False)
            return m.own_translations(d)

    def test_loads_each_language_and_leaves_out_text_kept_in_english(self):
        german = {"Remove %@?": "%@ entfernen?", "Couldn't load %@ from %@.": "%2$@ konnte %1$@ nicht laden.",
                  "Sleep timer": "Sleep timer", "Mark %1$@ and %1$@": "%1$@ und %1$@ markieren"}
        self.assertEqual({"de": {"Remove %@?": "%@ entfernen?",
                                 "Couldn't load %@ from %@.": "%2$@ konnte %1$@ nicht laden.",
                                 "Mark %1$@ and %1$@": "%1$@ und %1$@ markieren"}}, self.load(german))

    def test_turns_down_bad_translations(self):
        for german in [{"Not listed": "Nicht da"}, {"Remove %@?": "Entfernen?"}, {"Remove %@?": "%@ %@ entfernen?"},
                       {"Sleep timer": "100% Schlaf"}, {"Couldn't load %@ from %@.": "%2$@ lädt %@ nicht."},
                       {"Couldn't load %@ from %@.": "%1$@ nicht geladen."}, {"Sleep timer": " "}]:
            with self.assertRaises(ValueError, msg=german):
                self.load(german)

    def test_the_android_translation_wins(self):
        merged = m.merge({"de": {"Play": "Abspielen"}}, {"de": {"Play": "Wiedergeben", "Sleep timer": "Sleep-Timer"}, "fr": {"Play": "Lire"}})
        self.assertEqual({"de": {"Play": "Abspielen", "Sleep timer": "Sleep-Timer"}, "fr": {"Play": "Lire"}}, merged)


class CheckedInStringsTest(unittest.TestCase):
    """tvos/strings itself: every language complete, every translation usable, no text the app lost."""

    def test_every_language_translates_all_of_source(self):
        with open(os.path.join(m.OWN, "source.json"), encoding="utf-8") as f:
            source = set(json.load(f))
        for lproj in m.LPROJ.values():
            with open(os.path.join(m.OWN, f"{lproj}.json"), encoding="utf-8") as f:
                self.assertEqual(source, set(json.load(f)), lproj)
        self.assertEqual(set(m.LPROJ.values()), set(m.own_translations()))

    def test_source_lists_only_text_the_app_still_has(self):
        with open(os.path.join(m.OWN, "source.json"), encoding="utf-8") as f:
            source = set(json.load(f))
        self.assertEqual(set(), source - m.app_literals())


if __name__ == "__main__":
    unittest.main()

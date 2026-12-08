import unittest
from update_translations import key, messages


class TranslationExtractionTest(unittest.TestCase):
    def test_extracts_declared_templates_and_nested_metadata_only(self):
        source = '''
            // UiText.text("comment")
            String descriptor = "Lnet/minecraft/Internal;method()V";
            settings.toggle("key", "Ranges", "Enabled", "Show the range.", false);
            UiText.message("Render %s ranges", UiText.message("Breeze"));
            UiText.component(active ? "Yes" : "No");
            String hidden = "Internal implementation warning";
        '''
        self.assertEqual(set(messages(source)), {
            "Enabled", "Show the range.", "Render %s ranges", "Breeze", "Yes", "No",
        })

    def test_keeps_punctuation_and_commas_inside_literals(self):
        source = 'UiText.message("%s (blocks, pixels)", function(1, nested(2, 3)));'
        self.assertEqual(list(messages(source)), ["%s (blocks, pixels)"])

    def test_hashes_utf16_code_units(self):
        self.assertEqual(key("😀"), "pocket.text..1b0d63")


if __name__ == "__main__":
    unittest.main()

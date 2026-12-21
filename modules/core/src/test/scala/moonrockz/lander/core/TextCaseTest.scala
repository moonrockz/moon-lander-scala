package moonrockz.lander.core

import kyo.test.*
import kyo.test.prop.*

class TextCaseTest extends Test[Any]:
  "Ascii folds A-Z and a-z without altering non-ASCII characters or allocating when already folded" in {
    val alreadyLower = "hello_world-123"
    assert(Ascii.lower(alreadyLower) eq alreadyLower)
    val alreadyUpper = "HELLO_WORLD-123"
    assert(Ascii.upper(alreadyUpper) eq alreadyUpper)

    assert(Ascii.lower("AcMe-I_Z09") == "acme-i_z09")
    assert(Ascii.upper("AcMe-i_z09") == "ACME-I_Z09")
    // Non-ASCII characters such as 'ß' or 'Ü' are preserved untouched without length expansion.
    assert(Ascii.upper("ß_port") == "ß_PORT")
    assert(Ascii.lower("API_SCHLÜSSEL") == "api_schlÜssel")
  }

  "UnicodeCase preserves full-string Unicode lowercasing including contextual Greek final sigma" in {
    val alreadyAscii = "acme_key_123"
    assert(UnicodeCase.lower(alreadyAscii) eq alreadyAscii)
    assert(UnicodeCase.lower("API_SCHLÜSSEL") == "api_schlüssel")
    assert(UnicodeCase.lower("ACME_CAFÉ") == "acme_café")
    assert(UnicodeCase.lower("Clé") == "clé")
    // Contextual Unicode SpecialCasing: Greek final sigma (U+03A3 -> U+03C2 at word end)
    assert(UnicodeCase.lower("ΚΩΔΙΚΌΣ") == "κωδικός")
    assert(UnicodeCase.lower("ΣΊΓΜΑ") == "σίγμα")
  }
end TextCaseTest

class TextCaseLaws extends PropertyTest[Any]:
  "Ascii.lower and Ascii.upper are idempotent and preserve string length" - forAll(Gen.string) {
    text =>
      val lo = Ascii.lower(text)
      val hi = Ascii.upper(text)
      assert(lo.length == text.length && hi.length == text.length)
      assert(Ascii.lower(lo) == lo && Ascii.upper(hi) == hi)
  }

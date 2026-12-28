package moonrockz.lander.openrpc

import kyo.Result
import kyo.test.*
import kyo.test.prop.*

class OpenRpcLaws extends PropertyTest[Any]:
  private def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  private val safeChars: Vector[Char] =
    Vector('a', 'b', 'Z', '0', '9', '/', '~', '-', '_', '.', ' ')

  private def intRange(maxExclusive: Int): Gen[Int] =
    Gen.int.map(i => (i & 0x7fffffff) % maxExclusive)

  private val tokenGen: Gen[String] =
    for
      len <- intRange(9)
      chars <- Gen.list(Gen.oneOf(safeChars*))
    yield chars.take(len).mkString

  private val pointerTokensGen: Gen[Vector[String]] =
    for
      n <- intRange(6)
      toks <- Gen.list(tokenGen)
    yield toks.take(n).toVector

  private val decimalTokenGen: Gen[String] =
    for
      neg <- Gen.boolean
      intPart <- intRange(1000000)
      hasFrac <- Gen.boolean
      fracPart <- intRange(10000)
      hasExp <- Gen.boolean
      expSign <- Gen.oneOf("", "+", "-")
      expVal <- intRange(21)
    yield
      val sign = if neg then "-" else ""
      val frac = if hasFrac then s".$fracPart" else ""
      val exp = if hasExp then s"e$expSign$expVal" else ""
      s"$sign$intPart$frac$exp"

  "R161 JsonNumber numericCompare is reflexive, antisymmetric, and consistent with numericEqual" -
    forAll(decimalTokenGen, decimalTokenGen) { (aRaw, bRaw) =>
      val a = ok(JsonNumber.parse(aRaw))
      val b = ok(JsonNumber.parse(bRaw))
      assert(a.numericCompare(a) == 0)
      assert(a.numericEqual(a))
      val ab = a.numericCompare(b)
      val ba = b.numericCompare(a)
      assert(Integer.signum(ab) == -Integer.signum(ba))
      assert((ab == 0) == a.numericEqual(b))
      assert((a.numericKey == b.numericKey) == a.numericEqual(b))
    }

  "R166 JsonPointer render and parse are exact inverses for arbitrary tokens including ~ and /" -
    forAll(pointerTokensGen) { tokens =>
      val ptr = ok(JsonPointer.fromTokens(tokens))
      val rendered = ptr.render
      val reparsed = ok(JsonPointer.parse(rendered))
      assert(reparsed == ptr)
      assert(reparsed.tokens == tokens)
    }

  "R163 ExactJson canonical write is idempotent and preserves exact number tokens" -
    forAll(decimalTokenGen, tokenGen, tokenGen) { (numRaw, k1, k2) =>
      val keyA = "a_" + k1
      val keyB = "b_" + k2
      val num = ok(JsonNumber.parse(numRaw))
      val obj = ok(JsonValue.obj(keyB -> JsonValue.Num(num), keyA -> JsonValue.Str(k1)))
      val w1 = ok(ExactJson.write(obj, WriteFormat.Canonical))
      val cst = ok(ExactJson.parse(w1))
      assert(cst.reproduce == w1)
      val lowered = ok(cst.lower())
      val w2 = ok(ExactJson.write(lowered, WriteFormat.Canonical))
      assert(w1 == w2)
      assert(lowered.get(keyB).contains(JsonValue.Num(num)))
    }

  "R160 DocumentVersion accepts 1.3.2 and non-leading-zero 1.4.x only" -
    forAll(intRange(501)) { patch =>
      val v = ok(DocumentVersion.parse(s"1.4.$patch"))
      assert(v.is14x && !v.isLegacy132 && v.value == s"1.4.$patch")
      if patch > 0 then assert(DocumentVersion.parse(s"1.4.0$patch").isFailure)
    }
end OpenRpcLaws

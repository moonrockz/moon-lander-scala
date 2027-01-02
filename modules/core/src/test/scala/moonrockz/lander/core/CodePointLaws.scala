package moonrockz.lander.core

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import scala.compiletime.testing.typeChecks

class CodePointLaws extends PropertyTest[Any]:
  "R644 a code point is a number of Unicode, and its text holds only it" - forAll(Gen.int) { seed =>
    val number = seed % 0x120000
    CodePoint.from(number) match
      case Result.Success(found) =>
        assert(number >= 0 && number <= 0x10ffff && found.value == number)
        assert(CodePoint.all(found.text).toVector == Vector(found))
      case Result.Failure(error) =>
        assert((number < 0 || number > 0x10ffff) && error == CodePoint.OutOfRange(number))
      case Result.Panic(error) => throw error
  }

  "R644 the code points of a text give the text back" - forAll(Gen.int) { seed =>
    val random = new scala.util.Random(seed)
    val units = Vector(0x61, 0x200d, 0xd83d, 0xde00, 0xffff)
    val text = Vector.fill(random.nextInt(8))(units(random.nextInt(units.size)).toChar).mkString
    assert(CodePoint.all(text).map(_.text).mkString == text)
  }
end CodePointLaws

class CodePointTest extends Test[Any]:
  "R644 the edges of Unicode" in {
    assert(List(0, 0x10ffff).forall(CodePoint.from(_).isSuccess))
    assert(List(-1, 0x110000).forall(CodePoint.from(_).isFailure))
    assert(
      CodePoint.OutOfRange(-1).message ==
        "Invalid code point -1: a code point is in the range 0 to 1114111"
    )
  }

  "R644 a number is no code point" in
    assert(!typeChecks("val point: moonrockz.lander.core.CodePoint = -1"))

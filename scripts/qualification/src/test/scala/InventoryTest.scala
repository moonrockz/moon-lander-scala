package moonrockz.qualification

import java.nio.file.Files
import kyo.Result
import kyo.test.*
import scala.util.Try

class InventoryTest extends Test[Any]:
  import Inventory.*
  "R65 reject altered sources even at equal counts" in {
    val text = Files.readString(IO.base.resolve("inventory.tsv"))
    val rows = reviewed()
    assert(rows.size == 214)
    assert(parse(text.replace(pin, "0" * 40)) == Result.fail(Invalid.Pin))
    assert(parse(text.replace(rows.head.blob, "")) == Result.fail(Invalid.Malformed))
    assert(parse(text.replace(rows.head.id.title, "renamed")) == Result.fail(Invalid.Drift))
    assert(parse(text + text.linesIterator.toList.last) == Result.fail(Invalid.Duplicate))
    assert(parse(text.linesIterator.toList.init.mkString("\n")) == Result.fail(Invalid.Missing))
    assert(Try(extract("logging", "0" * 40, "### Requirement: Same\n" * 2)).isFailure)
    IO.temporary { dir =>
      IO.exec(dir, "git", "init", "--quiet")
      assert(Try(check(dir)).isFailure)
    }
  }
end InventoryTest

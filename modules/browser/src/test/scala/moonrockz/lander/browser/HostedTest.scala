package moonrockz.lander.browser

import kyo.test.*

class HostedTest extends Test[Any]:
  "R53 a manifest must be valid before making a request" in {
    val files = Vector("acme.toml")
    List(
      "https://example.com",
      "ftp://example.com/",
      "https://user@example.com/",
      "https://example.com/?/",
      "https://example.com/#/",
      "/not/absolute/"
    ).foreach { base =>
      assert(Hosted.create("/work", base, files).isFailure)
    }
    val url = "https://example.com/"
    assert(Hosted.create("/work", url, files, version = 2).isFailure)
    assert(Hosted.create("/work", url, Vector("https://private/")).isFailure)
    assert(Hosted.create("/work", url, Vector("a %2e.toml"), Vector("empty")).isSuccess)
  }
end HostedTest

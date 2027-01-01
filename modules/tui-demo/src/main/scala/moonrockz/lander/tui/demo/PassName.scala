package moonrockz.lander.tui.demo

import kyo.Result

/** A nonblank downlink name. Keep the operator's spacing when saving edits. */
opaque type PassName = String

object PassName:
  case object Blank

  def parse(text: String): Result[Blank.type, PassName] =
    if text == null || text.isBlank then Result.fail(Blank)
    else Result.succeed(text)

  /** The fixed station cases all have nonblank identifiers. */
  def fromStation(station: Gallery.Station): PassName = station.toString

  extension (name: PassName) def value: String = name

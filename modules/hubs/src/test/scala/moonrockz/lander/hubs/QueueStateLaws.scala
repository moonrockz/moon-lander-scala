package moonrockz.lander.hubs

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.hubs.HubRuntime.{QueueState, Taken}
import moonrockz.lander.signalr.*

/** Laws of the pure outgoing queue of a hub session (`R119`): the order of the frames, and what a
  * read says about them.
  */
class QueueStateLaws extends PropertyTest[Any]:

  private enum Lane derives CanEqual:
    case Reply, Stream, Hub

  private val genLane: Gen[Lane] = Gen.oneOf(Lane.Reply, Lane.Stream, Lane.Hub)

  private def frame(index: Int): HubFrame =
    HubMessage.Close(Some(index.toString), allowReconnect = false).toFrame

  private def add(queue: QueueState, lane: Lane, index: Int): QueueState =
    lane match
      case Lane.Reply => queue.reply(frame(index))
      case Lane.Stream => queue.endStream(frame(index))
      case Lane.Hub => queue.offerSends(Vector(frame(index)), Int.MaxValue)._1

  private def drain(queue: QueueState): (Vector[Taken], Taken) =
    val (next, taken) = queue.take
    taken match
      case Taken.Empty | Taken.Ended => (Vector.empty, taken)
      case _ =>
        val (rest, last) = drain(next)
        (taken +: rest, last)

  /** Replies first, then the stream frames, then the messages of the hub, each in its order. */
  private def expected(lanes: Seq[Lane]): Vector[Taken] =
    def of(lane: Lane) = lanes.zipWithIndex.collect { case (`lane`, index) =>
      frame(index)
    }.toVector
    of(Lane.Reply).map(Taken.Message(_)) ++
      of(Lane.Stream).map(Taken.OfStream(_)) ++
      of(Lane.Hub).map(Taken.Message(_))

  "R119 a drained queue gives each frame once, in the order of its lane" -
    forAll(Gen.list(genLane)) { lanes =>
      val queue =
        lanes.zipWithIndex.foldLeft(QueueState.Empty)((q, step) => add(q, step._1, step._2))
      assert(drain(queue) == (expected(lanes), Taken.Empty))
    }

  "R119 a closed queue still gives the frames it held, takes no more, and then ends" -
    forAll(Gen.list(genLane), genLane) { (lanes, late) =>
      val queue =
        lanes.zipWithIndex.foldLeft(QueueState.Empty)((q, step) => add(q, step._1, step._2))
      assert(drain(add(queue.close, late, lanes.size)) == (expected(lanes), Taken.Ended))
    }
end QueueStateLaws

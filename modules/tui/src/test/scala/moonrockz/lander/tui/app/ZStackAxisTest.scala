package moonrockz.lander.tui.app

import kyo.test.*
import moonrockz.lander.tui.{View as _, *}
import scala.compiletime.testing.typeChecks

class ZStackAxisTest extends Test[Any]:
  "JDev.inspect R58 View.resolveLayerExtent preserves typed Columns/Rows and rejects cross-axis, swapped, or plain-Int calls at compile time" in {
    val wSpec = AxisSpec[Columns](Some(Sizing.Fill(Weight.one)), None, Some(Columns(6)))
    val resolvedW: Columns = View.resolveLayerExtent(
      wSpec,
      View.LayerAvailable(Columns(20)),
      View.LayerIntrinsic(Columns(4))
    )
    assert(resolvedW == Columns(6))

    val p50 = Percent.parse(50).toOption.get
    val hSpec = AxisSpec[Rows](Some(Sizing.Percent(p50)), Some(Rows(2)), Some(Rows(8)))
    val resolvedH: Rows = View.resolveLayerExtent(
      hSpec,
      View.LayerAvailable(Rows(10)),
      View.LayerIntrinsic(Rows(1))
    )
    assert(resolvedH == Rows(5))

    assert(
      typeChecks(
        """
        val s = AxisSpec[Columns](Some(Sizing.Fill(Weight.one)), None, Some(Columns(6)))
        val _: Columns = View.resolveLayerExtent(
          s,
          View.LayerAvailable(Columns(20)),
          View.LayerIntrinsic(Columns(4))
        )
        val r = AxisSpec[Rows](Some(Sizing.Fixed(Rows(3))), None, None)
        val _: Rows = View.resolveLayerExtent(
          r,
          View.LayerAvailable(Rows(10)),
          View.LayerIntrinsic(Rows(1))
        )
        """
      )
    )
    assert(
      !typeChecks(
        """
        val s = AxisSpec[Columns]()
        View.resolveLayerExtent(
          s,
          View.LayerAvailable(Rows(10)),
          View.LayerIntrinsic(Rows(5))
        )
        """
      )
    )
    assert(
      !typeChecks(
        """
        val s = AxisSpec[Columns]()
        View.resolveLayerExtent(
          s,
          View.LayerIntrinsic(Columns(5)),
          View.LayerAvailable(Columns(10))
        )
        """
      )
    )
    assert(
      !typeChecks(
        """
        val s = AxisSpec[Int]()
        View.resolveLayerExtent(
          s,
          View.LayerAvailable(10),
          View.LayerIntrinsic(5)
        )
        """
      )
    )
  }
end ZStackAxisTest

package moonrockz.lander.tui

/** Positive flex weight (`>= 1`) for proportional space distribution. */
opaque type Weight = Int

object Weight:
  val one: Weight = 1
  val two: Weight = 2
  val three: Weight = 3

  def parse(n: Int): Either[String, Weight] =
    Either.cond(n >= 1, n, "expected weight >= 1")

  extension (weight: Weight) def value: Int = weight

/** Percentage (`0..100`) of a container's available extent along an axis. */
opaque type Percent = Int

object Percent:
  val zero: Percent = 0
  val full: Percent = 100

  def parse(n: Int): Either[String, Percent] =
    Either.cond(n >= 0 && n <= 100, n, "expected percent between 0 and 100")

  extension (percent: Percent)
    def value: Int = percent
    def ofColumns(total: Columns): Columns =
      Columns(((total.count.toLong * percent) / 100L).toInt)
    def ofRows(total: Rows): Rows =
      Rows(((total.count.toLong * percent) / 100L).toInt)

/** Sizing policy along one layout axis. */
enum Sizing[+D]:
  case Fixed(size: D)
  case Fill(weight: Weight = Weight.one)
  case Percent(value: moonrockz.lander.tui.Percent)
  case Fit

/** Padding insets around a child view, using distinct column and row types. */
final case class Insets(
    top: Rows = Rows(0),
    right: Columns = Columns(0),
    bottom: Rows = Rows(0),
    left: Columns = Columns(0)
)

object Insets:
  val none: Insets = Insets()

  def symmetric(horizontal: Columns = Columns(0), vertical: Rows = Rows(0)): Insets =
    Insets(top = vertical, right = horizontal, bottom = vertical, left = horizontal)

  def horizontal(columns: Columns): Insets = symmetric(horizontal = columns)
  def vertical(rows: Rows): Insets = symmetric(vertical = rows)

/** Main-axis distribution of leftover space in a stack. */
enum Justify:
  case Start, Center, End, SpaceBetween, SpaceAround, SpaceEvenly

/** Cross-axis alignment of children inside a stack. */
enum CrossAlign:
  case Stretch, Start, Center, End

/** Vertical alignment inside an assigned box. */
enum VerticalAlignment:
  case Top, Middle, Bottom

/** Overflow-safe CSS Flexbox §9.7 water-filling solver for one axis. */
private[tui] object FlexSolver:
  private[tui] object Types:
    /** Non-negative cell extent along a single solved axis. */
    opaque type Extent = Long
    object Extent:
      val zero: Extent = 0L
      def apply(cells: Int): Extent = cells.toLong.max(0L)
      def fromLong(cells: Long): Extent = cells.max(0L)
      def fromColumns(columns: Columns): Extent = columns.count.toLong
      def fromRows(rows: Rows): Extent = rows.count.toLong
      extension (e: Extent)
        def cells: Long = e
        def toInt: Int = e.min(Int.MaxValue.toLong).toInt

    /** Non-negative cell offset along a single solved axis. */
    opaque type Offset = Int
    object Offset:
      val zero: Offset = 0
      def apply(position: Int): Offset = position.max(0)
      extension (o: Offset) def cells: Int = o

    /** Non-negative gap between adjacent siblings. */
    opaque type Gap = Int
    object Gap:
      val zero: Gap = 0
      def apply(cells: Int): Gap = cells.max(0)
      def fromColumns(columns: Columns): Gap = columns.count
      def fromRows(rows: Rows): Gap = rows.count
      extension (g: Gap) def cells: Int = g

    /** Non-negative item count along an axis. */
    opaque type ItemCount = Int
    object ItemCount:
      def apply(count: Int): ItemCount = count.max(0)
      extension (c: ItemCount) def value: Int = c
  end Types

  export Types.{Extent, Offset, Gap, ItemCount}

  final case class Bounds(min: Extent = Extent.zero, max: Option[Extent] = None):
    def clamp(value: Extent): Extent =
      val upper = max.map(m => if m.cells > min.cells then m else min)
      val capped = upper.fold(value)(u => if value.cells < u.cells then value else u)
      if capped.cells > min.cells then capped else min

  enum Spec:
    case Exact(target: Extent, bounds: Bounds)
    case Flexible(weight: Weight, bounds: Bounds)

  final case class Placement(offset: Offset, extent: Extent)

  /** Collapse decorative gaps smoothly when `total < count + (count - 1) * gap`. */
  def effectiveGap(total: Extent, count: ItemCount, requestedGap: Gap): Gap =
    val n = count.value
    if n <= 1 || requestedGap.cells <= 0 then Gap.zero
    else
      Gap(
        requestedGap.cells.toLong
          .min((total.cells - n.toLong).max(0L) / (n - 1).toLong)
          .toInt
      )

  private def distributeProportional(
      budget: Extent,
      indices: Vector[Int],
      weights: Int => BigInt,
      allocated: Array[Long]
  ): Unit =
    if budget.cells <= 0L || indices.isEmpty then return
    val totalWeight = indices.foldLeft(BigInt(0))((acc, i) => acc + weights(i))
    if totalWeight <= 0 then return
    val budgetBig = BigInt(budget.cells)
    val floors = new Array[Long](indices.size)
    val remainders = new Array[BigInt](indices.size)
    var sum = 0L
    var k = 0
    while k < indices.size do
      val num = budgetBig * weights(indices(k))
      val q = (num / totalWeight).toLong
      val r = num % totalWeight
      floors(k) = q
      remainders(k) = r
      sum += q
      k += 1
    val extra = (budget.cells - sum).toInt
    if extra > 0 then
      val order = indices.indices.sortWith((a, b) =>
        val cmp = remainders(a).compare(remainders(b))
        if cmp != 0 then cmp > 0 else a < b
      )
      var e = 0
      while e < extra && e < order.size do
        floors(order(e)) += 1L
        e += 1
    k = 0
    while k < indices.size do
      allocated(indices(k)) = floors(k)
      k += 1
  end distributeProportional

  def distribute(
      total: Extent,
      requestedGap: Gap,
      justify: Justify,
      specs: Vector[Spec]
  ): Vector[Placement] =
    val n = specs.size
    if n == 0 then return Vector.empty
    if total.cells <= 0L then return Vector.fill(n)(Placement(Offset.zero, Extent.zero))

    val gap = effectiveGap(total, ItemCount(n), requestedGap)
    val avail: Long = (total.cells - (n - 1).toLong * gap.cells.toLong).max(0L)
    val allocated = new Array[Long](n)
    var remaining = avail

    val flexIndices = Vector.newBuilder[Int]
    var i = 0
    while i < n do
      specs(i) match
        case Spec.Exact(target, bounds) =>
          val cells = bounds.clamp(target).cells.min(remaining).max(0L)
          allocated(i) = cells
          remaining -= cells
        case Spec.Flexible(_, _) =>
          flexIndices += i
      i += 1

    val active = flexIndices.result()
    if active.nonEmpty && remaining > 0L then
      def flexWeight(idx: Int): Weight = specs(idx) match
        case Spec.Flexible(w, _) => w
        case Spec.Exact(_, _) => Weight.one

      def flexBounds(idx: Int): Bounds = specs(idx) match
        case Spec.Flexible(_, b) => b
        case Spec.Exact(_, b) => b

      val minSum = active.foldLeft(BigInt(0))((acc, idx) => acc + BigInt(flexBounds(idx).min.cells))
      if minSum > BigInt(remaining) then
        distributeProportional(
          Extent.fromLong(remaining),
          active,
          idx => BigInt(flexBounds(idx).min.cells),
          allocated
        )
      else
        val frozen = new Array[Boolean](n)
        var remFree = remaining
        var done = false
        while !done do
          val unfrozen = active.filterNot(frozen)
          if unfrozen.isEmpty || remFree <= 0L then done = true
          else
            val totalW =
              unfrozen.foldLeft(BigInt(0))((acc, idx) => acc + BigInt(flexWeight(idx).value))
            val remBig = BigInt(remFree)
            val minViolators = Vector.newBuilder[Int]
            val maxViolators = Vector.newBuilder[Int]
            var discrepancy = BigInt(0)

            var u = 0
            while u < unfrozen.size do
              val idx = unfrozen(u)
              val w = BigInt(flexWeight(idx).value)
              val b = flexBounds(idx)
              val num = remBig * w
              val minScaled = BigInt(b.min.cells) * totalW
              val maxOpt = b.max.map(m => m.cells.max(b.min.cells))
              if num < minScaled then
                minViolators += idx
                discrepancy += (minScaled - num)
              else if maxOpt.exists(m => num > BigInt(m) * totalW) then
                maxViolators += idx
                discrepancy += (BigInt(maxOpt.get) * totalW - num)
              u += 1

            val mins = minViolators.result()
            val maxs = maxViolators.result()
            if mins.isEmpty && maxs.isEmpty then
              distributeProportional(
                Extent.fromLong(remFree),
                unfrozen,
                idx => BigInt(flexWeight(idx).value),
                allocated
              )
              done = true
            else
              val freezeMin = discrepancy >= 0
              val freezeMax = discrepancy <= 0
              if freezeMin then
                mins.foreach { idx =>
                  val v = flexBounds(idx).min.cells.min(remFree)
                  allocated(idx) = v
                  remFree = (remFree - v).max(0L)
                  frozen(idx) = true
                }
              if freezeMax then
                maxs.foreach { idx =>
                  val b = flexBounds(idx)
                  val v = b.max.get.cells.max(b.min.cells).min(remFree)
                  allocated(idx) = v
                  remFree = (remFree - v).max(0L)
                  frozen(idx) = true
                }
            end if
          end if
        end while
      end if
    end if

    val usedMain = allocated.sum + (n - 1).toLong * gap.cells.toLong
    val leftover = (total.cells - usedMain).max(0L)
    val extraGaps = new Array[Long]((n - 1).max(0))
    var leading = 0L

    justify match
      case Justify.Start => ()
      case Justify.End => leading = leftover
      case Justify.Center => leading = leftover / 2L
      case Justify.SpaceBetween =>
        if n > 1 then
          val base = leftover / (n - 1).toLong
          val rem = (leftover % (n - 1).toLong).toInt
          var g = 0
          while g < n - 1 do
            extraGaps(g) = base + (if g < rem then 1L else 0L)
            g += 1
      case Justify.SpaceEvenly =>
        val slots = (n + 1).toLong
        val base = leftover / slots
        val rem = (leftover % slots).toInt
        leading = base + (if rem > 0 then 1L else 0L)
        var g = 0
        while g < n - 1 do
          extraGaps(g) = base + (if g + 1 < rem then 1L else 0L)
          g += 1
      case Justify.SpaceAround =>
        val base = leftover / n.toLong
        val rem = (leftover % n.toLong).toInt
        val before = new Array[Long](n)
        val after = new Array[Long](n)
        var k = 0
        while k < n do
          val share = base + (if k < rem then 1L else 0L)
          before(k) = share / 2L
          after(k) = share - before(k)
          k += 1
        leading = before(0)
        var g = 0
        while g < n - 1 do
          extraGaps(g) = after(g) + before(g + 1)
          g += 1
    end match

    val placements = Vector.newBuilder[Placement]
    var pos = leading
    var k = 0
    while k < n do
      val ext = allocated(k).min((total.cells - pos).max(0L))
      placements += Placement(Offset(pos.min(Int.MaxValue.toLong).toInt), Extent.fromLong(ext))
      pos += ext
      if k < n - 1 then pos += gap.cells.toLong + extraGaps(k)
      k += 1
    placements.result()
  end distribute
end FlexSolver

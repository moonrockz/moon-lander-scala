package moonrockz.lander.tui.demo

import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

/** No file system or processes. The caller owns all simulated changes. */
object Review:
  enum File(val path: String):
    case Config extends File("src/Config.scala")
    case Readme extends File("README.md")
    case Test extends File("test/ConfigTest.scala")
    case Tasks extends File("tasks.toml")

    def patch: Document =
      val (before, after) = this match
        case Config => ("val workers = 1", "val workers = 4")
        case Readme => ("Run locally", "Run the workspace")
        case Test => ("assert(workers == 1)", "assert(workers == 4)")
        case Tasks => ("parallel = false", "parallel = true")
      Document.patch(
        Vector(
          s"--- a/$path",
          s"+++ b/$path",
          "@@ -4,3 +4,3 @@",
          " setup",
          "-" + before,
          "+" + after,
          " ready",
          "@@ -28,2 +28,3 @@",
          " notes",
          "+A longer example that extends beyond the edge of a small preview. Pan to see this end.",
          " finish"
        )
      )
    end patch
  end File

  enum Tab:
    case Files, Staged

  enum Prompt:
    case Filter, Find

  enum Layer:
    case Browse
    case Editing(prompt: Prompt, input: Input)
    case Confirm(file: File)
    case Help(doc: Document)

  final case class State(
      preferred: Option[File] = None,
      query: String = "",
      staged: Set[File] = Set.empty,
      tab: Tab = Tab.Files,
      previews: Map[File, Document] = Map.empty,
      history: Vector[Line] = Vector(Line.plain("Simulated review ready", Tone.Hint)),
      back: Rows = Rows(0),
      layer: Layer = Layer.Browse,
      mode: Workspace.Mode = Workspace.Mode.Split,
      width: Columns = Columns(32)
  ):
    lazy val files: Picker[File, File] =
      val items = File.values.toVector.filter(file => tab == Tab.Files || staged(file))
      val visible = Picker(items)(identity, _.path).filter(query)
      preferred.fold(visible)(visible.select)

    def preview: Document = files.current.fold(Document(Vector(Line.plain("No file selected"))))(
      file => previews.getOrElse(file, file.patch)
    )
  end State

  enum Msg:
    case Jump(target: Id)
    case Select(file: Option[File])
    case Page(tab: Tab)
    case Scroll(doc: Document)
    case History(back: Rows)
    case Show(layer: Layer)
    case Edit(prompt: Prompt)
    case Submit(prompt: Prompt, text: String)
    case Toggle, Accept, Zoom, Wider, Narrower, Help, Quit

  import Msg.*
  private val files = Id("files")
  private val activity = Id("activity")
  val preview = Id("preview")
  private val dismiss = Show(Layer.Browse)
  private val common = Vector(
    Shortcut(Key.Text('?'), "help", Help),
    Shortcut(Key.Text('q'), "quit", Quit),
    Shortcut(Key.Text('/'), "filter", Edit(Prompt.Filter)),
    Shortcut(Key.Text(' '), "stage", Toggle),
    Shortcut(Key.Text('z'), "zoom", Zoom),
    Shortcut(Key.Text('1'), "files", Jump(files)),
    Shortcut(Key.Text('2'), "activity", Jump(activity)),
    Shortcut(Key.Text('3'), "preview", Jump(preview)),
    Shortcut(Key.Text('+'), "wider", Wider),
    Shortcut(Key.Text('-'), "narrower", Narrower),
    Shortcut(Key.Escape, "files", Jump(files))
  )
  private val find = Shortcut(Key.Text('/'), "find in patch", Edit(Prompt.Find))
  private val help = Document(
    common.map(_.hint) ++ Vector(
      Line.plain("Tab / Shift-Tab   cycle panels"),
      Line.plain("Enter   open selection"),
      Line.plain("j/k or arrows   move"),
      Line.plain("[ / ]   file tabs or patch hunks"),
      Line.plain("Home / End   first or last"),
      Line.plain("PgUp / PgDn   move one page"),
      Line.plain("h/l or arrows   pan patch"),
      find.hint,
      Line.plain("n / N   next / previous match"),
      Line.plain("Esc   close this help")
    )
  )

  private def update(state: State, msg: Msg): Action[State] =
    def scroll(doc: Document) = state.files.current.fold(state) { file =>
      state.copy(previews = state.previews.updated(file, doc))
    }
    msg match
      case Jump(target) => Action.Focus(state, target)
      case Quit => Action.Exit(state)
      case other =>
        Action.Continue(other match
          case Show(layer) => state.copy(layer = layer)
          case Select(next) => state.copy(preferred = next)
          case Page(tab) => state.copy(tab = tab)
          case Scroll(doc) => scroll(doc)
          case History(back) => state.copy(back = back)
          case Edit(prompt) =>
            val text = prompt match
              case Prompt.Filter => state.files.query
              case Prompt.Find => state.preview.query
            state.copy(layer = Layer.Editing(prompt, Input(text)))
          case Submit(Prompt.Filter, text) =>
            state.copy(query = text, layer = Layer.Browse)
          case Submit(Prompt.Find, text) =>
            scroll(state.preview.find(text)).copy(layer = Layer.Browse)
          case Toggle =>
            state.files.current.fold(state)(file => state.copy(layer = Layer.Confirm(file)))
          case Accept =>
            state.layer match
              case Layer.Confirm(file) =>
                val (marks, verb) = if state.staged(file) then (state.staged - file, "Unstaged")
                else (state.staged + file, "Staged")
                state.copy(
                  staged = marks,
                  layer = Layer.Browse,
                  back = Rows(0),
                  history = state.history :+ Line.plain(s"$verb ${file.path}", Tone.Success)
                )
              case _ => state
          case Zoom =>
            state.copy(mode = if state.mode == Workspace.Mode.Zoom then Workspace.Mode.Split
            else Workspace.Mode.Zoom)
          case Wider => state.copy(width = Columns((state.width.count + 4).min(80)))
          case Narrower => state.copy(width = Columns((state.width.count - 4).max(16)))
          case Help => state.copy(layer = Layer.Help(help))
          case _ => state)
    end match
  end update

  private def draw(state: State): View[Msg] = View.responsive { size =>
    val listing = Kit.tabs[Tab, Msg](files, Tab.values.toVector, state.tab)(
      _.toString,
      Page.apply,
      _ =>
        Kit.list[File, File, Msg](files, state.files)(
          file =>
            if state.staged(file) then Line.plain("S " + file.path, Tone.Success)
            else Line.plain("M " + file.path),
          next => Select(next.current),
          _ => Jump(preview)
        )
    )
    val query = if state.query.isEmpty then "" else s" /${state.query}"
    val side = Vector(
      listing.panel(s"1 Changes$query"),
      Kit.log(activity, state.history, state.back)(History.apply).panel("2 Activity")
    )
    val doc = state.preview
    val title = state.files.current.fold("3 Preview")(f => s"3 ${f.path}")
    val search =
      if doc.query.isEmpty then "" else if doc.hasMatch then s" /${doc.query}" else " No matches"
    val right = Kit.viewer(preview, doc)(Scroll.apply).shortcuts(find).panel(title + search)
    val body = Workspace(side, right, state.width, state.mode)
    val base = if size.rows.count < 3 then body
    else
      View.column(
        body.withHints(common*),
        View.text(
          s"SIMULATION   ${state.staged.size} staged   Tab switch    [ ] tabs / hunks",
          Tone.Heading
        )
      )
    state.layer match
      case Layer.Browse => base
      case Layer.Editing(prompt, input) =>
        val field = Kit.input[Msg](Id("query"), input)(
          next => Show(Layer.Editing(prompt, next)),
          text => Submit(prompt, text),
          dismiss
        )
        base.overlay(field.panel(prompt.toString), Viewport(Columns(54), Rows(3)))
      case Layer.Confirm(file) =>
        val verb = if state.staged(file) then "Unstage" else "Stage"
        base.overlay(
          Kit.dialog(
            Id("confirm"),
            "Simulation",
            Block.line(s"$verb ${file.path}?"),
            Accept,
            dismiss
          ),
          Viewport(Columns(46), Rows(4))
        )
      case Layer.Help(document) =>
        val keys = Kit
          .viewer[Msg](Id("help"), document)(next => Show(Layer.Help(next)))
          .shortcuts(
            Shortcut(Key.Escape, "close", dismiss),
            Shortcut(Key.Text('?'), "close", dismiss)
          )
        base.overlay(keys.panel("Keys - Esc close"), Viewport(Columns(50), Rows(24)))
    end match
  }

  val app: App[State, Msg] = App(
    State(),
    update,
    draw,
    _ => true,
    state =>
      Block.line("Simulated review") ++ Block(File.values.toVector.map { file =>
        Line.plain((if state.staged(file) then "S " else "M ") + file.path)
      }),
    (_, key) => common.find(_.key == key).map(_.message)
  )
end Review

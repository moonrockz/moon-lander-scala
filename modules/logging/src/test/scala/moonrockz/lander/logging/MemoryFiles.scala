package moonrockz.lander.logging

import kyo.{AtomicRef, Async, Result, Sync, <}

/** The kind of an entry of the in-memory file system. */
enum MemoryKind:
  case Regular, Folder, Link

/** One entry of the in-memory file system: its kind and its text. */
final case class MemoryEntry(kind: MemoryKind, content: String)

/** The entries of the in-memory file system by path, the failures that a test asks for, and the
  * steps that the writer called.
  *
  * @param failListing
  *   the error text of the listing with this number, where the first listing has the number 1
  * @param writeBudget
  *   the characters that writes can still add before the disk is full
  * @param calls
  *   each step of the port that the writer called, in order, with the name that it used
  * @param failTail
  *   the error text of the read of the end of the file with this name
  */
final case class MemoryState(
    entries: Map[String, MemoryEntry] = Map.empty,
    failMkdir: Option[String] = None,
    failOpen: Map[String, String] = Map.empty,
    failRemove: Map[String, String] = Map.empty,
    failListing: Map[Int, String] = Map.empty,
    failClose: Map[String, String] = Map.empty,
    writeBudget: Option[Int] = None,
    writeCalls: Int = 0,
    listings: Int = 0,
    calls: Vector[String] = Vector.empty,
    failTail: Map[String, String] = Map.empty
):
  def add(path: String, kind: MemoryKind, text: String = ""): MemoryState =
    copy(entries = entries.updated(path, MemoryEntry(kind, text)))

  def called(step: String): MemoryState = copy(calls = calls :+ step)
end MemoryState

/** An in-memory file system for the file writer, with failures on request, as `FakeFs` of the
  * pinned `files_wbtest.mbt`. A directory is a path text with `/` separators. As on Node.js, the
  * marker file is the ownership: `takeOwnership` fails when the marker exists, and the release
  * deletes it.
  */
final class MemoryFiles private (ref: AtomicRef[MemoryState]):
  import MemoryFiles.baseName

  def state: MemoryState < Sync = ref.get

  def update(change: MemoryState => MemoryState): Unit < Sync = ref.updateAndGet(change).unit

  def add(path: String, kind: MemoryKind, text: String = ""): Unit < Sync =
    update(_.add(path, kind, text))

  /** The text of the entry at `path`, or none when there is no entry. */
  def text(path: String): Option[String] < Sync = ref.get.map(_.entries.get(path).map(_.content))

  /** The names of the entries of `directory`, in the order of their characters. */
  def names(directory: String): Vector[String] < Sync =
    ref.get.map(state => MemoryFiles.names(state, directory))

  /** The steps that the writer called, in order. */
  def calls: Vector[String] < Sync = ref.get.map(_.calls)

  /** Run `change` on the state and give its answer. */
  private def step[A](change: MemoryState => (MemoryState, A)): A < Sync =
    ref.get.map { before =>
      val (after, answer) = change(before)
      ref.compareAndSet(before, after).map(swapped => if swapped then answer else step(change))
    }

  private def remove(state: MemoryState, path: String): (MemoryState, Result[String, Unit]) =
    state.failRemove.get(baseName(path)) match
      case Some(detail) => (state, Result.fail(detail))
      case None =>
        if state.entries.contains(path) then
          (state.copy(entries = state.entries - path), Result.succeed(()))
        else (state, Result.fail("ENOENT"))

  private def openFile(path: String): OpenFile = new OpenFile:
    def write(text: String): Result[String, Unit] < Async = step { before =>
      val state = before.called(s"write ${baseName(path)}").copy(writeCalls = before.writeCalls + 1)
      val entry = state.entries.getOrElse(path, MemoryEntry(MemoryKind.Regular, ""))
      def appended(more: String) =
        state.entries.updated(path, entry.copy(content = entry.content + more))
      state.writeBudget match
        case Some(budget) if budget < text.length =>
          (
            state.copy(entries = appended(text.take(budget)), writeBudget = Some(0)),
            Result.fail(s"ENOSPC: no space left on device (after $budget bytes)")
          )
        case Some(budget) =>
          (
            state.copy(entries = appended(text), writeBudget = Some(budget - text.length)),
            Result.succeed(())
          )
        case None => (state.copy(entries = appended(text)), Result.succeed(()))
    }
    def wholeLines: Result[String, Boolean] < Async = step { before =>
      val state = before.called(s"tail ${baseName(path)}")
      state.failTail.get(baseName(path)) match
        case Some(detail) => (state, Result.fail(detail))
        case None =>
          val content = state.entries.get(path).fold("")(_.content)
          (state, Result.succeed(content.isEmpty || content.endsWith("\n")))
    }
    def close: Result[String, Unit] < Async = step { before =>
      val state = before.called(s"close ${baseName(path)}")
      state.failClose.get(baseName(path)) match
        case Some(detail) => (state, Result.fail(detail))
        case None => (state, Result.succeed(()))
    }

  /** The file system port over these entries. */
  val io: FileIo[String] = new FileIo[String]:
    def path(directory: String): String = directory

    def path(directory: String, entry: String): String = directory + "/" + entry

    def makeDirectory(directory: String): Result[String, Unit] < Async = step { before =>
      val state = before.called(s"mkdir $directory")
      state.failMkdir match
        case Some(detail) => (state, Result.fail(detail))
        case None =>
          if state.entries.contains(directory) then (state, Result.succeed(()))
          else (state.add(directory, MemoryKind.Folder), Result.succeed(()))
    }

    def takeOwnership(directory: String, markerName: String): Result[String, Ownership] < Async =
      val marker = path(directory, markerName)
      step { before =>
        val state = before.called(s"take $markerName")
        if state.entries.contains(marker) then (state, Result.fail("EEXIST: file already exists"))
        else
          val ownership = new Ownership:
            def release: Result[String, Unit] < Async =
              step(held => remove(held.called(s"release $markerName"), marker))
          (state.add(marker, MemoryKind.Regular), Result.succeed(ownership))
      }

    def removeFile(directory: String, name: LogFileName): Result[String, Unit] < Async =
      step(before => remove(before.called(s"remove ${name.value}"), path(directory, name.value)))

    def openAppend(directory: String, name: LogFileName): Result[String, OpenedFile] < Async =
      val target = path(directory, name.value)
      step { before =>
        val state = before.called(s"open ${name.value}")
        state.failOpen.get(name.value) match
          case Some(detail) => (state, Result.fail(detail))
          case None =>
            state.entries.get(target) match
              case Some(MemoryEntry(MemoryKind.Folder | MemoryKind.Link, _)) =>
                (state, Result.fail("EISDIR"))
              case found =>
                val content = found.fold("")(_.content)
                val opened = OpenedFile(openFile(target), ByteCount.ofText(content))
                val after = if found.isEmpty then state.add(target, MemoryKind.Regular) else state
                (after, Result.succeed(opened))
      }
    end openAppend

    def listDirectory(directory: String): Result[String, Seq[ListedFile]] < Async = step { before =>
      val state = before.called(s"list $directory").copy(listings = before.listings + 1)
      state.failListing.get(state.listings) match
        case Some(detail) => (state, Result.fail(detail))
        case None =>
          state.entries.get(directory) match
            case Some(MemoryEntry(MemoryKind.Folder, _)) =>
              val listed = MemoryFiles.names(state, directory).map { name =>
                val entry = state.entries(path(directory, name))
                ListedFile(
                  name,
                  ByteCount.ofText(entry.content),
                  entry.kind == MemoryKind.Regular
                )
              }
              (state, Result.succeed(listed))
            case _ => (state, Result.fail("ENOENT: no such directory"))
      end match
    }
end MemoryFiles

object MemoryFiles:
  def init: MemoryFiles < Sync = AtomicRef.init(MemoryState()).map(new MemoryFiles(_))

  def baseName(path: String): String = path.substring(path.lastIndexOf('/') + 1)

  /** The names of the entries of `directory`, in the order of their characters. */
  def names(state: MemoryState, directory: String): Vector[String] =
    val prefix = directory + "/"
    state.entries.keys.toVector
      .filter(path => path.startsWith(prefix) && !path.substring(prefix.length).contains("/"))
      .map(_.substring(prefix.length))
      .sorted

package moonrockz.lander.acceptance

import kyo.test.*
import moonrockz.lander.tui.{Columns, Rows, Viewport}
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.demo.Settings
import scala.compiletime.testing.typeChecks

class SettingsAcceptanceTest extends Test[Any]:
  private val wide = Viewport(Columns(96), Rows(22))

  "R43 R44 R45 R46 R47 JKit.settings simulated settings workspace exercises forms, validation jump, select, popover, spinner, toasts and empty state" in {
    // SavedSnapshot rejects raw Strings and swapped domain fields at compile time
    assert(!typeChecks("""
      moonrockz.lander.tui.demo.Settings.SavedSnapshot(
        "", "not-a-url", "x",
        moonrockz.lander.tui.demo.Settings.RuntimeTarget.Jvm,
        moonrockz.lander.tui.demo.Settings.LogLevel.Info,
        Set.empty,
        moonrockz.lander.tui.app.ToggleState.On,
        moonrockz.lander.tui.app.ToggleState.On,
        moonrockz.lander.tui.app.CheckState.Checked,
        moonrockz.lander.tui.app.CheckState.Checked
      )
    """))

    val start = TestApp(Settings.app, wide)
    assert(start.conflicts.isEmpty)
    assert(Settings.app.finished(start.state))
    assert(start.text.contains("SAVED") && start.text.contains("Simulated configuration"))

    // 1. Trigger blank service name -> INVALID status + validation summary jumps focus back to service field
    //    even when filter currently hides General (clears conflicting filter!)
    val onService = start.send(Settings.Msg.JumpToField(Settings.serviceFieldId))
    assert(onService.focus.contains(Settings.serviceFieldId))
    val blanked = onService.send(Settings.Msg.EditService(Input("")))
    assert(blanked.state.saveStatus == Settings.SaveStatus.Invalid)
    assert(blanked.text.contains("Validation (1)") && blanked.text.contains("Must not be blank"))
    val filteredSec = blanked.send(Settings.Msg.EditFilter(Input("Security")))
    assert(filteredSec.state.section == Settings.Section.Security)
    val jumpedBack = filteredSec.send(Settings.Msg.JumpToField(Settings.serviceFieldId))
    assert(jumpedBack.state.section == Settings.Section.General)
    assert(jumpedBack.state.filter.isEmpty)
    assert(jumpedBack.focus.contains(Settings.serviceFieldId))
    // Typing 'q' in textField edits text instead of quitting
    val fixedName = jumpedBack.press(Key.Text('q')).paste("-node\n")
    assert(!fixedName.stopped && fixedName.state.serviceName.text == "q-node")
    assert(fixedName.state.saveStatus == Settings.SaveStatus.Dirty)

    // 2. Open anchored Kit.select for RuntimeTarget and choose Scala Native
    val onRuntime = fixedName.press(Key.Tab)
    assert(onRuntime.focus.contains(Settings.runtimeSelectId))
    val selOpen = onRuntime.press(Key.Enter)
    assert(selOpen.state.runtime.isOpen && selOpen.text.contains("Scala Native"))
    val chosenNative = selOpen.press(Key.Down).press(Key.Down).press(Key.Enter)
    assert(chosenNative.state.runtime == SelectState.Closed(Settings.RuntimeTarget.Native))
    assert(chosenNative.focus.contains(Settings.runtimeSelectId))

    // 3. Switch to Transport, edit endpoint and toggle Actors capability via Kit.multiSelect
    val inTransport = chosenNative.send(Settings.Msg.SelectSection(Settings.Section.Transport))
    assert(
      inTransport.text.contains("Control-plane endpoint") && inTransport.text.contains(
        "Enabled capabilities"
      )
    )
    val toggledActors = inTransport.send(
      Settings.Msg.ChangeCapabilities(
        inTransport.state.capabilities.toggleAt(Rows(2), Settings.Capability.values.toVector)
      )
    )
    assert(toggledActors.state.capabilities.selected.contains(Settings.Capability.Actors))

    // 4. Switch to Security: password field masks secret both on screen and in plain summary
    val inSec = toggledActors.send(Settings.Msg.SelectSection(Settings.Section.Security))
    assert(!inSec.text.contains("ml_live_9481") && inSec.text.contains("••••••••••••"))
    val summaryText = Settings.app.summary(inSec.state).text
    assert(!summaryText.contains("ml_live_9481") && summaryText.contains("•••••••••••• (masked)"))

    // 5. Editing to blank during VerifyPhase.Checking cancels verification and NEVER saves invalid values;
    //    duplicate Ctrl+S while Checking is ignored
    val checkingStart = inSec.press(Key.Ctrl(Control.S))
    val dupCtrlS = checkingStart.press(Key.Ctrl(Control.S))
    assert(dupCtrlS.state.toasts.size == checkingStart.state.toasts.size)
    val editedMidVerify = checkingStart.send(Settings.Msg.EditService(Input("")))
    assert(!editedMidVerify.state.verify.isActive)
    val afterTicksInvalid =
      (1 to 6).foldLeft(editedMidVerify)((cur, _) => cur.send(Settings.Msg.Tick))
    assert(afterTicksInvalid.state.saved.serviceName.text == "lander-worker")
    assert(!afterTicksInvalid.text.contains("Settings saved"))

    // 6. Ctrl+S starts animated VerifyPhase + Toast (finished flips false), Ticks drive spinner to Saved, click dismisses toast
    val verifying = inSec.press(Key.Ctrl(Control.S))
    assert(!Settings.app.finished(verifying.state))
    assert(verifying.state.verify.isActive && verifying.text.contains("Verifying"))
    val ticked1 = verifying.send(Settings.Msg.Tick)
    assert(ticked1.state.verify.isActive)
    val saved = (1 to 5).foldLeft(ticked1)((cur, _) => cur.send(Settings.Msg.Tick))
    assert(!saved.state.verify.isActive && saved.state.saveStatus == Settings.SaveStatus.Saved)
    assert(saved.text.contains("Settings saved"))
    // Click top-right toast to dismiss it without altering section
    val dismissedToast = saved.click(Columns(82), Rows(1))
    assert(dismissedToast.state.toasts.size < saved.state.toasts.size)
    // Tick until idle again
    val settled = (1 to 10).foldLeft(dismissedToast)((cur, _) => cur.send(Settings.Msg.Tick))
    assert(Settings.app.finished(settled.state))

    // 7. F1 opens anchored help popover; clicking outside dismisses via backdrop
    val helpOpen = settled.press(Key.F1)
    assert(
      helpOpen.state.popover == Settings.PopoverState.Help && helpOpen.text.contains(
        "Settings help"
      )
    )
    val helpClosed = helpOpen.click(Columns(90), Rows(20))
    assert(helpClosed.state.popover == Settings.PopoverState.Closed)

    // 8. Filtering with non-matching text displays Kit.emptyState and Clear filter button recovers
    val emptyFiltered = helpClosed.send(Settings.Msg.EditFilter(Input("zzz-no-match")))
    assert(
      emptyFiltered.text.contains("No matching settings") && emptyFiltered.text.contains(
        "Clear filter"
      )
    )
    val clearRect = emptyFiltered
      .regionOf(Id("content") / Id("clear-filter"))
      .getOrElse(fail("clear-filter button rect"))
    val recovered = emptyFiltered.click(clearRect.origin)
    assert(recovered.state.filter.text.isEmpty && recovered.text.contains("Service name"))

    // 9. Resizing down to 24x6 and 1x1 stays bounded and conflict-free
    for size <- Seq(Viewport(Columns(24), Rows(6)), Viewport(Columns(1), Rows(1))) do
      val small = recovered.resize(size)
      assert(small.conflicts.isEmpty)
      assert(small.snapshot.frame.lines.size <= size.rows.count)
      assert(small.snapshot.frame.lines.forall(_.width.count <= size.columns.count))
    succeed
  }
end SettingsAcceptanceTest

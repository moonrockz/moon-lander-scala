package moonrockz.lander.hosting.tck

import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hosting.*

class EnclosingTest extends EnclosingContract:
  def runner(plan: ServicePlan[Unit], timeout: TimeLimit): Enclosing[Unit] =
    plan.enclosing(timeout = timeout)

class EnclosingParityTest extends EnclosingParityContract:
  def runner(plan: ServicePlan[Unit], timeout: TimeLimit): Enclosing[Unit] =
    plan.enclosing(timeout = timeout)
  def foreign(turn: () => Unit): Unit = ForeignTurn.start(turn)

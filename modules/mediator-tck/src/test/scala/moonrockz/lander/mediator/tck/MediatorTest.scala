package moonrockz.lander.mediator.tck

import moonrockz.lander.mediator.Mediator

class MediatorTest extends MediatorContract:
  def mediator: Mediator = Mediator

class CompositionTest extends CompositionContract:
  def mediator: Mediator = Mediator

class DispatchTest extends DispatchContract:
  def mediator: Mediator = Mediator

class SuspensionTest extends SuspensionContract:
  def mediator: Mediator = Mediator

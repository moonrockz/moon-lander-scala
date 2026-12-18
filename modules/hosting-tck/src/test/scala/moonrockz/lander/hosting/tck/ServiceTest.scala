package moonrockz.lander.hosting.tck

import moonrockz.lander.hosting.{HostedRunner, ServicePlan}

class ServiceTest extends ServiceContract:
  def runner[S](plan: ServicePlan[S]): HostedRunner[S] = plan

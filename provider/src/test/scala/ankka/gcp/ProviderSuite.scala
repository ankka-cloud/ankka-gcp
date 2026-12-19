package ankka.gcp

import ankka.gcp.exec.Executor
import ankka.gcp.fake.{Clock, FakeCluster, FakeGoogleCloud}
import ankka.gcp.plan.Requests

class ProviderSuite extends munit.FunSuite:

  test(
    "a provider whose watch has ended for good is not alive, and one that was stopped is not dead"
  ) {
    val clock    = Clock()
    val cluster  = FakeCluster(clock)
    val google   = FakeGoogleCloud("acme-test", clock)
    val executor = Executor(Requests.settings, google, cluster, () => clock.now())
    val provider = Provider(cluster, executor, () => clock.now())
    assert(provider.alive)
    assert(!provider.ready)
    provider.start()
    try
      assert(provider.alive && provider.ready)
      cluster.endWatch()
      assert(!provider.alive)
    finally provider.stop()
    assert(provider.alive)
    assert(!provider.ready)
  }

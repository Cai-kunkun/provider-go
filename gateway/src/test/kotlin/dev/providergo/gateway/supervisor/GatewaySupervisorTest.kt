package dev.providergo.gateway.supervisor

import dev.providergo.gateway.InstanceInfo
import dev.providergo.gateway.InstanceStore
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

/**
 * Verifies that the supervisor manages a real gateway child process:
 * spawn → adopt (reconnect) → stop.
 *
 * Skipped automatically when the gateway runtime classpath cannot be resolved
 * from the test JVM.
 */
class GatewaySupervisorTest {
    @Test
    fun `spawns adopts and stops a real gateway process`() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("provider-go-supervisor")
        val instanceFile = dir.resolve("gateway-instance.json")
        val supervisor = GatewaySupervisor(instanceFile = instanceFile, workingDirectory = dir.toFile())
        try {
            val port = 19100
            supervisor.start(host = "127.0.0.1", port = port, autoStartDataDir = dir)

            withTimeout(40_000) {
                while (supervisor.state.value !is GatewayState.Running) delay(200)
            }
            val running = supervisor.state.value as GatewayState.Running
            assertTrue(running.owned, "first start should own the process")
            assertNotNull(InstanceStore(instanceFile).read())

            // A second supervisor with the same instance file adopts the running process.
            val adopter = GatewaySupervisor(instanceFile = instanceFile, workingDirectory = dir.toFile())
            try {
                adopter.start(host = "127.0.0.1", port = port, autoStartDataDir = dir)
                val adopted = adopter.state.value
                assertTrue(adopted is GatewayState.Running)
                assertTrue(!(adopted as GatewayState.Running).owned, "second supervisor must adopt, not spawn")

                // Stopping an adopter must not kill the original gateway.
                adopter.stop(force = false)
                delay(1_000)
                assertTrue(supervisor.state.value is GatewayState.Running, "gateway must survive adopter stop")
            } finally {
                adopter.close()
            }

            supervisor.stop(force = true)
            withTimeout(15_000) {
                while (supervisor.state.value !is GatewayState.Stopped) delay(200)
            }
            assertNull(InstanceStore(instanceFile).read(), "instance file must be removed on stop")
        } finally {
            supervisor.close()
            dir.toFile().deleteRecursively()
        }
    }
}

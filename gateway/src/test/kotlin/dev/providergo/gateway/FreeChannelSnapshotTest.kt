package dev.providergo.gateway

import dev.providergo.core.credentials.InMemoryCredentialStore
import dev.providergo.core.freemodel.FreeAuth
import dev.providergo.core.freemodel.FreeChannel
import dev.providergo.core.freemodel.FreeChannels
import dev.providergo.core.freemodel.FreeCredential
import dev.providergo.core.freemodel.encodeFreeCredential
import dev.providergo.core.freemodel.parseFreeCredential
import dev.providergo.database.DatabaseFactory
import dev.providergo.gateway.proxy.StoreSnapshotProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Verifies the free-channel lifecycle the gateway depends on: a keyless channel
 * is always present, and a device-code channel appears only after a credential
 * is stored.
 */
class FreeChannelSnapshotTest {
    private fun snapshotWith(store: InMemoryCredentialStore) =
        StoreSnapshotProvider(
            store = DatabaseFactory.inMemory(),
            signedIn = { channel ->
                store.get(CREDENTIAL_SERVICE, FreeChannel.credentialAccount(channel.id))?.isNotBlank() == true
            },
        )

    @Test
    fun `keyless channels are present and device channels are not`() {
        val snapshot = snapshotWith(InMemoryCredentialStore()).snapshot()
        val ids = snapshot.freeChannels.map { it.id }
        assertTrue(FreeChannels.KILO.id in ids, "Kilo is keyless and must always be listed")
        assertTrue(FreeChannels.OPENCODE.id in ids)
        assertFalse(FreeChannels.CLINE.id in ids, "Cline needs a login before it can be listed")
    }

    @Test
    fun `a stored credential makes a device channel usable`() {
        val store = InMemoryCredentialStore()
        store.put(
            CREDENTIAL_SERVICE,
            FreeChannel.credentialAccount(FreeChannels.CLINE.id),
            encodeFreeCredential(FreeCredential(accessToken = "workos:test", accountLabel = "a@b.test")),
        )
        val ids = snapshotWith(store).snapshot().freeChannels.map { it.id }
        assertTrue(FreeChannels.CLINE.id in ids)
    }

    @Test
    fun `a disabled channel is excluded`() {
        val db = DatabaseFactory.inMemory()
        db.freeChannels.setEnabled(FreeChannels.KILO.id, false)
        val snapshot = StoreSnapshotProvider(store = db, signedIn = { false }).snapshot()
        assertFalse(FreeChannels.KILO.id in snapshot.freeChannels.map { it.id })
    }

    @Test
    fun `the stored credential round trips through the codec`() {
        val store = InMemoryCredentialStore()
        val original = FreeCredential(accessToken = "t", refreshToken = "r", accountLabel = "x")
        store.put(CREDENTIAL_SERVICE, FreeChannel.credentialAccount("kilo"), encodeFreeCredential(original))
        val stored = store.get(CREDENTIAL_SERVICE, FreeChannel.credentialAccount("kilo"))!!
        assertEquals(original, parseFreeCredential(stored))
    }

    @Test
    fun `a channel with a public catalog is listed before login`() {
        // ZCode publishes its models on an unauthenticated endpoint, so hiding
        // the channel until sign-in would make a working channel look empty.
        // Chatting with it still fails at the engine, which is the honest
        // outcome.
        val ids = snapshotWith(InMemoryCredentialStore()).snapshot().freeChannels.map { it.id }
        assertTrue(FreeChannels.ZCODE.id in ids, "ZCode's catalog is public")
        assertFalse(FreeChannels.MINIMAX.id in ids, "MiniMax's catalog needs the login")
    }

    @Test
    fun `every compiled channel has a routable protocol`() {
        // The proxy speaks OpenAI chat and translates Anthropic Messages; a
        // channel with any other wire shape would be listed but never answer.
        FreeChannels.ALL.forEach { channel ->
            assertEquals(true, channel.routable, "${channel.id} must use a supported protocol")
            assertTrue(channel.baseUrl.startsWith("https://"))
            if (channel.auth == FreeAuth.NONE) {
                assertEquals(null, channel.staticToken, "${channel.id} is keyless")
            }
        }
    }
}

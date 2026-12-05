package dev.providergo.database

/**
 * Persistence for free-channel enable flags.
 *
 * Only the flag is stored; channel definitions are compiled in and credentials
 * live in the OS credential store.
 */
public class FreeChannelRepository internal constructor(
    private val store: ProviderGoStore,
) {
    /** Channel id → enabled. Channels with no row are enabled by default. */
    public fun flags(): Map<String, Boolean> =
        store.freeChannelQueries.selectFreeChannelSettings()
            .executeAsList()
            .associate { it.channel_id to (it.enabled != 0L) }

    public fun setEnabled(channelId: String, enabled: Boolean, now: Long = System.currentTimeMillis()) {
        store.freeChannelQueries.upsertFreeChannelSetting(
            channel_id = channelId,
            enabled = if (enabled) 1L else 0L,
            updated_at = now,
        )
    }

    public fun clear(channelId: String) {
        store.freeChannelQueries.deleteFreeChannelSetting(channelId)
    }
}

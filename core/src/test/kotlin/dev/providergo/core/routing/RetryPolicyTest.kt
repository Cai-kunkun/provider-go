package dev.providergo.core.routing

import dev.providergo.core.domain.ModelMapping
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class RetryPolicyTest {
    @Test
    fun `auth rate limit and server errors are retryable`() {
        assertEquals(RetryDecision.RETRY, RetryPolicy.decide(RetryPolicy.classify(401), false))
        assertEquals(RetryDecision.RETRY, RetryPolicy.decide(RetryPolicy.classify(403), false))
        assertEquals(RetryDecision.RETRY, RetryPolicy.decide(RetryPolicy.classify(429), false))
        assertEquals(RetryDecision.RETRY, RetryPolicy.decide(RetryPolicy.classify(500), false))
        assertEquals(RetryDecision.RETRY, RetryPolicy.decide(RetryPolicy.classify(503), false))
    }

    @Test
    fun `client errors are never retried`() {
        assertEquals(RetryDecision.STOP, RetryPolicy.decide(RetryPolicy.classify(400), false))
        assertEquals(RetryDecision.STOP, RetryPolicy.decide(RetryPolicy.classify(404), false))
        assertEquals(RetryDecision.STOP, RetryPolicy.decide(RetryPolicy.classify(422), false))
        assertTrue(!RetryPolicy.isRetryable(400))
    }

    @Test
    fun `response started aborts retry`() {
        assertEquals(RetryDecision.ABORT, RetryPolicy.decide(FailureKind.SERVER, responseStarted = true))
        assertEquals(RetryDecision.ABORT, RetryPolicy.decide(FailureKind.AUTH, responseStarted = true))
        assertEquals(RetryDecision.ABORT, RetryPolicy.decide(FailureKind.CONNECT, responseStarted = true))
    }

    @Test
    fun `connect and timeout failures are retryable`() {
        assertEquals(RetryDecision.RETRY, RetryPolicy.decide(FailureKind.CONNECT, false))
        assertEquals(RetryDecision.RETRY, RetryPolicy.decide(FailureKind.TIMEOUT, false))
    }
}

class ModelResolverTest {
    private val mappings = listOf(
        ModelMapping("fast", "gpt-4o-mini"),
        ModelMapping("disabled", "x", enabled = false),
    )

    @Test
    fun `mapped model is replaced`() {
        assertEquals("gpt-4o-mini", ModelResolver.resolve("fast", mappings, null))
    }

    @Test
    fun `unmapped model passes through`() {
        assertEquals("gpt-4o", ModelResolver.resolve("gpt-4o", mappings, null))
    }

    @Test
    fun `disabled mapping passes through`() {
        assertEquals("disabled", ModelResolver.resolve("disabled", mappings, null))
    }

    @Test
    fun `missing model uses provider default`() {
        assertEquals("default-model", ModelResolver.resolve(null, mappings, "default-model"))
    }

    @Test
    fun `missing model without default is null`() {
        assertNull(ModelResolver.resolve(null, mappings, null))
    }

    @Test
    fun `blank model is treated as missing`() {
        assertEquals("provider-default", ModelResolver.resolve("   ", mappings, "provider-default"))
    }
}

class LanguageTest {
    @Test
    fun `system resolves to traditional chinese for zh from taiwan`() {
        assertEquals(
            dev.providergo.core.settings.Language.CHINESE_TRADITIONAL,
            dev.providergo.core.settings.Language.SYSTEM.resolve(java.util.Locale("zh", "TW")),
        )
    }

    @Test
    fun `system resolves to simplified chinese for zh from china`() {
        assertEquals(
            dev.providergo.core.settings.Language.CHINESE_SIMPLIFIED,
            dev.providergo.core.settings.Language.SYSTEM.resolve(java.util.Locale("zh", "CN")),
        )
    }

    @Test
    fun `system resolves to english otherwise`() {
        assertEquals(
            dev.providergo.core.settings.Language.ENGLISH,
            dev.providergo.core.settings.Language.SYSTEM.resolve(java.util.Locale.US),
        )
    }

    @Test
    fun `explicit language ignores system locale`() {
        assertEquals(
            dev.providergo.core.settings.Language.ENGLISH,
            dev.providergo.core.settings.Language.ENGLISH.resolve(java.util.Locale("zh", "CN")),
        )
    }

    @Test
    fun `tag round trips`() {
        dev.providergo.core.settings.Language.entries.forEach { language ->
            assertEquals(
                language,
                dev.providergo.core.settings.Language.fromTag(language.tag),
            )
        }
        assertEquals(
            dev.providergo.core.settings.Language.SYSTEM,
            dev.providergo.core.settings.Language.fromTag("nonsense"),
        )
    }
}

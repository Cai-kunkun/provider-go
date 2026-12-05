package dev.providergo.core.credentials

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference

/**
 * Windows Credential Manager backend using JNA against `advapi32`.
 *
 * Secrets are stored as generic credentials owned by the current user and are
 * never written to disk by provider-go; Windows protects them with the user's
 * DPAPI-bound credential vault. Max secret size is 512 bytes (Windows limit);
 * larger values are rejected rather than truncated.
 */
public class WindowsCredentialStore(
    private val targetPrefix: String = "provider-go:",
) : CredentialStore {
    override val backendName: String = "windows-credential-manager"
    override val isSecure: Boolean = true

    private interface Advapi32 : Library {
        fun CredWriteW(credential: CREDENTIAL, flags: Int): Boolean
        fun CredReadW(targetName: WString, type: Int, reserved: Int, credential: PointerByReference): Boolean
        fun CredDeleteW(targetName: WString, type: Int, reserved: Int): Boolean
        fun CredFree(buffer: Pointer)
    }

    /** Mirrors the native `CREDENTIALW` structure (JNA maps by value). */
    public class CREDENTIAL : com.sun.jna.Structure() {
        @JvmField public var Flags: Int = 0
        @JvmField public var Type: Int = 0
        @JvmField public var TargetName: WString? = null
        @JvmField public var Comment: WString? = null
        @JvmField public var LastWritten: Long = 0
        @JvmField public var CredentialBlobSize: Int = 0
        @JvmField public var CredentialBlob: Pointer? = null
        @JvmField public var Persist: Int = 0
        @JvmField public var AttributeCount: Int = 0
        @JvmField public var Attributes: Pointer? = null
        @JvmField public var TargetAlias: WString? = null
        @JvmField public var UserName: WString? = null

        override fun getFieldOrder(): List<String> = listOf(
            "Flags", "Type", "TargetName", "Comment", "LastWritten",
            "CredentialBlobSize", "CredentialBlob", "Persist", "AttributeCount",
            "Attributes", "TargetAlias", "UserName",
        )

        /** Reads a native CREDENTIALW from [pointer] without taking ownership. */
        public fun readFrom(pointer: Pointer): CREDENTIAL {
            val size = size()
            pointer.read(0, getPointer().getByteArray(0, size), 0, size)
            read()
            return this
        }
    }

    private val api: Advapi32 by lazy { Native.load("advapi32", Advapi32::class.java) }

    private fun target(service: String, account: String) = WString("$targetPrefix$service:$account")

    override fun put(service: String, account: String, secret: String) {
        val bytes = secret.toByteArray(Charsets.UTF_16LE)
        require(bytes.size <= MAX_BLOB_BYTES) {
            "API key is too long for Windows Credential Manager (${bytes.size} > $MAX_BLOB_BYTES bytes)"
        }
        val blob = com.sun.jna.Memory(bytes.size.toLong())
        blob.write(0, bytes, 0, bytes.size)

        val credential = CREDENTIAL().apply {
            Flags = 0
            Type = CRED_TYPE_GENERIC
            TargetName = target(service, account)
            Comment = WString("provider-go API key")
            CredentialBlobSize = bytes.size
            CredentialBlob = blob
            Persist = CRED_PERSIST_LOCAL_MACHINE
            UserName = WString(account)
        }
        credential.write()
        if (!api.CredWriteW(credential, 0)) {
            throw CredentialStoreException("CredWrite failed with error ${Native.getLastError()}")
        }
    }

    override fun get(service: String, account: String): String? {
        val out = PointerByReference()
        if (!api.CredReadW(target(service, account), CRED_TYPE_GENERIC, 0, out)) {
            return null
        }
        val pointer = out.value ?: return null
        try {
            val credential = CREDENTIAL().readFrom(pointer)
            val size = credential.CredentialBlobSize
            val blob = credential.CredentialBlob ?: return null
            val bytes = blob.getByteArray(0, size)
            return String(bytes, Charsets.UTF_16LE)
        } finally {
            api.CredFree(pointer)
        }
    }

    override fun delete(service: String, account: String) {
        api.CredDeleteW(target(service, account), CRED_TYPE_GENERIC, 0)
    }

    private companion object {
        const val CRED_TYPE_GENERIC = 1
        const val CRED_PERSIST_LOCAL_MACHINE = 2
        const val MAX_BLOB_BYTES = 512
    }
}

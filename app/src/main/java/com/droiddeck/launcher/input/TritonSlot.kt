package com.droiddeck.launcher.input

internal object TritonSlot {
    const val SLOT = 0

    enum class Transport { BLE, USB }

    @PublishedApi internal val lock = Any()
    @Volatile private var activeOwner: Any? = null
    @Volatile private var activeTransport: Transport? = null
    private var activeOnDisplaced: (() -> Unit)? = null
    private var activeGeneration = 0L
    private var featureSetGeneration = -1L

    val connected: Boolean
        get() = activeOwner != null

    fun isOwnedBy(owner: Any): Boolean = synchronized(lock) { activeOwner === owner }

    fun ownedGeneration(owner: Any): Long = synchronized(lock) {
        if (activeOwner === owner) activeGeneration else -1L
    }

    fun hasOtherActiveOwner(owner: Any): Boolean = synchronized(lock) {
        activeOwner != null && activeOwner !== owner
    }

    // USB takes precedence over BLE when both transports see a controller at the same time.
    fun acquire(
        owner: Any,
        transport: Transport,
        onDisplaced: (() -> Unit)? = null,
        onAcquired: (tookOver: Boolean) -> Unit = {},
    ): Boolean {
        var displaced: (() -> Unit)? = null
        synchronized(lock) {
            val current = activeOwner
            if (current === owner) {
                activeOnDisplaced = onDisplaced
                onAcquired(false)
                return true
            }
            if (current != null && !(transport == Transport.USB && activeTransport == Transport.BLE)) return false
            displaced = activeOnDisplaced
            activeOwner = owner
            activeTransport = transport
            activeOnDisplaced = onDisplaced
            activeGeneration++
            onAcquired(true)
        }
        displaced?.invoke()
        return true
    }

    fun recordFeatureSet(owner: Any) = synchronized(lock) {
        if (activeOwner === owner) featureSetGeneration = activeGeneration
    }

    fun hasForeignFeatureSet(owner: Any): Boolean = synchronized(lock) {
        activeOwner === owner && featureSetGeneration >= 0L && featureSetGeneration != activeGeneration
    }

    @PublishedApi internal fun ownsLocked(owner: Any): Boolean = activeOwner === owner

    @PublishedApi internal fun ownsGenerationLocked(owner: Any, generation: Long): Boolean =
        activeOwner === owner && activeGeneration == generation

    @PublishedApi internal fun displacedLocked(owner: Any): Boolean =
        activeOwner != null && activeOwner !== owner

    /** Runs [write] only while [owner] holds the slot. The slot cannot change hands while it runs. */
    inline fun ifOwnedBy(owner: Any, write: () -> Unit) = synchronized(lock) {
        if (ownsLocked(owner)) write()
    }

    /** Runs [write] only while [owner] still holds [generation]. */
    inline fun ifOwnedGeneration(owner: Any, generation: Long, write: () -> Unit) = synchronized(lock) {
        if (ownsGenerationLocked(owner, generation)) write()
    }

    /** Runs [write] unless another owner has the slot. The slot cannot change hands while it runs. */
    inline fun unlessDisplaced(owner: Any, write: () -> Unit) = synchronized(lock) {
        if (!displacedLocked(owner)) write()
    }

    /** Releases [owner] if it holds the slot, running [onReleased] before another owner can acquire it. */
    fun release(owner: Any, onReleased: () -> Unit = {}): Boolean = synchronized(lock) {
        if (activeOwner !== owner) return false
        activeOwner = null
        activeTransport = null
        activeOnDisplaced = null
        onReleased()
        true
    }

    /** Releases [owner] if it holds the slot and runs [onClear] while no other owner holds it. */
    fun releaseOrClear(owner: Any, onClear: () -> Unit): Boolean = synchronized(lock) {
        val released = activeOwner === owner
        if (released) {
            activeOwner = null
            activeTransport = null
            activeOnDisplaced = null
        }
        if (released || activeOwner == null) onClear()
        released
    }

    /** Clears an unowned slot on fresh session start before another owner can acquire it. */
    fun resetIfUnowned(onReset: () -> Unit): Boolean = synchronized(lock) {
        if (activeOwner != null) return false
        featureSetGeneration = -1L
        onReset()
        true
    }
}

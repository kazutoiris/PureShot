package io.kazutoiris.pure.shot.hook

/**
 * Decodes a per-app JSON payload at most once per distinct raw string.
 *
 * `SharedPreferences#getString` may hand back a fresh [String] instance on every read, so hits are
 * matched structurally instead of by identity. The configuration has a single key, so keeping only
 * the most recent payload is enough; no map or LRU is needed.
 *
 * Callers are expected to hold their own lock if they need atomicity with other state. A cache hit
 * never re-runs the warning callback, so decode warnings are emitted once per distinct payload.
 */
internal class PerAppConfigCache {

    private var rawJson: String? = null
    private var value: PerAppConfig? = null

    @Synchronized
    fun decode(json: String?, warning: ((String) -> Unit)?): PerAppConfig {
        val cached = value
        if (cached != null && rawJson == json) {
            return cached
        }
        val decoded = PerAppConfig.decode(json, warning)
        rawJson = json
        value = decoded
        return decoded
    }
}

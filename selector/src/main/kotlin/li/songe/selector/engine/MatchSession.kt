package li.songe.selector.engine

/**
 * One query operation's property-selector result cache.
 *
 * Keyed by (property selector, node key); only context-independent selectors are stored
 * (see CompiledUnitSelector.cacheablePropertySelectorCount). Created by
 * NodeAdapter query helpers and dropped when the query finishes, preserving the
 * stable-snapshot contract documented on NodeAdapter.
 */
internal class MatchSession {
    val propertyResults: MutableMap<Pair<Any, Any>, Boolean> = HashMap()
}

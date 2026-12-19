package li.songe.gkd.a11y

import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import li.songe.gkd.META
import li.songe.gkd.data.ResolvedRule
import li.songe.gkd.util.InterruptRuleMatchException
import li.songe.selector.FastQuery
import li.songe.selector.MatchOptions
import li.songe.selector.Selector
import li.songe.selector.NodeAdapter
import li.songe.selector.TraversalCandidate
import li.songe.selector.relation.RelationExpression


// 仅查询线程访问, 使用非同步 LinkedHashMap 实现 LRU, 避免 LruCache 的同步锁与 Pair 键分配
private class LruLinkedMap<K, V>(
    private val maxSize: Int,
) : LinkedHashMap<K, V>(maxSize.coerceAtLeast(16), 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > maxSize
}

private fun List<Any>.getInt(i: Int = 0) = get(i) as Int

private const val MAX_CACHE_SIZE = MAX_DESCENDANTS_SIZE

private val AccessibilityNodeInfo?.notExpiredNode: AccessibilityNodeInfo?
    get() {
        if (this != null) {
            val expiryMillis = if (text == null) 2000L else 1000L
            if (isExpired(expiryMillis)) {
                return null
            }
        }
        return this
    }

class A11yContext(
    private val a11yEngine: A11yRuleEngine,
) {
    private var childCache =
        LruLinkedMap<AccessibilityNodeInfo, MutableMap<Int, AccessibilityNodeInfo>>(MAX_CACHE_SIZE)
    private var indexCache = LruLinkedMap<AccessibilityNodeInfo, Int>(MAX_CACHE_SIZE)
    private var parentCache =
        LruLinkedMap<AccessibilityNodeInfo, AccessibilityNodeInfo>(MAX_CACHE_SIZE)
    private var depthCache = LruLinkedMap<AccessibilityNodeInfo, Int>(MAX_CACHE_SIZE)
    val rootCache = AtomicReference<AccessibilityNodeInfo?>(null)

    private fun getCachedChild(
        node: AccessibilityNodeInfo,
        index: Int,
    ): AccessibilityNodeInfo? = childCache[node]?.get(index)

    private fun putCachedChild(
        node: AccessibilityNodeInfo,
        index: Int,
        child: AccessibilityNodeInfo,
    ) {
        val children = childCache.getOrPut(node) { mutableMapOf() }
        children[index] = child
    }

    private fun removeCachedChild(
        node: AccessibilityNodeInfo,
        index: Int,
    ): AccessibilityNodeInfo? = childCache[node]?.remove(index)

    private fun clearChildCache(
        node: AccessibilityNodeInfo,
        visitedNodes: MutableSet<AccessibilityNodeInfo> = mutableSetOf(),
    ) {
        if (!visitedNodes.add(node)) return
        val children = childCache.remove(node) ?: return
        children.values.forEach { child ->
            indexCache.remove(child)
            clearChildCache(child, visitedNodes)
        }
    }

    fun clearNodeCache(eventNode: AccessibilityNodeInfo? = null) {
        if (rootCache.get()?.packageName != topActivityFlow.value.appId) {
            rootCache.set(null)
        }
        if (eventNode != null) {
            if (rootCache.get() == eventNode) {
                rootCache.set(eventNode)
            } else {
                val parentNode = parentCache[eventNode]
                if (parentNode != null) {
                    clearChildCache(eventNode)
                    depthCache.clear()
                    getPureIndex(eventNode)?.let { i ->
                        putCachedChild(parentNode, i, eventNode)
                    }
                    if (META.debuggable) {
                        Log.d(
                            "cache",
                            "clear node cache ${eventNode.packageName}/${eventNode.className}"
                        )
                    }
                    return
                }
                rootCache.set(null)
            }
        } else {
            rootCache.set(null)
        }
        if (META.debuggable) {
            val sizeList = listOf(childCache.size, parentCache.size, indexCache.size)
            if (sizeList.any { it > 0 }) {
                Log.d("cache", "clear cache -> $sizeList")
            }
        }
        try {
            childCache.clear()
            parentCache.clear()
            indexCache.clear()
            depthCache.clear()
        } catch (_: Exception) {
            // https://github.com/gkd-kit/gkd/issues/664
            // 在某些机型上 未知原因 缓存不一致 导致删除失败
            childCache = LruLinkedMap(MAX_CACHE_SIZE)
            indexCache = LruLinkedMap(MAX_CACHE_SIZE)
            parentCache = LruLinkedMap(MAX_CACHE_SIZE)
            depthCache = LruLinkedMap(MAX_CACHE_SIZE)
        }
    }

    private var lastAppChangeTime = appChangeTime
    fun clearOldAppNodeCache(): Boolean {
        if (appChangeTime != lastAppChangeTime) {
            lastAppChangeTime = appChangeTime
            clearNodeCache()
            return true
        }
        return false
    }

    var currentRule: ResolvedRule? = null

    private val interruptKey = AtomicInteger(0)
    private var interruptInnerKey = 0

    // 事件线程与 TaskStack/主线程都会调用, 必须原子自增
    fun interruptMatching() {
        interruptKey.incrementAndGet()
    }

    private fun guardInterrupt() {
        val key = interruptKey.get()
        if (interruptInnerKey == key) return
        interruptInnerKey = key
        val rule = currentRule ?: return
        if (!activityRuleFlow.value.activePriority) return
        if (!activityRuleFlow.value.currentRules.any { it === rule }) return
        if (rule.isPriority()) return
        if (META.debuggable) {
            Log.d("guardInterrupt", "中断 rule=${rule.statusText()}")
        }
        throw InterruptRuleMatchException()
    }

    private fun getA11Root(): AccessibilityNodeInfo? {
        guardInterrupt()
        val st = if (META.debuggable) System.currentTimeMillis() else 0L
        val node = a11yEngine.safeActiveWindow
        if (META.debuggable) {
            Log.d(
                "A11yContext",
                "getA11Root cost=${System.currentTimeMillis() - st}ms, result=${node != null}"
            )
        }
        return node
    }

    private fun getA11Child(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? {
        guardInterrupt()
        return node.getChild(index)?.setGeneratedTime()
    }

    private fun getA11Parent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        guardInterrupt()
        return node.parent?.setGeneratedTime()
    }

    private fun getA11ByText(
        node: AccessibilityNodeInfo,
        value: String
    ): List<AccessibilityNodeInfo> {
        guardInterrupt()
        return node.findAccessibilityNodeInfosByText(value).apply {
            forEach { it.setGeneratedTime() }
        }
    }

    private fun getA11ById(
        node: AccessibilityNodeInfo,
        value: String
    ): List<AccessibilityNodeInfo> {
        guardInterrupt()
        return node.findAccessibilityNodeInfosByViewId(value).apply {
            forEach { it.setGeneratedTime() }
        }
    }

    private fun getFastQueryNodes(
        node: AccessibilityNodeInfo,
        fastQuery: FastQuery
    ): List<AccessibilityNodeInfo> {
        return when (fastQuery) {
            is FastQuery.Id -> getA11ById(node, fastQuery.value)
            is FastQuery.Text -> getA11ByText(node, fastQuery.value)
            is FastQuery.Vid -> getA11ById(node, "${node.packageName}:id/${fastQuery.value}")
        }
    }

    // 用事件节点的祖先链顶端播种 rootCache, 避免 selector 匹配时重复获取活动窗口
    fun seedRootCacheFrom(node: AccessibilityNodeInfo) {
        var current = node
        var steps = 0
        while (steps <= MAX_CHILD_SIZE) {
            val parent = parentCache[current].notExpiredNode ?: current.parent
                ?.setGeneratedTime()
                ?.also { parentCache[current] = it }
                ?: break
            if (parent == current) break
            current = parent
            steps++
        }
        rootCache.set(current.setGeneratedTime())
    }

    private fun getCacheRoot(node: AccessibilityNodeInfo? = null): AccessibilityNodeInfo? {
        if (rootCache.get().notExpiredNode == null) {
            rootCache.set(getA11Root())
        }
        if (node == rootCache.get()) return null
        return rootCache.get()
    }

    private fun getCacheParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (getCacheRoot() == node) {
            return null
        }
        parentCache[node].notExpiredNode?.let { return it }
        return getA11Parent(node).apply {
            if (this != null) {
                parentCache[node] = this
            } else {
                rootCache.set(node)
            }
        }
    }

    private fun getCacheChild(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? {
        if (index !in 0 until node.childCount) {
            return null
        }
        return getCachedChild(node, index).notExpiredNode ?: getA11Child(node, index)?.also { child ->
            indexCache[child] = index
            parentCache[child] = node
            putCachedChild(node, index, child)
        }
    }

    private fun getPureIndex(node: AccessibilityNodeInfo): Int? {
        return indexCache[node]
    }

    private fun getCacheIndex(node: AccessibilityNodeInfo): Int {
        indexCache[node]?.let { return it }
        getCacheChildren(getCacheParent(node)).forEachIndexed { index, child ->
            if (child == node) {
                indexCache[node] = index
                return index
            }
        }
        return 0
    }

    /** Broken accessibility parent chains may contain cycles; see issue #28. */
    private fun getCacheDepth(node: AccessibilityNodeInfo): Int? {
        depthCache[node]?.let { cached ->
            if (node.notExpiredNode != null) return cached
            depthCache.remove(node)
        }
        val path = mutableListOf<AccessibilityNodeInfo>()
        val visitedNodes = mutableSetOf<AccessibilityNodeInfo>()
        var p: AccessibilityNodeInfo = node
        var depth = 0
        while (visitedNodes.add(p)) {
            depthCache[p]?.let { cached ->
                val total = depth + cached
                path.forEachIndexed { i, n -> depthCache[n] = total - i }
                return total
            }
            path.add(p)
            p = getCacheParent(p) ?: run {
                path.forEachIndexed { i, n -> depthCache[n] = depth - i }
                return depth
            }
            depth++
        }
        return null
    }

    private fun getCacheChildren(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> {
        if (node == null) return emptySequence()
        return sequence {
            repeat(node.childCount.coerceAtMost(MAX_CHILD_SIZE)) { index ->
                val child = getCacheChild(node, index) ?: return@repeat
                yield(child)
            }
        }
    }

    private var tempVid: CharSequence? = null
    private var tempVidNode: AccessibilityNodeInfo? = null
    private fun getTempVid(n: AccessibilityNodeInfo): CharSequence? {
        if (n !== tempVidNode) {
            tempVid = n.getVid()
            tempVidNode = n
        }
        return tempVid
    }

    private val tempBounds = Rect()
    private var tempBoundsNode: AccessibilityNodeInfo? = null
    private fun getCacheBounds(n: AccessibilityNodeInfo): Rect {
        if (n !== tempBoundsNode) {
            n.getBoundsInScreen(tempBounds)
            tempBoundsNode = n
        }
        return tempBounds
    }

    fun invalidateTempNodeCache(node: AccessibilityNodeInfo) {
        if (tempVidNode === node) {
            tempVidNode = null
            tempVid = null
        }
        if (tempBoundsNode === node) {
            tempBoundsNode = null
        }
    }

    private fun getCacheAttr(node: AccessibilityNodeInfo, name: String): Any? = when (name) {
        "id" -> node.viewIdResourceName
        "vid" -> getTempVid(node)

        "name" -> node.className
        "text" -> node.text
        "desc" -> node.contentDescription

        "clickable" -> node.isClickable
        "focusable" -> node.isFocusable
        "checkable" -> node.isCheckable
        "checked" -> node.compatChecked

        "editable" -> node.isEditable
        "longClickable" -> node.isLongClickable
        "visibleToUser" -> node.isVisibleToUser

        "left" -> getCacheBounds(node).left
        "top" -> getCacheBounds(node).top
        "right" -> getCacheBounds(node).right
        "bottom" -> getCacheBounds(node).bottom

        "width" -> getCacheBounds(node).width()
        "height" -> getCacheBounds(node).height()

        "index" -> getCacheIndex(node)
        "depth" -> getCacheDepth(node)
        "childCount" -> node.childCount

        "parent" -> getCacheParent(node)

        else -> null
    }

    private inner class A11yNodeAdapter : NodeAdapter<AccessibilityNodeInfo>() {
        override fun getAttr(target: Any, name: String): Any? = when (target) {
            is AccessibilityNodeInfo -> getCacheAttr(target, name)
            else -> null
        }

        override fun getInvoke(target: Any, name: String, args: List<Any>): Any? = when (target) {
            is AccessibilityNodeInfo -> when (name) {
                "getChild" -> getCacheChild(target, args.getInt())
                else -> null
            }
            else -> null
        }

        override fun getName(node: AccessibilityNodeInfo): String? = node.className?.toString()

        override fun getChildCount(node: AccessibilityNodeInfo): Int =
            node.childCount.coerceAtMost(MAX_CHILD_SIZE)

        override fun getChild(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? =
            getCacheChild(node, index)

        override fun getParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            getCacheParent(node)

        override fun getNodeKey(node: AccessibilityNodeInfo): Any = node

        override fun getRoot(node: AccessibilityNodeInfo): AccessibilityNodeInfo? = getCacheRoot()

        override fun getDescendants(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> =
            sequence {
                val visitedNodes = mutableSetOf(node)
                val stack = getCacheChildren(node).toMutableList()
                if (stack.isEmpty()) return@sequence
                stack.reverse()
                val tempNodes = mutableListOf<AccessibilityNodeInfo>()
                do {
                    val top = stack.removeAt(stack.lastIndex)
                    if (!visitedNodes.add(top)) continue
                    yield(top)
                    for (childNode in getCacheChildren(top)) {
                        tempNodes.add(childNode)
                    }
                    if (tempNodes.isNotEmpty()) {
                        for (i in tempNodes.size - 1 downTo 0) {
                            stack.add(tempNodes[i])
                        }
                        tempNodes.clear()
                    }
                } while (stack.isNotEmpty())
            }.take(MAX_DESCENDANTS_SIZE)

        override fun traverseChildren(
            node: AccessibilityNodeInfo,
            relationExpression: RelationExpression,
        ): Sequence<TraversalCandidate<AccessibilityNodeInfo>> = sequence {
            repeat(node.childCount.coerceAtMost(MAX_CHILD_SIZE)) { offset ->
                relationExpression.maxOffset?.let { maxOffset ->
                    if (offset > maxOffset) return@sequence
                }
                if (relationExpression.checkOffset(offset)) {
                    getCacheChild(node, offset)?.let { child ->
                        yield(TraversalCandidate(child, offset))
                    }
                }
            }
        }

        override fun traversePreviousSiblings(
            node: AccessibilityNodeInfo,
            relationExpression: RelationExpression,
        ): Sequence<TraversalCandidate<AccessibilityNodeInfo>> = sequence {
            val parentVal = getCacheParent(node) ?: return@sequence
            // 如果 node 由 fastQuery 得到, 则第一次调用此方法可能得到 cache.index 是空
            val index = getPureIndex(node)
            if (index != null) {
                var i = index - 1
                var offset = 0
                while (0 <= i && i < parentVal.childCount) {
                    relationExpression.maxOffset?.let { maxOffset ->
                        if (offset > maxOffset) return@sequence
                    }
                    if (relationExpression.checkOffset(offset)) {
                        getCacheChild(parentVal, i)?.let { child ->
                            yield(TraversalCandidate(child, offset))
                        }
                    }
                    i--
                    offset++
                }
            } else {
                val children = getCacheChildren(parentVal).toList()
                val nodeIndex = children.indexOfFirst { it == node }
                if (nodeIndex < 0) return@sequence
                val list = children.subList(0, nodeIndex).asReversed()
                for ((offset, sibling) in list.withIndex()) {
                    if (relationExpression.maxOffset?.let { offset > it } == true) break
                    if (relationExpression.checkOffset(offset)) {
                        yield(TraversalCandidate(sibling, offset))
                    }
                }
            }
        }

        override fun traverseFollowingSiblings(
            node: AccessibilityNodeInfo,
            relationExpression: RelationExpression,
        ): Sequence<TraversalCandidate<AccessibilityNodeInfo>> {
            val parentVal = getCacheParent(node)
            return if (parentVal != null) {
                val index = getPureIndex(node)
                if (index != null) {
                    sequence {
                        var i = index + 1
                        var offset = 0
                        while (0 <= i && i < parentVal.childCount) {
                            relationExpression.maxOffset?.let { maxOffset ->
                                if (offset > maxOffset) return@sequence
                            }
                            if (relationExpression.checkOffset(offset)) {
                                getCacheChild(parentVal, i)?.let { child ->
                                    yield(TraversalCandidate(child, offset))
                                }
                            }
                            i++
                            offset++
                        }
                    }
                } else {
                    sequence {
                        getCacheChildren(parentVal)
                            .dropWhile { it != node }
                            .drop(1)
                            .forEachIndexed { offset, sibling ->
                                if (relationExpression.maxOffset?.let { offset > it } == true) {
                                    return@sequence
                                }
                                if (relationExpression.checkOffset(offset)) {
                                    yield(TraversalCandidate(sibling, offset))
                                }
                            }
                    }
                }
            } else {
                emptySequence()
            }
        }

        override fun traverseDescendants(
            node: AccessibilityNodeInfo,
            relationExpression: RelationExpression,
        ): Sequence<TraversalCandidate<AccessibilityNodeInfo>> = sequence {
            val visitedNodes = mutableSetOf(node)
            val stack = getCacheChildren(node).toMutableList()
            if (stack.isEmpty()) return@sequence
            stack.reverse()
            val tempNodes = mutableListOf<AccessibilityNodeInfo>()
            var offset = 0
            do {
                val top = stack.removeAt(stack.lastIndex)
                if (!visitedNodes.add(top)) continue
                if (relationExpression.checkOffset(offset)) {
                    yield(TraversalCandidate(top, offset))
                }
                offset++
                if (offset > MAX_DESCENDANTS_SIZE) {
                    return@sequence
                }
                relationExpression.maxOffset?.let { maxOffset ->
                    if (offset > maxOffset) return@sequence
                }
                for (childNode in getCacheChildren(top)) {
                    tempNodes.add(childNode)
                }
                if (tempNodes.isNotEmpty()) {
                    for (i in tempNodes.size - 1 downTo 0) {
                        stack.add(tempNodes[i])
                    }
                    tempNodes.clear()
                }
            } while (stack.isNotEmpty())
        }

        override fun getFastQueryDescendants(
            node: AccessibilityNodeInfo,
            fastQueryList: List<FastQuery>,
        ): Sequence<AccessibilityNodeInfo> = sequence {
            val yieldedKeys = mutableSetOf(getNodeKey(node))
            for (fastQuery in fastQueryList) {
                for (childNode in getFastQueryNodes(node, fastQuery)) {
                    if (yieldedKeys.add(getNodeKey(childNode))) {
                        yield(childNode)
                    }
                }
            }
        }
    }

    private val adapter = A11yNodeAdapter()

    fun querySelfOrSelector(
        node: AccessibilityNodeInfo,
        selector: Selector,
        options: MatchOptions,
    ): AccessibilityNodeInfo? {
        if (selector.isMatchRoot) {
            return selector.match(
                getCacheRoot() ?: return null,
                adapter,
                options
            )
        }
        selector.match(node, adapter, options)?.let {
            return it
        }
        return adapter.querySelector(node, selector, options)
    }

    fun queryRule(
        rule: ResolvedRule,
        node: AccessibilityNodeInfo,
    ): AccessibilityNodeInfo? {
        currentRule = rule
        try {
            val queryNode = if (rule.matchRoot) {
                getCacheRoot()
            } else {
                node
            } ?: return null
            var resultNode: AccessibilityNodeInfo? = null
            if (rule.anyMatches.isNotEmpty()) {
                for (selector in rule.anyMatches) {
                    resultNode = querySelfOrSelector(
                        queryNode,
                        selector,
                        rule.matchOptions,
                    )
                    if (resultNode != null) break
                }
                if (resultNode == null) return null
            }
            for (selector in rule.matches) {
                resultNode = querySelfOrSelector(
                    queryNode,
                    selector,
                    rule.matchOptions,
                ) ?: return null
            }
            for (selector in rule.excludeMatches) {
                querySelfOrSelector(
                    queryNode,
                    selector,
                    rule.matchOptions,
                )?.let { return null }
            }
            if (rule.excludeAllMatches.isNotEmpty()) {
                val allExclude = rule.excludeAllMatches.all {
                    querySelfOrSelector(
                        queryNode,
                        it,
                        rule.matchOptions,
                    ) == null
                }
                if (!allExclude) {
                    return null
                }
            }
            return resultNode
        } finally {
            currentRule = null
        }
    }
}

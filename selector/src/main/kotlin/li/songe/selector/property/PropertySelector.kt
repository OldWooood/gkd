package li.songe.selector.property

import li.songe.selector.FastQuery
import li.songe.selector.LogicalOperator
import li.songe.selector.MatchContext
import li.songe.selector.NodeAdapter

internal class PropertySelector(
    val at: Boolean,
    val name: String,
    val filters: List<PropertyExpression>,
) {
    private val matchAnyName = name.isEmpty() || name == "*"

    val comparisonExpressions: List<ComparisonExpression> by lazy {
        filters.flatMap(PropertyExpression::collectBinaryExpressions)
    }

    private fun <T : Any> matchName(node: T, adapter: NodeAdapter<T>): Boolean {
        if (matchAnyName) return true
        val str = adapter.getName(node) ?: return false
        if (str.length == name.length) {
            return str.contentEquals(name)
        } else if (str.length > name.length) {
            return str[str.length - name.length - 1] == '.' && str.endsWith(name)
        }
        return false
    }

    fun <T : Any> match(
        context: MatchContext<T>,
        adapter: NodeAdapter<T>,
    ): Boolean {
        if (!matchName(context.current, adapter)) return false
        var index = 0
        while (index < filters.size) {
            if (!filters[index].evaluate(context, adapter)) return false
            index++
        }
        return true
    }

    val fastQueryList: List<FastQuery>? by lazy {
        // 任一过滤器都是必要条件: And 子树逐叶收集必要条件, Or 子树全部可转时收集全部替代项
        val result = mutableListOf<FastQuery>()

        fun collect(expression: PropertyExpression) {
            when (expression) {
                is ComparisonExpression -> expToFastQuery(expression)?.let { result.add(it) }
                is LogicalExpression -> when (expression.operator) {
                    LogicalOperator.And -> {
                        collect(expression.left)
                        collect(expression.right)
                    }

                    LogicalOperator.Or -> {
                        val orExpressions = expression.collectOrFastQueryExpressions()
                        val converted = orExpressions?.map { expToFastQuery(it) }
                        if (converted != null && converted.all { it != null }) {
                            converted.filterNotNull().forEach { result.add(it) }
                        }
                    }
                }

                is NotExpression -> Unit
            }
        }

        filters.forEach { collect(it) }
        result.ifEmpty { null }
    }

    val usesPreviousContext: Boolean = filters.any(PropertyExpression::usesPreviousContext)

    val isMatchRoot: Boolean = filters.any { expression ->
        expression is ComparisonExpression &&
                expression.operator == CompareOperator.Equal &&
                ((expression.left is ValueExpression.Identifier &&
                        expression.left.name == "parent" &&
                        expression.right is ValueExpression.NullLiteral) ||
                        (expression.right is ValueExpression.Identifier &&
                                expression.right.name == "parent" &&
                                expression.left is ValueExpression.NullLiteral))
    }
}

private fun expToFastQuery(e: ComparisonExpression): FastQuery? {
    if (e.left !is ValueExpression.Identifier) return null
    if (e.right !is ValueExpression.StringLiteral) return null
    if (e.right.value.isEmpty()) return null
    return when (e.left.name) {
        "id" -> if (e.operator == CompareOperator.Equal) FastQuery.Id(e.right.value) else null
        "vid" -> if (e.operator == CompareOperator.Equal) FastQuery.Vid(e.right.value) else null
        "text" -> (e.operator as? FastQueryOperator)?.let { operator ->
            FastQuery.Text(e.right.value, operator)
        }

        else -> null
    }
}

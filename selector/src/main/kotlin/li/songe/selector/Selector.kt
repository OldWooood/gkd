package li.songe.selector

import li.songe.selector.engine.MatchSession
import li.songe.selector.engine.SelectorExpression
import li.songe.selector.engine.SelectorProgram
import li.songe.selector.syntax.PositionRecorder
import li.songe.selector.syntax.SelectorParser
import li.songe.selector.syntax.SelectorPrinter
import li.songe.selector.syntax.SelectorTokenizer

public class Selector internal constructor(
    private val expression: SelectorExpression,
    private val sourceMap: SelectorSourceMap?,
) {
    private val program = SelectorProgram.compile(expression, sourceMap)

    private val rendered: String by lazy { SelectorPrinter.render(expression) }

    override fun toString(): String = rendered

    public fun <T : Any> matchWithTrace(
        node: T,
        adapter: NodeAdapter<T>,
        options: MatchOptions = MatchOptions.default,
    ): SelectorMatch<T>? {
        return program.matchWithTrace(
            context = MatchContext(node),
            adapter = adapter,
            options = options,
        )
    }

    public fun <T : Any> match(
        node: T,
        adapter: NodeAdapter<T>,
        options: MatchOptions = MatchOptions.default,
    ): T? {
        return program.match(MatchContext(node), adapter, options)
    }

    internal fun <T : Any> match(
        node: T,
        adapter: NodeAdapter<T>,
        options: MatchOptions,
        session: MatchSession?,
    ): T? {
        return program.match(MatchContext(node), adapter, options, session)
    }

    internal val fastQueryList: List<FastQuery>
        get() = program.fastQueryList

    public val isMatchRoot: Boolean
        get() = program.isMatchRoot

    public fun isSlow(options: MatchOptions): Boolean = program.isSlow(options)

    public fun validateType(typeModel: SelectorTypeModel): SelectorTypeResult {
        val failure = program.validateType(typeModel.globalType)
            ?: return SelectorTypeResult.Success(this)
        return SelectorTypeResult.Failure(
            failure.toException(sourceMap?.rangeOf(failure.positionValue)),
        )
    }

    public companion object {
        /** Strict semantic compilation for matching-only callers. */
        public fun compile(source: String): SelectorCompileResult = try {
            SelectorCompileResult.Success(Selector(SelectorParser(source).readSelector(), null))
        } catch (error: SelectorSyntaxException) {
            SelectorCompileResult.Failure(error)
        }

        /** Strict semantic parsing with source positions and highlight tokens. */
        public fun parse(source: String): SelectorParseResult {
            val tokens = SelectorTokenizer.tokenize(source)
            val recorder = PositionRecorder()
            return try {
                val parsed = SelectorParser(source, recorder).readSelector()
                val recordedPositions = recorder.freeze()
                val selector = Selector(parsed, recordedPositions.sourceMap)
                SelectorParseResult.Success(
                    value = selector,
                    tokens = tokens,
                    positions = recordedPositions.positions,
                )
            } catch (error: SelectorSyntaxException) {
                SelectorParseResult.Failure(error, tokens, recorder.freezePositions())
            }
        }

        /** Tolerant lexical scanning for editors and syntax highlighters. */
        public fun tokenize(source: String): Array<out SelectorToken> =
            SelectorTokenizer.tokenize(source)
    }
}

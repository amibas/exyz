package net.exyz.app.ui.gallery

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.PopularScale
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode
import net.exyz.app.ui.navigation.CompactGalleryTopBar
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.hint
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.Rule
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalTestApi::class)
class DiscoveryReadabilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun narrowEnglish() = checkFilters(Locale.ENGLISH, 320, 2f)
    @Test fun narrowChinese() = checkFilters(Locale.SIMPLIFIED_CHINESE, 320, 2f)
    @Test fun ordinaryEnglish() = checkFilters(Locale.ENGLISH, 496, 1f)
    @Test fun ordinaryChinese() = checkFilters(Locale.SIMPLIFIED_CHINESE, 496, 1f)

    @Test fun phoneEnglish() = checkFilters(Locale.ENGLISH, 411, 1f)
    @Test fun phoneChinese() = checkFilters(Locale.SIMPLIFIED_CHINESE, 411, 1f)
    @Test fun phoneLargeEnglish() = checkFilters(Locale.ENGLISH, 411, 2f)
    @Test fun phoneLargeChinese() = checkFilters(Locale.SIMPLIFIED_CHINESE, 411, 2f)
    @Test fun compactEnglish() = checkFilters(Locale.ENGLISH, 320, 1f)
    @Test fun compactChinese() = checkFilters(Locale.SIMPLIFIED_CHINESE, 320, 1f)

    private fun checkFilters(locale: Locale, width: Int, scale: Float) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val resources = context.createConfigurationContext(config).resources
        val destination = Destination.Browse
        var sort by mutableStateOf(SortMode.NEWEST)
        var period by mutableStateOf(RankingPeriod.DAY)
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            CompositionLocalProvider(
                LocalResources provides resources,
                LocalDensity provides Density(1f, scale),
            ) {
                ExyzTheme {
                    Column(Modifier.width(width.dp).testTag("discovery")) {
                        CompactGalleryTopBar(
                            destination, destination.hint(sort, PopularScale.DAY),
                            openDrawer = {}, showMenu = true, today = null, refresh = {},
                            manageSubscriptions = null, display = GalleryDisplaySettings(),
                            useGlobal = true, updateDisplay = {}, updateUseGlobal = {},
                        )
                        DiscoveryFilters(sort, period, { sort = it }, { period = it })
                    }
                }
            }
        }
        // Density is fixed to 1 px/dp above, independently of the host test rule.
        val viewport = compose.onNodeWithTag("discovery").fetchSemanticsNode().boundsInRoot
        val measured = viewport.width
        check(measured == width.toFloat()) { "Expected $width px, measured $measured px" }
        fun layoutOf(id: Int): TextLayoutResult {
            val text = resources.getString(id)
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            check(!layout.hasVisualOverflow) {
                val lines = (0 until layout.lineCount).map { line ->
                    text.substring(layout.getLineStart(line), layout.getLineEnd(line))
                }
                "Clipped $text at $width dp, scale $scale, size ${layout.size}, " +
                    "constraints ${layout.layoutInput.constraints}, paragraph ${layout.multiParagraph.width} x " +
                    "${layout.multiParagraph.height}, width overflow ${layout.didOverflowWidth}, " +
                    "height overflow ${layout.didOverflowHeight}, lines $lines"
            }
            return layout
        }
        fun readable(id: Int): SemanticsNodeInteraction {
            layoutOf(id)
            return compose.onNodeWithText(resources.getString(id))
        }
        fun checkChoices(ids: List<Int>, selected: Int) {
            for (label in ids) {
                val choice = readable(label).assertHasClickAction()
                if (label == selected) choice.assertIsSelected() else choice.assertIsNotSelected()
                val button = choice.fetchSemanticsNode().boundsInRoot
                check(button.width >= 48 && button.height >= 48) { "Small target for $label: $button" }
                val text = compose.onNodeWithText(resources.getString(label), useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInRoot
                val expectedCenter = button.center.x + if (label == selected) 13 else 0
                check(kotlin.math.abs(text.center.x - expectedCenter) <= 1f) { "Off-center $text in $button" }
            }
            readable(destination.hint(sort, PopularScale.DAY))
        }
        fun selectAll(ids: List<Int>) {
            val first = readable(ids.first()).assertIsSelected()
            val buttons = ids.map { readable(it).fetchSemanticsNode().boundsInRoot }
            val rows = buttons.groupBy { it.top }.values
            // At 320 dp the 288 px content area leaves 139 px for four labels after
            // four check slots and insets (38 px each) and three shared borders.
            val expectedRows = when {
                scale == 2f -> 2
                width >= 411 -> 1
                ids.sumOf { kotlin.math.ceil(layoutOf(it).multiParagraph.maxIntrinsicWidth).toInt() } <= 139 -> 1
                else -> 2
            }
            check(rows.size == expectedRows) { "Unexpected layout at $width dp, scale $scale: $buttons" }
            for (row in rows) {
                check(row.size == ids.size / expectedRows)
                check(row.zipWithNext().all { (left, right) -> left.right <= right.left + 1f })
                check(kotlin.math.abs((row.first().left + row.last().right) / 2 - viewport.center.x) <= 1f)
            }
            compose.runOnIdle { check(input.requestInputMode(InputMode.Keyboard)) }
            first.performSemanticsAction(SemanticsActions.RequestFocus) { check(it()) }.assertIsFocused()
            for ((index, id) in ids.withIndex()) {
                val option = compose.onNodeWithText(resources.getString(id))
                if (index > 0) {
                    option.performKeyInput { pressKey(Key.Tab) }.assertIsFocused()
                    option.performKeyInput { pressKey(Key.Enter) }
                }
                checkChoices(ids, id)
            }
        }
        val sorts = listOf(R.string.newest, R.string.hot, R.string.ranking, R.string.most_saved)
        selectAll(sorts)
        readable(R.string.ranking).performClick()
        checkChoices(sorts, R.string.ranking)
        selectAll(listOf(R.string.rank_day, R.string.rank_week, R.string.rank_month, R.string.rank_all_time))
        readable(R.string.newest).performClick()
        checkChoices(sorts, R.string.newest)
        compose.onNodeWithText(resources.getString(R.string.rank_day)).assertDoesNotExist()
    }
}

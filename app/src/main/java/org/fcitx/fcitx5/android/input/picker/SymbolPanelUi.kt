/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.picker

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.RecentlyUsed
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.IconThemeManager
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs.KeyRippleMode
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.config.ButtonIconFile
import org.fcitx.fcitx5.android.input.font.FontProviders
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.GestureType
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.OnGestureListener
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.SymAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyDef
import org.fcitx.fcitx5.android.input.keyboard.ImageKeyView
import org.fcitx.fcitx5.android.input.keyboard.KeyView
import org.fcitx.fcitx5.android.input.keyboard.TextKeyView
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.fcitx.fcitx5.android.input.keyboard.borderedKeyBackgroundDrawable
import org.fcitx.fcitx5.android.input.keyboard.insetRadiusDrawable
import org.fcitx.fcitx5.android.input.keyboard.shadowedKeyBackgroundDrawable
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.input.popup.PopupActionListener
import org.fcitx.fcitx5.android.utils.alpha
import org.fcitx.fcitx5.android.utils.rippleDrawable
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui

/**
 * 键盘区内的符号、表情和颜文字浏览器。三种风格共享目录、按键、最近记录与上屏逻辑。
 * 天鹅风格参考 boomker/fcitx5-android 的顶部分组、表情分类图标和底部操作栏。
 */
@SuppressLint("ViewConstructor")
class SymbolPanelUi(
    override val ctx: Context,
    private val theme: Theme,
    private val catalogType: SymbolCatalogType,
    private val columns: Int,
    private val textSize: Float,
    private val policy: PickerPolicy,
    private val keyActionListener: KeyActionListener,
    private val popupActionListener: PopupActionListener,
    private val onSearchRequested: (SymbolPanelUi) -> Unit = {}
) : Ui {

    private companion object {
        /** [SymbolPanelStyle.Sidebar]：左栏宽度与行高，对齐 Foxy 的 `b(84)` 与 `b(40)`。 */
        const val SIDEBAR_WIDTH_DP = 84
        const val SIDEBAR_ITEM_HEIGHT_DP = 40
        const val UTILITY_ROW_HEIGHT_DP = 40

        const val GROUP_BAR_HEIGHT_DP = 40
        const val UTILITY_KEY_WIDTH_DP = 56
        const val TAB_MIN_WIDTH_DP = 48
        const val TAB_PADDING_H_DP = 12

        const val GRID_ITEM_HEIGHT_DP = 40
        const val SWAN_ITEM_HEIGHT_DP = 44
        const val SWAN_ACTION_HEIGHT_DP = 48
        const val EMOJI_CELL_WIDTH_DP = 38
        const val EMOJI_GROUP_WIDTH_DP = 40
        const val SECTION_HEIGHT_DP = 32
        const val GRID_KEY = 0
        const val GRID_HEADER = 1

        /** 每个面板保留最近十行记录，颜文字面板也按单列计算。 */
        const val RECENT_ROWS = 10

        /** 分组标签文字大小。 */
        const val TAB_TEXT_SIZE = 13f

        /** 图标主题使用文字 / emoji 时的功能键字号。 */
        const val UTILITY_KEY_TEXT_SIZE = 20f

        val DigitRange = '0'.code..'9'.code
        val FullWidthDigitRange = '０'.code..'９'.code
    }

    private val stylePref = AppPrefs.getInstance().symbols.symbolPanelStyle
    private val utilityKeyUpdates = mutableListOf<() -> Unit>()
    private val iconThemeChangeListener = IconThemeManager.OnIconThemeChangeListener {
        refreshThemedIcons()
    }
    private var listeningForIconTheme = false

    /** 当前已生效的风格；[applyStyle] 里从偏好重读。 */
    private var style: SymbolPanelStyle = stylePref.getValue()
    private val showsEmojiActions: Boolean
        get() = style == SymbolPanelStyle.Swan && catalogType != SymbolCatalogType.Symbols
    private val showsEmojiIcons: Boolean
        get() = showsEmojiActions && catalogType == SymbolCatalogType.Emoji

    /**
     * 当前生效的 catalog。**不缓存在本地**：用户可能在设置里切换自备 catalog，
     * 故每次 [rebuild] 都重新取（[SymbolCatalogs] 内部按「种类 + 所选文件」缓存）。
     */
    private var catalog: SymbolCatalog = SymbolCatalog(emptyList(), multiLine = false)

    private val recentlyUsed = RecentlyUsed(catalogType.recentKey, columns * RECENT_ROWS)

    private var groups: List<SymbolGroup> = emptyList()
    private var selectedIndex = 0
    private var filteredGroups: List<SymbolGroup> = emptyList()
    private var filterKey: Any? = null
    private var fontGeneration = -1L
    private var appearanceConfiguration: Configuration? = null
    private var hasRecent = false

    private val gridItemHeight: Int
        get() = ctx.dp(if (showsEmojiActions) SWAN_ITEM_HEIGHT_DP else GRID_ITEM_HEIGHT_DP)
    private val gridTextSize: Float get() = if (showsEmojiIcons) maxOf(textSize, 26f) else textSize
    private val gridAdapter = GridAdapter(::commit, popups = true)

    private sealed interface GridItem {
        data class Symbol(val raw: String) : GridItem
        data class Header(val text: String) : GridItem
    }

    private inner class GridAdapter(
        private val pick: (String) -> Unit,
        private val popups: Boolean
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var items: List<GridItem> = emptyList()
            set(value) {
                if (field == value) return
                field = value
                @Suppress("NotifyDataSetChanged")
                notifyDataSetChanged()
            }

        override fun getItemCount() = items.size

        override fun getItemViewType(position: Int): Int =
            if (items[position] is GridItem.Header) GRID_HEADER else GRID_KEY

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == GRID_HEADER) return HeaderHolder(TextView(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(SECTION_HEIGHT_DP))
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(10), 0, ctx.dp(10), 0)
                setTextColor(theme.keyTextColor)
                textSize = 14f
            })
            val keyView = TextKeyView(ctx, theme, KeyDef.Appearance.Text(
                displayText = "",
                textSize = gridTextSize,
                border = if (showsEmojiActions) KeyDef.Appearance.Border.Off else KeyDef.Appearance.Border.Default,
                margin = !showsEmojiActions
            ))
            keyView.id = View.generateViewId()
            keyView.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, gridItemHeight
            )
            return GridHolder(keyView)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val boundItems = items
            when (val item = boundItems[position]) {
                is GridItem.Header -> (holder as HeaderHolder).label.text = item.text
                is GridItem.Symbol -> (holder as GridHolder).bind(item.raw, popups) {
                    if (items === boundItems) pick(item.raw)
                }
            }
        }
    }

    private class HeaderHolder(val label: TextView) : RecyclerView.ViewHolder(label)

    private inner class GridHolder(private val keyView: TextKeyView) :
        RecyclerView.ViewHolder(keyView) {

        fun bind(raw: String, popups: Boolean, pick: () -> Unit) {
            val text = policy.transform(raw)
            keyView.mainText.text = text
            keyView.mainText.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                FontProviders.getFontSize("key_main_font", gridTextSize)
            )
            keyView.mainText.setFontTypeFace("key_main_font")
            keyView.setOnClickListener { pick() }
            if (!popups) return
            // 面板靠滚动翻页，不用滑动切页手势；但长按弹出的浮层要靠 Move/Up 驱动，
            // 接线方式与标准键盘的 KeyDef.Popup.Keyboard 分支一致。
            keyView.swipeEnabled = true
            keyView.onGestureListener = OnGestureListener { view, event ->
                view as KeyView
                when (event.type) {
                    GestureType.Move -> onPopupChangeFocus(view.id, event.x, event.y)
                    GestureType.Up -> if (event.cancelled) {
                        popupActionListener.onPopupAction(PopupAction.DismissAction(view.id))
                        false
                    } else onPopupTrigger(view.id)
                    else -> false
                }
            }
            keyView.setOnLongClickListener {
                val popup = policy.popup(raw)
                if (popup == null) {
                    false
                } else {
                    // 弹出键盘需要按键在屏幕上的实际位置
                    keyView.updateBounds()
                    // 网格装在 RecyclerView 里：不夺走父容器拦截，长按后上下移动会被当成
                    // 滚动并给按键发 ACTION_CANCEL，浮层刚出现就被取消
                    keyView.requestDisallowInterceptTouchEvent(true)
                    // 同一时刻只保留一个浮层；另一根手指按住的那个不在此列，否则多指
                    // 长按时会撤掉前一根手指的待选浮层，松手什么都不上屏
                    popupActionListener.onPopupAction(
                        PopupAction.DismissAllAction(exceptViewId = heldPopupKeyId(viewId = keyView.id))
                    )
                    popupActionListener.onPopupAction(
                        PopupAction.ShowKeyboardAction(keyView.id, popup, keyView.bounds)
                    )
                    // 必须返回 false：返回 true 会让 CustomGestureView 进入长按分支，
                    // 之后的 Move/Up 不再派发给 onGestureListener，浮层就无法滑动和收起
                    false
                }
            }
        }
    }

    private val sidebarAdapter = object : RecyclerView.Adapter<SidebarHolder>() {

        override fun getItemCount() = groups.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SidebarHolder {
            val label = AutoScaleTextView(ctx).apply {
                gravity = Gravity.CENTER
                scaleMode = AutoScaleTextView.Mode.Proportional
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (showsEmojiIcons) 18f else TAB_TEXT_SIZE)
                layoutParams = if (showsEmojiIcons) {
                    RecyclerView.LayoutParams(ctx.dp(EMOJI_GROUP_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT)
                } else if (style == SymbolPanelStyle.Sidebar) {
                    // 纵向分组栏：整列等宽、固定行高。
                    // 文字内边距要压过按键边距，否则文字会压在高亮边框上。
                    val h = ctx.dp(TAB_PADDING_H_DP)
                    val v = ctx.dp(2)
                    setPadding(h, v, h, v)
                    RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(SIDEBAR_ITEM_HEIGHT_DP)
                    )
                } else {
                    // 横向分组栏：宽度随文字、最小 48dp 便于点按，撑满底栏高度
                    maxLines = 1
                    minimumWidth = ctx.dp(TAB_MIN_WIDTH_DP)
                    val h = ctx.dp(TAB_PADDING_H_DP)
                    setPadding(h, 0, h, 0)
                    RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                isClickable = true
                isFocusable = true
                contentDescription = null
            }
            return SidebarHolder(label)
        }

        override fun onBindViewHolder(holder: SidebarHolder, position: Int) {
            holder.bind(position)
        }
    }

    private inner class SidebarHolder(private val label: AutoScaleTextView) :
        RecyclerView.ViewHolder(label) {

        fun bind(position: Int) {
            val active = position == selectedIndex
            val group = groups[position]
            label.text = if (showsEmojiIcons) emojiGroupIcon(group, position == 0 && hasRecent) else group.name
            label.contentDescription = group.name
            label.isSelected = active
            label.setTextColor(
                if (active) theme.accentKeyTextColor else theme.keyTextColor.alpha(0.65f)
            )
            label.background = if (showsEmojiIcons && active) {
                InsetDrawable(GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(theme.accentKeyBackgroundColor)
                }, ctx.dp(3))
            } else {
                tabFill(active)
            }
            label.setOnClickListener { selectGroup(position) }
        }
    }

    private fun emojiGroupIcon(group: SymbolGroup, recent: Boolean): String {
        if (recent) return "🕘"
        val first = group.symbols.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return group.name
        val codePoint = first.codePointAt(0)
        return if (codePoint in 0x1f1e6..0x1f1ff || codePoint == 0x1f3c1) "🏳️" else first
    }

    private lateinit var sidebarRecycler: RecyclerView
    private lateinit var gridRecycler: RecyclerView

    /** 与风格无关的外壳：切换风格时只替换它的子视图。 */
    private val rootContainer = FrameLayout(ctx).apply {
        setBackgroundColor(theme.keyboardColor)
    }

    override val root: View get() = rootContainer

    /**
     * 分组标签高亮的圆角（px），**等同于按键圆角**（`ThemePrefs.keyRadius`）。
     *
     * 符号面板里 ⌨ / ⌫ 两枚功能键复用 [KeyView]，圆角、按键边距、边框/阴影都来自
     * 按键体系；分组标签的选中高亮用同一套几何参数，看起来才和它们是同一种控件，
     * 也自然继承了「不贴边」——按键块本身就从格子里缩进了按键边距。
     */
    internal val tabCornerRadiusPx: Float
        get() = ctx.dp(ThemeManager.prefs.keyRadius.getValue().toFloat())

    /** 和按键一样的边距（px）：横向 [KeyView] 的按键间距，纵向同理，横屏取横屏那组。 */
    internal fun tabKeyMargins(): Pair<Int, Int> {
        val prefs = ThemeManager.prefs
        val landscape =
            ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val h = if (landscape) prefs.keyHorizontalMarginLandscape.getValue()
        else prefs.keyHorizontalMargin.getValue()
        val v = if (landscape) prefs.keyVerticalMarginLandscape.getValue()
        else prefs.keyVerticalMargin.getValue()
        return ctx.dp(h) to ctx.dp(v)
    }

    /**
     * 分组标签在「按键几何」下的背景下层（选中底色或按压高亮）。
     *
     * 直接复用按键的 drawable 构造器，和按键 `KeyView.applyStandardBackground` 同一条路径：
     * 按住键边框时是带描边的块，否则是带 1dp 底影的块；两种情况都从格子四边缩进按键边距，
     * 因此高亮范围与面板里的 ⌨ / ⌫ 完全一致，不会贴着格子边缘。
     */
    internal fun tabKeyBackground(@ColorInt bkgColor: Int): Drawable {
        val radius = tabCornerRadiusPx
        val (hMargin, vMargin) = tabKeyMargins()
        val shadowWidth = ctx.dp(1)
        return if (ThemeManager.prefs.keyBorderStroke.getValue()) {
            borderedKeyBackgroundDrawable(
                bkgColor, theme.keyShadowColor, radius, shadowWidth, hMargin, vMargin
            )
        } else {
            shadowedKeyBackgroundDrawable(
                bkgColor, theme.keyShadowColor, radius, shadowWidth, hMargin, vMargin
            )
        }
    }

    /** 按压/涟漪的形状：与按键高亮 mask 一致（同样缩进按键边距的圆角块）。 */
    private fun tabHighlightMask(@ColorInt color: Int): Drawable {
        val (hMargin, vMargin) = tabKeyMargins()
        return insetRadiusDrawable(hMargin, vMargin, tabCornerRadiusPx, color)
    }

    /**
     * 分组标签的背景：选中态是按键样式的底色块，未选中态只保留按压 / 涟漪反馈。
     *
     * 两种状态都套一层 [NoBackgroundPaddingDrawable]——按键几何的底色块是从格子四边缩进的
     * 层叠 drawable，它会把内缩量报成自己的 padding，而 `View` 会拿背景的 padding 顶掉自己
     * 的内边距，于是标签在「选中 / 未选中」之间切换时格子宽度会变（选中后变窄、文字被挤出
     * 高亮），包一层后格子尺寸只由 [SidebarHolder] 创建时设的内边距决定，切换状态不再抖动。
     */
    internal fun tabFill(active: Boolean): Drawable {
        val fill = when {
            active -> tabKeyBackground(theme.accentKeyBackgroundColor)
            // 涟漪用同形状的 mask 裁切，否则按下时涟漪会溢出到按键边距以外
            ThemeManager.prefs.keyRippleMode.getValue() != KeyRippleMode.None ->
                rippleDrawable(theme.keyPressHighlightColor, tabHighlightMask(Color.WHITE))

            else -> StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    tabHighlightMask(theme.keyPressHighlightColor)
                )
            }
        }
        return NoBackgroundPaddingDrawable(fill)
    }

    init {
        applyStyle()
        rebuild()
    }

    fun attach() {
        if (!listeningForIconTheme) {
            IconThemeManager.addOnChangedListener(iconThemeChangeListener)
            listeningForIconTheme = true
        }
        // Cached panels may have missed a theme change while detached.
        refreshThemedIcons()
    }

    fun detach() {
        if (!listeningForIconTheme) return
        IconThemeManager.removeOnChangedListener(iconThemeChangeListener)
        listeningForIconTheme = false
    }

    private fun refreshThemedIcons() {
        utilityKeyUpdates.forEach { it() }
    }

    // ---- 视图结构（按风格） ----

    private fun buildSidebarRecycler() = RecyclerView(ctx).apply {
        id = View.generateViewId()
        layoutManager = if (style != SymbolPanelStyle.Sidebar) {
            // 横向排列，分组较多时可左右拖动
            LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
        } else {
            LinearLayoutManager(ctx)
        }
        adapter = sidebarAdapter
        itemAnimator = null
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    private fun buildGridRecycler(items: GridAdapter = gridAdapter) = RecyclerView(ctx).apply {
        id = View.generateViewId()
        val layout = GridLayoutManager(ctx, if (showsEmojiActions && !showsEmojiIcons) 3 else columns)
        layout.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (items.items.getOrNull(position) is GridItem.Header) layout.spanCount else 1
        }
        layoutManager = layout
        adapter = items
        itemAnimator = null
        overScrollMode = View.OVER_SCROLL_NEVER
        if (showsEmojiIcons) {
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val available = right - left
                if (available <= 0 || (available == oldRight - oldLeft && bottom - top == oldBottom - oldTop)) {
                    return@addOnLayoutChangeListener
                }
                layout.spanCount = (available / ctx.dp(EMOJI_CELL_WIDTH_DP)).coerceIn(4, 16)
                if (items === gridAdapter && selectedIndex == 0) updateGroupItems()
            }
        }
    }

    /**
     * 构造分组栏底部（或底栏两端）的一个小功能键。
     *
     * 两个功能键共享图标主题的现有槽位，保留按键背景、圆角、边框与按压反馈。
     * 图标变化时只更新功能键，保留分组和网格的滚动位置。
     */
    private fun createUtilityKey(
        iconSlot: String,
        @DrawableRes fallbackIcon: Int,
        @StringRes descriptionRes: Int,
        action: KeyAction,
        repeat: Boolean = false
    ): FrameLayout {
        val container = FrameLayout(ctx)
        val update: () -> Unit = {
            val text = IconThemeManager.resolveIcon(iconSlot)?.takeUnless {
                ButtonIconFile.isFileIcon(it) || it.removePrefix("\uFEFF").trimStart().startsWith("<")
            }
            val key: KeyView = if (!text.isNullOrEmpty()) {
                TextKeyView(ctx, theme, KeyDef.Appearance.Text(
                    displayText = text,
                    textSize = UTILITY_KEY_TEXT_SIZE,
                    variant = KeyDef.Appearance.Variant.Alternative,
                    border = KeyDef.Appearance.Border.Default
                )).apply {
                    mainText.text = text
                    mainText.setTextSize(
                        TypedValue.COMPLEX_UNIT_SP,
                        FontProviders.getFontSize("key_main_font", UTILITY_KEY_TEXT_SIZE)
                    )
                    mainText.setFontTypeFace("key_main_font")
                }
            } else {
                ImageKeyView(ctx, theme, KeyDef.Appearance.Image(
                    src = fallbackIcon,
                    variant = KeyDef.Appearance.Variant.Alternative,
                    border = KeyDef.Appearance.Border.Default
                ), iconSlot = iconSlot)
            }
            key.apply {
                id = View.generateViewId()
                contentDescription = ctx.getString(descriptionRes)
                // 功能键不参与滑动切页/长按弹窗等键盘手势
                swipeEnabled = false
                onGestureListener = null
                val fire = { keyActionListener.onKeyAction(action, KeyActionListener.Source.Keyboard) }
                setOnClickListener { fire() }
                if (repeat) {
                    repeatEnabled = true
                    onRepeatListener = { fire() }
                }
            }
            container.removeAllViews()
            container.addView(key, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        utilityKeyUpdates.add(update)
        update()
        return container
    }

    // ⌨ 返回键盘 —— 与 Foxy 的 ly.j 对应
    private fun backToKeyboardKey() = createUtilityKey(
        iconSlot = "toolbar.virtual_keyboard",
        fallbackIcon = R.drawable.ic_baseline_keyboard_24,
        descriptionRes = R.string.back_to_keyboard,
        action = KeyAction.LayoutSwitchAction(TextKeyboard.Name)
    )

    // ⌫ 删除，长按连续删除 —— 与 Foxy 的 ly.k 对应
    private fun backspaceKey() = createUtilityKey(
        iconSlot = "keys.backspace",
        fallbackIcon = R.drawable.ic_baseline_backspace_24,
        descriptionRes = R.string.backspace,
        action = SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace)),
        repeat = true
    )

    /** 左：分组栏（纵向）+ 底部两枚功能键（均分 84dp）；右：符号网格。 */
    private fun buildSidebarLayout(): View {
        val utilityRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val gap = ctx.dp(1)
        listOf(backToKeyboardKey(), backspaceKey()).forEachIndexed { index, key ->
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            if (index > 0) lp.marginStart = gap
            utilityRow.addView(key, lp)
        }

        val sidebarColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                sidebarRecycler,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            addView(
                utilityRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(UTILITY_ROW_HEIGHT_DP)
                )
            )
        }

        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                sidebarColumn,
                LinearLayout.LayoutParams(
                    ctx.dp(SIDEBAR_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                gridRecycler,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            )
        }
    }

    private fun buildHorizontalGroupLayout(groupsOnTop: Boolean): View {
        val keyLp = {
            LinearLayout.LayoutParams(
                ctx.dp(UTILITY_KEY_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val groupBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(backToKeyboardKey(), keyLp())
            addView(
                sidebarRecycler,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            )
            addView(backspaceKey(), keyLp())
        }

        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val barParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(GROUP_BAR_HEIGHT_DP))
            if (groupsOnTop) addView(groupBar, barParams)
            addView(
                gridRecycler,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            if (!groupsOnTop) addView(groupBar, barParams)
        }
    }

    private fun buildSwanEmojiLayout(): View {
        val search = createSearchButton()
        val keys = listOf(
            backToKeyboardKey(),
            categoryKey("😀", R.string.symbol_panel_emoji, PickerWindow.Key.Emoji, showsEmojiIcons),
            categoryKey(":-)", R.string.symbol_panel_kaomoji, PickerWindow.Key.Kaomoji, !showsEmojiIcons),
            backspaceKey()
        )
        val actionSize = ctx.dp(SWAN_ACTION_HEIGHT_DP)
        val groupHeight = ctx.dp(GROUP_BAR_HEIGHT_DP)
        val footer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            keys.take(3).forEach { addView(it, LinearLayout.LayoutParams(actionSize, -1)) }
            addView(search, LinearLayout.LayoutParams(0, -1, 1f).apply {
                marginStart = ctx.dp(4)
                marginEnd = ctx.dp(4)
                topMargin = ctx.dp(6)
                bottomMargin = ctx.dp(6)
            })
            addView(keys.last(), LinearLayout.LayoutParams(actionSize, -1))
        }
        return object : LinearLayout(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = MeasureSpec.getSize(widthMeasureSpec)
                val height = MeasureSpec.getSize(heightMeasureSpec)
                if (width > 0) {
                    val keyWidth = minOf(actionSize, (width - ctx.dp(48)).coerceAtLeast(0) / keys.size)
                    keys.forEach { it.layoutParams.width = keyWidth }
                    val label = if (width - keys.size * keyWidth >= ctx.dp(96)) search.contentDescription else ""
                    if (search.text.toString() != label.toString()) search.text = label
                }
                if (height > 0) {
                    // Even a 100 dp floating keyboard needs a complete emoji row.
                    sidebarRecycler.layoutParams.height = minOf(groupHeight, height / 5)
                    footer.layoutParams.height = minOf(actionSize, height / 3)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            addView(sidebarRecycler, LinearLayout.LayoutParams(-1, groupHeight))
            addView(gridRecycler, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(footer, LinearLayout.LayoutParams(-1, actionSize))
        }
    }

    private fun createSearchButton() = TextView(ctx).apply {
        gravity = Gravity.CENTER
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        textSize = 14f
        contentDescription = ctx.getString(catalogType.searchHint)
        text = contentDescription
        setTextColor(theme.keyTextColor)
        val icon = ContextCompat.getDrawable(ctx, R.drawable.ic_baseline_search_24)?.mutate()?.apply {
            setTint(theme.altKeyTextColor)
            setBounds(0, 0, ctx.dp(16), ctx.dp(16))
        }
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawablePadding = ctx.dp(4)
        val fill = GradientDrawable().apply {
            cornerRadius = ctx.dp(20).toFloat()
            setColor(theme.keyBackgroundColor)
        }
        background = if (ThemeManager.prefs.keyRippleMode.getValue() == KeyRippleMode.None) fill
        else RippleDrawable(ColorStateList.valueOf(theme.keyPressHighlightColor), fill, null)
        setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
        isFocusable = true
        setOnClickListener { onSearchRequested(this@SymbolPanelUi) }
    }

    private fun categoryKey(
        icon: String,
        @StringRes description: Int,
        target: PickerWindow.Key,
        active: Boolean
    ) = AutoScaleTextView(ctx).apply {
        gravity = Gravity.CENTER
        scaleMode = AutoScaleTextView.Mode.Proportional
        textSize = 18f
        text = icon
        contentDescription = ctx.getString(description)
        isSelected = active
        isFocusable = true
        setTextColor(if (active) theme.accentKeyTextColor else theme.keyTextColor)
        background = tabFill(active)
        setOnClickListener {
            if (!active) keyActionListener.onKeyAction(
                KeyAction.PickerSwitchAction(target), KeyActionListener.Source.Keyboard
            )
        }
    }

    /** 重新创建 RecyclerView，使不同风格的标签和按键使用相符的布局参数。 */
    private fun applyStyle() {
        style = stylePref.getValue()
        utilityKeyUpdates.clear()
        rootContainer.removeAllViews()
        sidebarRecycler = buildSidebarRecycler()
        gridRecycler = buildGridRecycler()
        val content = when (style) {
            SymbolPanelStyle.Sidebar -> buildSidebarLayout()
            SymbolPanelStyle.BottomBar -> buildHorizontalGroupLayout(groupsOnTop = false)
            SymbolPanelStyle.Swan -> if (showsEmojiActions) buildSwanEmojiLayout() else buildHorizontalGroupLayout(groupsOnTop = true)
        }
        rootContainer.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        // 风格切换后分组列表没变，但网格内容要重新挂到新建的 recycler 上
        if (groups.isNotEmpty()) applySelectedGroup()
    }

    /**
     * 重新构建分组列表（语言、过滤偏好、所选 catalog 或最近使用变化后调用）。
     */
    fun rebuild() {
        val nextCatalog = SymbolCatalogs.get(catalogType)
        val nextKey = policy.invalidateKey()
        val nextFont = FontProviders.fontGeneration
        val configuration = ctx.resources.configuration
        val appearanceChanged = nextFont != fontGeneration || appearanceConfiguration != configuration
        val filterChanged = catalog !== nextCatalog || filterKey != nextKey || appearanceChanged
        val oldCatalogIndex = selectedIndex - if (hasRecent) 1 else 0
        if (filterChanged) {
            catalog = nextCatalog
            filterKey = nextKey
            filteredGroups = catalog.groups.mapNotNull { group ->
                val filtered = group.symbols.filter(policy::filter)
                if (filtered.isEmpty()) null else group.copy(symbols = filtered)
            }
        }
        val recent = recentlyUsed.items.filter(policy::filter)
        val nextHasRecent = recent.isNotEmpty() || showsEmojiActions
        val nextGroups = if (!nextHasRecent) filteredGroups else
            listOf(SymbolGroup(ctx.getString(R.string.symbol_panel_recent), recent)) + filteredGroups
        if (groups != nextGroups) {
            val wasEmpty = groups.isEmpty()
            groups = nextGroups
            // Adding/removing the recent tab must not select a different catalog group.
            selectedIndex = (if (wasEmpty) 0 else oldCatalogIndex + if (nextHasRecent) 1 else 0)
                .coerceIn(0, (groups.size - 1).coerceAtLeast(0))
            hasRecent = nextHasRecent
            @Suppress("NotifyDataSetChanged")
            sidebarAdapter.notifyDataSetChanged()
            applySelectedGroup()
        }
        if (filterChanged) {
            @Suppress("NotifyDataSetChanged")
            gridAdapter.notifyDataSetChanged() // also applies skin-tone and font-only changes
        }
        fontGeneration = nextFont
        appearanceConfiguration = Configuration(configuration)
    }

    /** Refresh recents each time; filter the catalog only when its inputs change. */
    fun refresh() {
        if (style != stylePref.getValue()) applyStyle()
        rebuild()
    }

    private fun selectGroup(index: Int) {
        if (index !in groups.indices) return
        selectedIndex = index
        @Suppress("NotifyDataSetChanged")
        sidebarAdapter.notifyDataSetChanged()
        // 横向分组栏：点到边缘半露的标签时，把它完整滑进视野。
        // 纵向分组栏不需要——标签是整行等宽的，点谁谁本来就完整可见。
        if (style != SymbolPanelStyle.Sidebar) {
            sidebarRecycler.smoothScrollToPosition(index)
        }
        applySelectedGroup()
    }

    private fun applySelectedGroup() {
        updateGroupItems()
        if (gridAdapter.itemCount > 0) gridRecycler.scrollToPosition(0)
    }

    private fun updateGroupItems() {
        val group = groups.getOrNull(selectedIndex)
        gridAdapter.items = when {
            group == null -> emptyList()
            showsEmojiIcons && hasRecent && selectedIndex == 0 -> recentEmojiItems(group)
            showsEmojiActions && group.symbols.isEmpty() ->
                listOf(GridItem.Header(ctx.getString(R.string.symbol_panel_no_recent)))
            else -> group.symbols.map { GridItem.Symbol(it) }
        }
    }

    private fun recentEmojiItems(recent: SymbolGroup): List<GridItem> = buildList {
        val visibleHeight = gridRecycler.height.takeIf { it > 0 } ?: (gridItemHeight * 3)
        val headerHeight = ctx.dp(SECTION_HEIGHT_DP)
        val showHeaders = visibleHeight >= gridItemHeight + headerHeight
        if (recent.symbols.isNotEmpty()) {
            if (showHeaders) add(GridItem.Header(recent.name))
            addAll(recent.symbols.map { GridItem.Symbol(it) })
        }
        val columns = (gridRecycler.layoutManager as GridLayoutManager).spanCount
        val contentHeight = if (showHeaders) visibleHeight - headerHeight else visibleHeight
        val capacity = (contentHeight / gridItemHeight) * columns
        if (recent.symbols.isEmpty() || recent.symbols.size < capacity) {
            filteredGroups.firstOrNull()?.let { group ->
                if (showHeaders) add(GridItem.Header(group.name))
                addAll(group.symbols.map { GridItem.Symbol(it) })
            }
        }
    }

    internal data class SearchResults(
        val view: RecyclerView,
        val catalog: SymbolCatalog,
        val initialItems: List<String>,
        val render: (List<String>) -> Unit
    )

    internal fun createSearchResults(pick: (String) -> Unit): SearchResults {
        val results = GridAdapter(pick, popups = false)
        val view = buildGridRecycler(results)
        val initialItems = gridAdapter.items.mapNotNull { (it as? GridItem.Symbol)?.raw }
        return SearchResults(view, catalog.copy(groups = filteredGroups), initialItems) { symbols ->
            results.items = symbols.map { GridItem.Symbol(it) }
            if (symbols.isNotEmpty()) view.scrollToPosition(0)
        }
    }

    fun scrollToTop() {
        gridRecycler.scrollToPosition(0)
        sidebarRecycler.scrollToPosition(selectedIndex.coerceAtLeast(0))
    }

    internal fun commit(raw: String) {
        val text = policy.transform(raw)
        keyActionListener.onKeyAction(KeyAction.CommitAction(text), KeyActionListener.Source.Keyboard)
        insertRecent(text)
    }

    private fun insertRecent(text: String) {
        // 单个数字（半角/全角）不进"最近使用"，否则面板一打开就被数字占满
        if (text.length == 1) {
            val code = text[0].code
            if (code in DigitRange || code in FullWidthDigitRange) return
        }
        recentlyUsed.insert(text)
    }

    private fun onPopupChangeFocus(viewId: Int, x: Float, y: Float): Boolean {
        val changeFocusAction = PopupAction.ChangeFocusAction(viewId, x, y)
        popupActionListener.onPopupAction(changeFocusAction)
        return changeFocusAction.outResult
    }

    private fun onPopupTrigger(viewId: Int): Boolean {
        val triggerAction = PopupAction.TriggerAction(viewId)
        popupActionListener.onPopupAction(triggerAction)
        val action = triggerAction.outAction
        if (action != null) {
            keyActionListener.onKeyAction(action, KeyActionListener.Source.Popup)
            when (action) {
                is KeyAction.CommitAction -> insertRecent(action.text)
                is KeyAction.FcitxKeyAction -> insertRecent(action.act)
                else -> {}
            }
        }
        // 浮层可能没有可触发的键（初始焦点落在补位格上），松手也必须收起，
        // 不能像修复前那样一直盖在面板上
        popupActionListener.onPopupAction(PopupAction.DismissAction(viewId))
        return action != null
    }

    /** 另一根手指正按住的网格按键 id；多指长按时用来保留那根手指的浮层。 */
    private fun heldPopupKeyId(viewId: Int): Int? {
        for (i in 0 until gridRecycler.childCount) {
            val child = gridRecycler.getChildAt(i)
            if (child is KeyView && child.id != viewId && child.isPressed) return child.id
        }
        return null
    }

    /**
     * 屏蔽背景自带 padding 的包装层，见 [tabFill]。
     *
     * 层叠 drawable（[shadowedKeyBackgroundDrawable] / [borderedKeyBackgroundDrawable] /
     * [RippleDrawable] / [InsetDrawable]）都会把内缩量报成 padding，`View.setBackground`
     * 会采用它；恒返回「没有 padding」后，标签的内边距就只由代码里 `setPadding` 决定，
     * 选中 / 未选中切换不会再改变格子宽度。
     */
    internal class NoBackgroundPaddingDrawable(inner: Drawable) : DrawableWrapper(inner) {
        override fun getPadding(padding: Rect): Boolean = false
    }
}

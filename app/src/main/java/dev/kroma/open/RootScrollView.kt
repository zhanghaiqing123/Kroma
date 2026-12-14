package dev.kroma.open

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.widget.ScrollView

/**
 * 整个 app 共用的滚动区。
 *
 * 系统默认的行为是：控件一拿到焦点，就把**整个**控件塞进屏幕（scrollToDescendant）。
 * 提示词框有 18 行高，于是：
 *  - 上面那行"模型选择"会被一直钉在屏幕里，挤掉提示词的可视区；
 *  - 点到最下面几行时，框会被往上推得更狠，那几行反而滑到键盘底下。
 *
 * 所以这里把提示词框的焦点滚动接管过来：不让系统自动滚，由提示词框自己算
 * ——只把点到的那一行放到可见区（底栏/键盘上面），而且慢慢地滚。
 */
internal class RootScrollView(ctx: Context) : ScrollView(ctx) {
    /** 这个控件获得焦点/移动光标时，不做系统的整块滚动（由外面自己算） */
    var manualFocusChild: View? = null

    override fun requestChildFocus(child: View?, focused: View?) {
        if (focused != null && focused === manualFocusChild) { super.requestChildFocus(child, null); return }
        super.requestChildFocus(child, focused)
    }

    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect?, immediate: Boolean): Boolean {
        if (child === manualFocusChild) return false
        return super.requestChildRectangleOnScreen(child, rectangle, immediate)
    }
}

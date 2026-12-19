package com.example.a3dcompare.ui.compare

import com.example.a3dcompare.data.commerce.Product
import com.example.a3dcompare.webengine.bridge.CompareSlot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 商品库里「准备比较」的两个商品。
 *
 * 之所以放在 AppContainer 而不是 ProductSection 的 remember 里：
 * 切到别的 Tab 时 ProductSection 会离开组合，`remember` 状态会丢；而这份选择必须
 * 跨越「商品库 → 对比页」存活。放在容器里也让对比页能直接读到同一份状态。
 */
data class CompareSelection(
    val a: Product? = null,
    val b: Product? = null
) {
    val isComplete: Boolean get() = a != null && b != null

    /** 该商品当前占据哪个槽位；null 表示没被选中。 */
    fun slotOf(productId: String): CompareSlot? = when (productId) {
        a?.id -> CompareSlot.A
        b?.id -> CompareSlot.B
        else -> null
    }
}

/**
 * 比较选择的状态容器。
 *
 * 规则：
 *  · 同一个商品不能同时占据 A 和 B（[select] / [toggle] 都会先判重）；
 *  · 两个槽位都满时再选新商品会替换 B，保证操作一定有反馈；
 *  · 商品被删除时由商品库调用 [remove] 清理，避免对比页拿到失效 ID。
 */
class CompareSelectionStore {

    private val _state = MutableStateFlow(CompareSelection())
    val state: StateFlow<CompareSelection> = _state.asStateFlow()

    val current: CompareSelection get() = _state.value

    /** 把商品放进第一个空槽位（已选过则忽略）。 */
    fun select(product: Product) {
        val selection = _state.value
        if (selection.slotOf(product.id) != null) return
        _state.value = when {
            selection.a == null -> selection.copy(a = product)
            selection.b == null -> selection.copy(b = product)
            // 两槽已满：替换 B，避免「点了没反应」
            else -> selection.copy(b = product)
        }
    }

    /** 列表卡片上的「加入比较」按钮：已选则取消，未选则加入。 */
    fun toggle(product: Product) {
        if (_state.value.slotOf(product.id) != null) {
            remove(product.id)
        } else {
            select(product)
        }
    }

    /** 商品被删除 / 取消选择时清理。 */
    fun remove(productId: String) {
        val selection = _state.value
        _state.value = when (productId) {
            selection.a?.id -> selection.copy(a = null)
            selection.b?.id -> selection.copy(b = null)
            else -> selection
        }
    }

    fun clear() {
        _state.value = CompareSelection()
    }
}

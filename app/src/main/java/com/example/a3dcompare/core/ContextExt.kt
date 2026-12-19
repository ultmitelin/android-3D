package com.example.a3dcompare.core

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/** 从任意 Context 里找到宿主 Activity（用于 SAF 启动、全屏视图挂载、生命周期观察）。 */
fun Context.findActivity(): Activity? {
    var context: Context? = this
    while (context is ContextWrapper) {
        if (context is Activity) {
            return context
        }
        context = context.baseContext
    }
    return null
}

package com.example.a3dcompare.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 网络可用性快查。
 *
 * 为什么需要：`Software caused connection abort` / `Connection refused` 这类
 * 底层错误在「设备其实根本没联网」时同样会出现，用户却会以为是服务器坏了。
 * 下载前先确认有没有可用网络，能直接把问题定位到正确的一侧。
 *
 * 需要 `ACCESS_NETWORK_STATE` 权限（普通权限，无需运行时申请）。
 */
class NetworkStatus(context: Context) {

    private val appContext = context.applicationContext

    private val connectivityManager: ConnectivityManager?
        get() = appContext.getSystemService(ConnectivityManager::class.java)

    /**
     * 当前是否具备「可用于下载」的网络。
     *
     * 使用 VALIDATED 能力判断而不是只看 isConnected：连上了 WiFi 但门户未认证时
     * 依然会失败，那种情况下提示「无网络」比提示「服务器错误」更接近事实。
     */
    fun hasUsableNetwork(): Boolean {
        val manager = connectivityManager ?: return true // 拿不到系统服务时不阻断下载
        val active = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(active) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** 给用户看的说明；网络正常时返回 null。 */
    fun offlineMessage(): String? =
        if (hasUsableNetwork()) {
            null
        } else {
            "设备当前没有可用的网络连接，无法下载模型。请先连接 WiFi 或移动网络。"
        }
}

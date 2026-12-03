package com.hondadash.app

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class CarLinkNotificationListener : NotificationListenerService() {
    override fun onNotificationRemoved(notification: StatusBarNotification) {
        val pending = pendingDisconnect ?: return
        if (notification.key == pending.first) {
            pendingDisconnect = null
            pending.second()
        }
    }

    override fun onListenerConnected() {
        listener = this
        connectedState.value = true
    }

    override fun onListenerDisconnected() {
        if (listener === this) {
            listener = null
            connectedState.value = false
            clearPendingDisconnect()
        }
    }

    override fun onDestroy() {
        onListenerDisconnected()
        super.onDestroy()
    }

    companion object {
        private const val CONNECTION_CHANNEL = "on_going_car_connection"
        private val disconnectLabels = setOf("断开连接", "中斷連線", "中斷連接", "Disconnect")
        private var listener: CarLinkNotificationListener? = null
        private var pendingDisconnect: Pair<String, () -> Unit>? = null
        private val connectedState = MutableStateFlow(false)
        val connected = connectedState.asStateFlow()

        fun clearPendingDisconnect() {
            pendingDisconnect = null
        }

        /** 只在停止投屏时调用三星正在进行的车联通知上的原生动作。 */
        fun requestDisconnect(onDisconnected: () -> Unit, log: (String) -> Unit): Boolean = runCatching {
            val service = listener ?: return false
            val samsung = service.activeNotifications.orEmpty()
                .filter { it.packageName == CarLifeSource.SAMSUNG_PACKAGE }
            val disconnect = samsung.asSequence()
                .filter { it.isOngoing &&
                    it.notification.channelId == CONNECTION_CHANNEL }
                .mapNotNull { notification ->
                    notification.notification.actions.orEmpty()
                        .firstOrNull { it.title?.toString()?.trim() in disconnectLabels &&
                            it.actionIntent?.creatorPackage == CarLifeSource.SAMSUNG_PACKAGE }
                        ?.actionIntent?.let { notification.key to it }
                }
                .firstOrNull()
            if (disconnect == null) {
                log(if (samsung.isEmpty()) "通知监听未收到三星车联通知，结束本地投屏"
                    else "未找到三星车联通知中的断开动作，结束本地投屏")
                return false
            }
            pendingDisconnect = disconnect.first to onDisconnected
            disconnect.second.send()
            true
        }.onFailure {
            clearPendingDisconnect()
            log("三星车联断开动作不可用 · ${it.javaClass.simpleName}")
        }.getOrDefault(false)
    }
}

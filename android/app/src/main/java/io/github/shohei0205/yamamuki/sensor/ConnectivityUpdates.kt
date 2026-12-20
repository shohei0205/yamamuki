// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.sensor

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 端末が通信できる状態か(圏外・機内モードでないか)を流す。
 * 圏外なら通信を試す前に分かるので、取得を控えてオフラインとして動かすのに使う。
 * つながっていると判定されても、電波が弱いなどで実際の通信は失敗することがある。
 */
fun connectivityUpdates(context: Context): Flow<Boolean> = networkUpdates(context) {
    it?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

/** Wi-Fi(か有線)で通信しているかを流す。地図(地理院タイル)を Wi-Fi 接続時だけ取る設定に使う。 */
fun wifiUpdates(context: Context): Flow<Boolean> = networkUpdates(context, ::isWifi)

/** 今、Wi-Fi(か有線)で通信しているか。 */
fun isOnWifi(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    return isWifi(manager.getNetworkCapabilities(manager.activeNetwork))
}

private fun isWifi(capabilities: NetworkCapabilities?): Boolean = capabilities != null &&
    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))

/** 既定のネットワークが [matches] に当てはまるかを流す。つながっていなければ null を渡す。 */
private fun networkUpdates(context: Context, matches: (NetworkCapabilities?) -> Boolean): Flow<Boolean> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)

    // 既定のネットワーク(Wi-Fi かモバイル通信)の変化を受け取る。失うと、ほかにつながる回線があれば onAvailable が続く。
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(matches(manager.getNetworkCapabilities(network)))
        }

        override fun onLost(network: Network) {
            trySend(matches(null))
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            trySend(matches(networkCapabilities))
        }
    }
    trySend(matches(manager.getNetworkCapabilities(manager.activeNetwork)))
    manager.registerDefaultNetworkCallback(callback)
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()

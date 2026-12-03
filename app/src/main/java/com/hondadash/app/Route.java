package com.hondadash.app;

import android.net.Network;

import java.net.Inet4Address;

/**
 * 一条到仪表的可用网络路由。
 *
 * <p>本田仪表自己当热点、手机加入，所以没有 Wi-Fi Direct 的设备身份可比对，
 * 一条路由就是「本机 IPv4 + 仪表 IPv4（网关）+ 绑定用的 Network」。
 */
public record Route(String name, String iface, Inet4Address local, Inet4Address remote, Network network) {
    @Override public String toString() {
        return name + " · " + iface + " " + local.getHostAddress() + " → " + remote.getHostAddress()
                + (network == null ? " · 无 Network 对象" : " · " + network);
    }
}

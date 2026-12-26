package com.thadinana.cam;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

/** Asks the Tailscale app to connect (its public CONNECT_VPN broadcast, the one automation apps use). */
final class Tailscale {
    private Tailscale() {}

    /** The Tailscale address (100.64.0.0/10 on a tun interface), or null when the VPN is down. */
    static String address() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                // mobile carriers also hand out 100.64/10, so only look at VPN (tun) interfaces
                if (!ni.isUp() || !ni.getName().startsWith("tun")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address)) continue;
                    byte[] b = a.getAddress();
                    if ((b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    static void connect(Context c) {
        try {
            Intent i = new Intent("com.tailscale.ipn.CONNECT_VPN");
            i.setPackage("com.tailscale.ipn");
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            c.sendBroadcast(i);
        } catch (Exception e) {
            Log.e("ThadiTailscale", "connect failed", e);
        }
    }
}

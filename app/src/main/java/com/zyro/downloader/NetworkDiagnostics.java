package com.zyro.downloader;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Connectivity snapshots and callback-driven recovery; never polls the network. */
public final class NetworkDiagnostics {
    public enum State { NO_ACTIVE_NETWORK, NO_INTERNET_CAPABILITY, INTERNET_UNVALIDATED, INTERNET_VALIDATED, UNKNOWN }

    private NetworkDiagnostics() { }

    public static State state(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return State.UNKNOWN;
            Network network = cm.getActiveNetwork();
            if (network == null) return State.NO_ACTIVE_NETWORK;
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return State.NO_INTERNET_CAPABILITY;
            }
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ? State.INTERNET_VALIDATED : State.INTERNET_UNVALIDATED;
        } catch (RuntimeException ignored) {
            return State.UNKNOWN;
        }
    }

    public static String label(State state) {
        if (state == null) return "UNKNOWN";
        switch (state) {
            case NO_ACTIVE_NETWORK: return "NO_ACTIVE_NETWORK";
            case NO_INTERNET_CAPABILITY: return "NO_INTERNET_CAPABILITY";
            case INTERNET_UNVALIDATED: return "INTERNET_UNVALIDATED";
            case INTERNET_VALIDATED: return "INTERNET_VALIDATED";
            default: return "UNKNOWN";
        }
    }

    public static boolean hasValidatedInternet(Context context) {
        return state(context) == State.INTERNET_VALIDATED;
    }

    /** Waits on Android's default-network callback; returns false on timeout/cancel. */
    public static boolean awaitValidated(Context context, BooleanSupplier cancelled, long timeoutMs)
            throws InterruptedException {
        if (hasValidatedInternet(context)) return true;
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        CountDownLatch ready = new CountDownLatch(1);
        AtomicBoolean registered = new AtomicBoolean(false);
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            private void check(NetworkCapabilities caps) {
                if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) ready.countDown();
            }
            @Override public void onAvailable(Network network) {
                check(cm.getNetworkCapabilities(network));
            }
            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                check(caps);
            }
        };
        try {
            cm.registerDefaultNetworkCallback(callback);
            registered.set(true);
            if (hasValidatedInternet(context)) ready.countDown();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (ready.getCount() > 0 && (cancelled == null || !cancelled.getAsBoolean())) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                if (ready.await(remaining, TimeUnit.NANOSECONDS)) break;
            }
            return ready.getCount() == 0 && (cancelled == null || !cancelled.getAsBoolean());
        } finally {
            if (registered.get()) {
                try { cm.unregisterNetworkCallback(callback); } catch (Exception ignored) { }
            }
        }
    }
}

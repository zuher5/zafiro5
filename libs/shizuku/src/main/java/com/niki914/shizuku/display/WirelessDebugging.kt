package com.niki914.shizuku.display

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.niki914.shizuku.internal.runCatchingCancellable
import com.niki914.shizuku.service.ShizukuUserServiceConnection
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.security.auth.x500.X500Principal

private const val LOCAL = "127.0.0.1"
private const val KEY_ALIAS = "zafiro.display.wireless"

private class LocalAdb(create: Boolean) : AbsAdbConnectionManager() {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(6, TimeUnit.SECONDS)
        setThrowOnUnauthorised(true)
        if (!store.containsAlias(KEY_ALIAS)) {
            check(create)
            val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setCertificateSubject(X500Principal("CN=Zafiro"))
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(spec)
                generateKeyPair()
            }
        }
    }

    override fun getDeviceName() = "Zafiro"
    override fun getCertificate(): Certificate = checkNotNull(store.getCertificate(KEY_ALIAS))
    override fun getPrivateKey(): PrivateKey = store.getKey(KEY_ALIAS, null) as PrivateKey
}

object WirelessDebugging {
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    suspend fun pair(port: Int, code: String): Boolean {
        if (!supported || port !in 1..65535 || !code.matches(Regex("[0-9]{6}"))) return false
        return runCatchingCancellable {
            withTimeoutOrNull(20_000L) {
                runInterruptible(Dispatchers.IO) { LocalAdb(create = true).pair(LOCAL, port, code) }
            } == true
        }.getOrDefault(false)
    }

    private suspend fun discover(context: Context): Int? {
        val found = CompletableDeferred<Int>()
        val browser = AdbMdns(context, AdbMdns.SERVICE_TYPE_TLS_CONNECT) { _, port ->
            if (port in 1..65535) found.complete(port)
        }
        return try {
            browser.start()
            withTimeoutOrNull(4_000L) { found.await() }
        } finally {
            browser.stop()
        }
    }

    internal suspend fun bind(context: Context, port: Int?): ShizukuUserServiceConnection<IShizukuVirtualDisplayService>? {
        if (!supported) return null
        val target = port ?: discover(context) ?: return null
        require(target in 1..65535)
        val client = withContext(Dispatchers.IO) { LocalAdb(create = false) }
        var stream: AdbStream? = null
        var handedOff = false
        try {
            if (!runInterruptible(Dispatchers.IO) { client.connect(LOCAL, target) }) return null
            val pkg = context.packageName
            val action = "$pkg.display.${UUID.randomUUID()}"
            val result = CompletableDeferred<IBinder>()
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != action) return
                    if (Build.VERSION.SDK_INT >= 34 && sentFromUid != -1 && sentFromUid != 2000) return
                    intent.extras?.getBinder(WirelessDisplayMain.BINDER_KEY)?.let { result.complete(it) }
                }
            }
            val filter = IntentFilter(action)
            val senderPermission = android.Manifest.permission.DUMP
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, senderPermission, null, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter, senderPermission, null)
            }
            val binder = try {
                val apk = context.applicationInfo.sourceDir
                require('\'' !in apk && pkg.matches(Regex("[A-Za-z0-9_.]+")))
                val entry = WirelessDisplayMain::class.java.name
                val launch = "shell:CLASSPATH='$apk' app_process /system/bin $entry $pkg ${Process.myUid()} $action"
                withTimeoutOrNull(10_000L) {
                    stream = runInterruptible(Dispatchers.IO) { client.openStream(launch) }
                    result.await()
                } ?: return null
            } finally {
                context.unregisterReceiver(receiver)
            }
            val handle = object : ShizukuUserServiceConnection<IShizukuVirtualDisplayService> {
                override val service = IShizukuVirtualDisplayService.Stub.asInterface(binder)
                override val isAlive: Boolean get() = binder.isBinderAlive && client.isConnected && stream?.isClosed == false
                override fun close() {
                    runCatchingCancellable { stream?.close() }
                    client.disconnect()
                }
            }
            handedOff = true
            return handle
        } finally {
            if (!handedOff) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                runCatchingCancellable { stream?.close() }
                runCatchingCancellable { client.disconnect() }
            }
        }
    }
}

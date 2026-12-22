package dev.prism

import android.net.Uri
import android.security.keystore.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import androidx.lifecycle.*
import java.io.*
import java.security.KeyStore
import java.util.UUID
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*

private const val keyName = "prism-v1"
internal const val limit = 16 * 1024 * 1024

private fun vaultKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(keyName, null) as? SecretKey)?.let {
        return it
    }
    return KeyGenerator.getInstance("AES", "AndroidKeyStore")
        .apply {
            init(
                KeyGenParameterSpec.Builder(
                        keyName,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setUserAuthenticationRequired(true)
                    .apply {
                        if (android.os.Build.VERSION.SDK_INT >= 30)
                            setUserAuthenticationParameters(
                                30,
                                KeyProperties.AUTH_BIOMETRIC_STRONG or
                                    KeyProperties.AUTH_DEVICE_CREDENTIAL,
                            )
                        else {
                            @Suppress("DEPRECATION")
                            setUserAuthenticationValidityDurationSeconds(30)
                        }
                    }
                    .build()
            )
        }
        .generateKey()
}

fun seal(key: SecretKey, id: String, data: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    cipher.updateAAD(id.toByteArray())
    return cipher.iv + cipher.doFinal(data)
}

fun unseal(key: SecretKey, id: String, data: ByteArray): ByteArray {
    require(data.size in 28..limit + 28)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
    cipher.updateAAD(id.toByteArray())
    return cipher.doFinal(data, 12, data.size - 12)
}

data class VerifiedSeal(val file: File, val source: List<Byte>, val encrypted: List<Byte>)

private fun sealImport(ctx: MainActivity, root: File, uri: Uri): VerifiedSeal {
    val plain =
        requireNotNull(ctx.contentResolver.openInputStream(uri)).use { stream ->
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(65536)
            while (true) {
                val n = stream.read(chunk)
                if (n < 0) break
                require(buffer.size() + n <= limit)
                buffer.write(chunk, 0, n)
            }
            buffer.toByteArray()
        }
    val key = vaultKey()
    val file = File(root, UUID.randomUUID().toString() + ".bin")
    val tmp = File(root, file.name + ".part")
    try {
        tmp.outputStream().use {
            it.write(seal(key, file.name, plain))
            it.fd.sync()
        }
        check(unseal(key, file.name, tmp.readBytes()).contentEquals(plain))
        check(tmp.renameTo(file))
        return VerifiedSeal(file, digest(plain.inputStream()), digest(file.inputStream()))
    } finally {
        plain.fill(0)
        tmp.delete()
    }
}

@Composable
fun Vault(
    ctx: MainActivity,
    timeoutSeconds: Int,
    incoming: Item? = null,
    verified: (VerifiedSeal) -> Unit = {},
    close: () -> Unit,
) {
    val root = File(ctx.noBackupFilesDir, "sealed")
    var entries by remember { mutableStateOf<List<File>?>(null) }
    var status by remember { mutableStateOf("") }
    var export by remember { mutableStateOf<File?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) entries = null
        }
        ctx.lifecycle.addObserver(observer)
        onDispose { ctx.lifecycle.removeObserver(observer) }
    }
    fun authenticate(after: () -> Unit = {}, task: () -> Unit) {
        val prompt =
            BiometricPrompt(
                ctx,
                ctx.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationError(code: Int, msg: CharSequence) {
                        status = msg.toString()
                    }

                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult
                    ) {
                        scope.launch {
                            working = true
                            try {
                                val list =
                                    withContext(Dispatchers.IO) {
                                        root.mkdirs()
                                        task()
                                        root.listFiles()?.filter { it.extension == "bin" }.orEmpty()
                                    }
                                if (ctx.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                    entries = list
                                status = "Verified"
                                if (ctx.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                    after()
                                working = false
                                delay(timeoutSeconds * 1000L)
                                if (entries === list) entries = null
                            } catch (e: Exception) {
                                status =
                                    "Operation failed. Keep the original and check device lock and storage."
                            } finally {
                                working = false
                            }
                        }
                    }
                },
            )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Confirm vault access")
                .setAllowedAuthenticators(
                    if (android.os.Build.VERSION.SDK_INT >= 30)
                        androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    else
                        androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL or
                            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
                )
                .build()
        )
    }
    val choose =
        rememberLauncherForActivityResult(OpenDocument()) { uri: Uri? ->
            if (uri?.scheme == "content") authenticate { sealImport(ctx, root, uri) }
        }
    val save =
        rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
            val file = export
            if (uri?.scheme == "content" && file != null)
                authenticate {
                    val plain = unseal(vaultKey(), file.name, file.readBytes())
                    try {
                        requireNotNull(ctx.contentResolver.openOutputStream(uri)).use {
                            it.write(plain)
                        }
                        check(
                            digest(plain.inputStream()) ==
                                digest(requireNotNull(ctx.contentResolver.openInputStream(uri)))
                        )
                    } finally {
                        plain.fill(0)
                    }
                }
        }
    Dialog(close, DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Pane(scene = null) {
            val scroll = rememberLazyListState()
            LazyColumn(Modifier.padding(22.dp), state = scroll, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Lock, null, tint = palette.primary)
                        Text(
                            "Private vault",
                            Modifier.weight(1f).padding(start = 10.dp),
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Tool("Lock and close", Icons.Default.Close, action = close)
                    }
                    Text(
                        "Encrypted copies up to 16 MiB. Originals remain visible. No recovery after uninstall or key loss. Exports are readable copies. Keep track of file extensions.",
                        Modifier.padding(vertical = 12.dp),
                        color = palette.onSurfaceVariant,
                    )
                    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (status.isNotBlank()) Text(status)
                    if (incoming != null) {
                        Text(
                            "Encrypt " +
                                incoming.name +
                                " and verify the copy before reviewing removal of the original."
                        )
                        Button(
                            {
                                var receipt: VerifiedSeal? = null
                                authenticate(after = { receipt?.let(verified) }) {
                                    receipt = sealImport(ctx, root, incoming.id)
                                }
                            },
                            enabled = !working,
                        ) {
                            Text("Authenticate and encrypt")
                        }
                    } else if (entries == null)
                        Button(
                            { authenticate { vaultKey() } },
                            Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            enabled = !working,
                        ) {
                            Text("Unlock")
                        }
                    else
                        ActionRow("Import copy", Icons.Default.AddCircle) {
                            choose.launch(arrayOf("*/*"))
                        }
                }
                items(entries.orEmpty(), key = { it.name }) { file ->
                    ActionRow("Export " + file.name.take(8), Icons.Default.Share) {
                        export = file
                        save.launch("Export.bin")
                    }
                }
            }
            val count = entries?.size ?: 0
            if (count > 1) FastScroll(scroll, 22.dp, 22.dp) {
                "${it.coerceIn(1, count)} of $count"
            }
        }
    }
}

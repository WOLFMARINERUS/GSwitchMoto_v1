package com.example.gswitchmoto

import android.content.Context
import android.os.Build
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.PrivateKeyUsageExtension
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.Random
import java.util.concurrent.TimeUnit

/** Local ADB client for pairing with the phone's built-in Wireless debugging service. */
class LocalAdbManager private constructor(context: Context) : AbsAdbConnectionManager() {
    private val appContext = context.applicationContext
    private val keyFile = File(appContext.filesDir, "local-adb/identity.pk8")
    private val certificateFile = File(appContext.filesDir, "local-adb/identity.der")
    private val identity: Pair<PrivateKey, Certificate> = loadOrCreateIdentity()

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(10, TimeUnit.SECONDS)
    }

    override fun getPrivateKey(): PrivateKey = identity.first

    override fun getCertificate(): Certificate = identity.second

    override fun getDeviceName(): String = "GSwitch Moto"

    fun pairWithCode(host: String, port: Int, code: String) {
        require(port in 1..65535) { "Некорректный порт сопряжения" }
        require(code.length == 6 && code.all(Char::isDigit)) { "Код сопряжения должен содержать 6 цифр" }
        pair(host, port, code)
    }

    fun connectToLocalAdb(): Boolean = connectTls(appContext, 10_000)

    fun runShell(command: String): String {
        require(command.isNotBlank())
        openStream("shell:$command").use { stream ->
            val input = stream.openInputStream()
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            try {
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            } catch (e: java.io.IOException) {
                // libadb 3.1.1 reports the peer's normal CLSE as "Stream closed"
                // after a short shell command has already sent its output.
                if (output.size() == 0) throw e
            }
            return output.toString(Charsets.UTF_8.name()).trim()
        }
    }

    fun runPrivilegedAction(action: String, argument: String = ""): String {
        val apkPath = appContext.applicationInfo.sourceDir
        val safeAction = action.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        val safeArgument = argument.filter { it.isLetterOrDigit() || it == '-' }
        require(safeAction.isNotEmpty())
        val suffix = if (safeArgument.isEmpty()) "" else " $safeArgument"
        val command = "CLASSPATH=$apkPath app_process /system/bin com.example.gswitchmoto.ShellActionRunner $safeAction$suffix"
        return runShell(command)
    }

    private fun loadOrCreateIdentity(): Pair<PrivateKey, Certificate> {
        if (keyFile.isFile && certificateFile.isFile) {
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            val certificate = certificateFile.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
            return key to certificate
        }

        val directory = keyFile.parentFile ?: error("Нет каталога для ключа ADB")
        check(directory.mkdirs() || directory.isDirectory) { "Не удалось создать каталог ключа ADB" }
        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom())
        }.generateKeyPair()

        val algorithm = "SHA512withRSA"
        val subject = X500Name("CN=GSwitch Moto")
        val now = Date()
        val notAfter = Date(now.time + TimeUnit.DAYS.toMillis(3650))
        val extensions = CertificateExtensions().apply {
            set("SubjectKeyIdentifier", SubjectKeyIdentifierExtension(KeyIdentifier(keyPair.public).identifier))
            set("PrivateKeyUsage", PrivateKeyUsageExtension(now, notAfter))
        }
        val info = X509CertInfo().apply {
            set("version", CertificateVersion(2))
            set("serialNumber", CertificateSerialNumber(Random().nextInt() and Int.MAX_VALUE))
            set("algorithmID", CertificateAlgorithmId(AlgorithmId.get(algorithm)))
            set("subject", CertificateSubjectName(subject))
            set("key", CertificateX509Key(keyPair.public))
            set("validity", CertificateValidity(now, notAfter))
            set("issuer", CertificateIssuerName(subject))
            set("extensions", extensions)
        }
        val certificate = X509CertImpl(info).apply { sign(keyPair.private, algorithm) }
        keyFile.writeBytes(keyPair.private.encoded)
        certificateFile.writeBytes(certificate.encoded)
        return keyPair.private to certificate
    }

    companion object {
        @Volatile private var instance: LocalAdbManager? = null

        fun get(context: Context): LocalAdbManager = instance ?: synchronized(this) {
            instance ?: LocalAdbManager(context).also { instance = it }
        }
    }
}

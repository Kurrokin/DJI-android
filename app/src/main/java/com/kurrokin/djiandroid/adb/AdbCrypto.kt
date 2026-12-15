package com.kurrokin.djiandroid.adb

import android.util.Base64
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * ADB authentication key material and token signing, in the format the Android
 * adbd daemon expects.
 *
 * adbd sends a 20-byte random token; the host signs it with its RSA private key
 * using PKCS#1 v1.5 over a SHA-1 DigestInfo, and sends its public key in Android's
 * "mincrypt" format so the goggles can show the one-time "Allow USB debugging?"
 * prompt on their own screen. This is the standard, long-documented ADB auth; this
 * is an independent implementation (see THIRD_PARTY.md).
 */
class AdbCrypto private constructor(val keyPair: KeyPair) {

    companion object {
        private const val KEY_LENGTH_BITS = 2048
        private const val KEY_LENGTH_WORDS = KEY_LENGTH_BITS / 32   // 64

        // SHA-1 DigestInfo prefix (ASN.1), as RSA_sign(NID_sha1, ...) prepends.
        private val SHA1_DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )

        /** Full EMSA-PKCS1-v1.5 pad for a 2048-bit key, leaving room for the 20-byte token. */
        private val SIGNATURE_PADDING: ByteArray by lazy {
            val out = ByteArray(256 - 20)
            var i = 0
            out[i++] = 0x00; out[i++] = 0x01
            while (i < out.size - SHA1_DIGEST_INFO.size - 1) out[i++] = 0xFF.toByte()
            out[i++] = 0x00
            System.arraycopy(SHA1_DIGEST_INFO, 0, out, i, SHA1_DIGEST_INFO.size)
            out
        }

        /** Load the persisted key pair, or generate and persist a fresh one. */
        fun loadOrCreate(dir: File): AdbCrypto {
            val priv = File(dir, "adbkey")
            val pub = File(dir, "adbkey.pub")
            if (priv.exists() && pub.exists()) {
                try {
                    val kf = KeyFactory.getInstance("RSA")
                    val privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes())) as RSAPrivateKey
                    val publicKey = kf.generatePublic(X509EncodedKeySpec(pub.readBytes())) as RSAPublicKey
                    return AdbCrypto(KeyPair(publicKey, privateKey))
                } catch (_: Exception) { /* fall through and regenerate */ }
            }
            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(KEY_LENGTH_BITS)
            val kp = gen.generateKeyPair()
            dir.mkdirs()
            priv.writeBytes(kp.private.encoded)
            pub.writeBytes(kp.public.encoded)
            return AdbCrypto(kp)
        }
    }

    /** Sign the 20-byte adbd token. */
    fun signToken(token: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keyPair.private)
        return cipher.doFinal(SIGNATURE_PADDING + token)
    }

    /** Public key as the AUTH RSAPUBLICKEY payload: base64(mincrypt struct) + " name\0". */
    fun publicKeyPayload(name: String = "dji-android@kurrokin"): ByteArray {
        val pub = keyPair.public as RSAPublicKey
        val n = pub.modulus
        val b32 = BigInteger.ONE.shiftLeft(32)
        val r = BigInteger.ONE.shiftLeft(KEY_LENGTH_WORDS * 32)     // 2^2048
        val rr = r.modPow(BigInteger.valueOf(2), n)                 // R^2 mod N
        val n0inv = b32.subtract(n.mod(b32).modInverse(b32))        // -N^-1 mod 2^32

        val buf = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(KEY_LENGTH_WORDS)
        buf.putInt(n0inv.toLong().toInt())
        putLittleEndianWords(buf, n)
        putLittleEndianWords(buf, rr)
        buf.putInt(pub.publicExponent.toInt())

        val b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP)
        return ("$b64 $name\u0000").toByteArray(Charsets.US_ASCII)
    }

    private fun putLittleEndianWords(buf: ByteBuffer, value: BigInteger) {
        val mask = BigInteger.valueOf(0xFFFFFFFFL)
        for (i in 0 until KEY_LENGTH_WORDS) {
            val word = value.shiftRight(32 * i).and(mask).toLong()
            buf.putInt(word.toInt())
        }
    }
}

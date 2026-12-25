// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.oiw.OIWObjectIdentifiers
import org.bouncycastle.asn1.pkcs.MacData
import org.bouncycastle.asn1.pkcs.PBES2Parameters
import org.bouncycastle.asn1.pkcs.PBKDF2Params
import org.bouncycastle.asn1.pkcs.PKCS12PBEParams
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.crypto.BlockCipher
import org.bouncycastle.crypto.CipherParameters
import org.bouncycastle.crypto.ExtendedDigest
import org.bouncycastle.crypto.PBEParametersGenerator
import org.bouncycastle.crypto.digests.SHA1Digest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHA384Digest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.engines.DESedeEngine
import org.bouncycastle.crypto.engines.RC2Engine
import org.bouncycastle.crypto.generators.PKCS12ParametersGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.io.CipherInputStream
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.CBCBlockCipher
import org.bouncycastle.crypto.paddings.PaddedBufferedBlockCipher
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.operator.InputDecryptor
import org.bouncycastle.operator.InputDecryptorProvider
import org.bouncycastle.operator.OperatorCreationException
import java.io.InputStream
import java.math.BigInteger
import java.security.MessageDigest

/** A PKCS#12 file asks for a protection this app does not know. */
internal class UnsupportedProtectionException(what: String) : OperatorCreationException(what)

/** A password as PKCS#12's own way of making keys takes it ([own]), and as today's does ([utf8]). */
internal class Pkcs12Password private constructor(val own: ByteArray, val utf8: ByteArray) {
    companion object {
        /** The ways programs write [password]: an empty one as an empty text with its end, or as nothing at all. */
        fun waysToWrite(password: CharArray): List<Pkcs12Password> {
            val utf8 = PBEParametersGenerator.PKCS5PasswordToUTF8Bytes(password)
            val own = PBEParametersGenerator.PKCS12PasswordToBytes(password)
            return if (password.isEmpty()) listOf(ByteArray(2), own).map { Pkcs12Password(it, utf8) } else listOf(Pkcs12Password(own, utf8))
        }
    }
}

/**
 * How PKCS#12 files are protected with [password]: as older programs do it (Triple DES or RC2, with keys made in PKCS#12's own
 * way) and as today's do (AES, with keys from PBKDF2).
 */
internal class Pkcs12Protection(private val password: Pkcs12Password) : InputDecryptorProvider {
    /** Whether [check], the file's check of its password, agrees that this is the one its [content] was written with. */
    fun isRight(check: MacData, content: ByteArray): Boolean {
        val digest = digestOf(check.mac.algorithmId.algorithm)
        val generator = PKCS12ParametersGenerator(digest)
        generator.init(password.own, check.salt, reasonable(check.iterationCount))
        val mac = HMac(digestOf(check.mac.algorithmId.algorithm))
        mac.init(generator.generateDerivedMacParameters(digest.digestSize * Byte.SIZE_BITS))
        mac.update(content, 0, content.size)
        val found = ByteArray(mac.macSize).also { mac.doFinal(it, 0) }
        return MessageDigest.isEqual(found, check.mac.digest)
    }

    override fun get(algorithm: AlgorithmIdentifier): InputDecryptor {
        val older = OLDER[algorithm.algorithm]
        val (engine, parameters) = when {
            older != null -> older.engine() to olderKey(algorithm, older.keyBits)
            algorithm.algorithm == PKCSObjectIdentifiers.id_PBES2 -> AESEngine.newInstance() to newerKey(algorithm)
            else -> throw UnsupportedProtectionException("${algorithm.algorithm}")
        }
        val cipher = PaddedBufferedBlockCipher(CBCBlockCipher.newInstance(engine)).apply { init(false, parameters) }
        return object : InputDecryptor {
            override fun getAlgorithmIdentifier(): AlgorithmIdentifier = algorithm

            override fun getInputStream(encrypted: InputStream): InputStream = CipherInputStream(encrypted, cipher)
        }
    }

    private fun olderKey(algorithm: AlgorithmIdentifier, keyBits: Int): CipherParameters {
        val derivation = PKCS12PBEParams.getInstance(algorithm.parameters)
        val generator = PKCS12ParametersGenerator(SHA1Digest())
        generator.init(password.own, derivation.iv, reasonable(derivation.iterations))
        return generator.generateDerivedParameters(keyBits, OLDER_BLOCK_BITS)
    }

    private fun newerKey(algorithm: AlgorithmIdentifier): CipherParameters {
        val scheme = PBES2Parameters.getInstance(algorithm.parameters)
        val cipher = scheme.encryptionScheme
        val function = scheme.keyDerivationFunc
        val keyBits = AES_KEY_BITS[cipher.algorithm] ?: throw UnsupportedProtectionException("${cipher.algorithm}")
        if (function.algorithm != PKCSObjectIdentifiers.id_PBKDF2) throw UnsupportedProtectionException("${function.algorithm}")
        val derivation = PBKDF2Params.getInstance(function.parameters)
        val generator = PKCS5S2ParametersGenerator(digestOf(derivation.prf.algorithm))
        generator.init(password.utf8, derivation.salt, reasonable(derivation.iterationCount))
        return ParametersWithIV(generator.generateDerivedParameters(keyBits), ASN1OctetString.getInstance(cipher.parameters).octets)
    }

    /** A cipher of the older ways, with its key's length. */
    private class Older(val keyBits: Int, val engine: () -> BlockCipher)

    private companion object {
        const val OLDER_BLOCK_BITS = 64

        val OLDER = mapOf(
            PKCSObjectIdentifiers.pbeWithSHAAnd3_KeyTripleDES_CBC to Older(192, ::DESedeEngine),
            PKCSObjectIdentifiers.pbeWithSHAAnd2_KeyTripleDES_CBC to Older(128, ::DESedeEngine),
            PKCSObjectIdentifiers.pbeWithSHAAnd128BitRC2_CBC to Older(128, ::RC2Engine),
            PKCSObjectIdentifiers.pbeWithSHAAnd40BitRC2_CBC to Older(40, ::RC2Engine),
        )

        val AES_KEY_BITS = mapOf(
            NISTObjectIdentifiers.id_aes128_CBC to 128,
            NISTObjectIdentifiers.id_aes192_CBC to 192,
            NISTObjectIdentifiers.id_aes256_CBC to 256,
        )

        /** Ten times what careful programs use today; a file that asks for more would keep the device busy for minutes. */
        val MAX_ITERATIONS: BigInteger = BigInteger.valueOf(10_000_000)

        fun reasonable(iterations: BigInteger): Int {
            if (iterations.signum() <= 0 || iterations > MAX_ITERATIONS) throw UnsupportedProtectionException("$iterations iterations")
            return iterations.toInt()
        }

        /** The digest [algorithm] names, by itself or in a keyed one. */
        fun digestOf(algorithm: ASN1ObjectIdentifier): ExtendedDigest = when (algorithm) {
            OIWObjectIdentifiers.idSHA1, PKCSObjectIdentifiers.id_hmacWithSHA1 -> SHA1Digest()
            NISTObjectIdentifiers.id_sha256, PKCSObjectIdentifiers.id_hmacWithSHA256 -> SHA256Digest()
            NISTObjectIdentifiers.id_sha384, PKCSObjectIdentifiers.id_hmacWithSHA384 -> SHA384Digest()
            NISTObjectIdentifiers.id_sha512, PKCSObjectIdentifiers.id_hmacWithSHA512 -> SHA512Digest()
            else -> throw UnsupportedProtectionException("$algorithm")
        }
    }
}

package com.macedonga.visor.core.identity

import com.macedonga.visor.core.protocol.EcPrivateKey
import com.macedonga.visor.core.protocol.P256
import com.macedonga.visor.core.protocol.ecdsaSignDigest

internal actual fun signManifest(key: EcPrivateKey, digest: ByteArray): ByteArray = P256.rawSignature(ecdsaSignDigest(key, digest))

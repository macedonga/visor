package com.macedonga.visor.core.identity.provision

/** An owner key in the two forms the flow and the store need. */
class OwnerKey(val pem: ByteArray, val publicKey64: ByteArray)

/** A fresh EC P-256 owner key, as a PKCS#8 PEM. */
expect fun generateOwnerKey(): OwnerKey

/** Load an existing owner key in the same shape [generateOwnerKey] returns. */
expect fun ownerKeyFromPem(pem: ByteArray): OwnerKey

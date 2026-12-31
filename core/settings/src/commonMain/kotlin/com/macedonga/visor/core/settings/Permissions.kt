package com.macedonga.visor.core.settings

/**
 * The glasses' grants to phone apps, as the Meta app keeps them in RLDrive: namespace [PERMISSIONS_NAMESPACE], type
 * `permission_manifest`, uri `<package>_<permission>`, a FlexBuffers map of `app_package`, `permission` and
 * `user_consent` (`ALWAYS`, `ONCE` or `NEVER`). The Display's permission bridge answers toolkit apps from them.
 */
const val PERMISSIONS_NAMESPACE = "ecosystem_permissions"

/** A grant of [permission], such as `android.permission.DEV_MODE`, to [app], for [GlassesSettings.readNamespace]'s push. */
fun permissionObject(app: String, permission: String, consent: String): PushObject =
    PushObject("${app}_$permission", "permission_manifest", flexMap("app_package" to app, "permission" to permission, "user_consent" to consent))

package com.valoser.futacha.shared.util

/**
 * The provider part of a content URI's authority. `content://0@<authority>/...` names a user before the authority,
 * and the resolver opens the same provider for the app's own user, so the user part must be dropped before asking
 * whose provider it is, or comparing two providers. The one way an authority is read (NeverSharedArchitectureTest):
 * the share of a file named the app's own provider as `0@<package>.fileprovider` and was handed out as another app's.
 */
fun contentProviderAuthority(rawAuthority: String?): String? =
    rawAuthority?.substringAfterLast('@')?.takeIf { it.isNotEmpty() }

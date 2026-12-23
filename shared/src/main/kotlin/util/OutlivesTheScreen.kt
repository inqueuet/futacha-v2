package com.valoser.futacha.shared.util

/**
 * Work a person asked for that must end even when the screen that asked goes away: a send, a save, a stored setting, a
 * delete, an export or a restore. In the screens' code a call of it runs only on lasting work, checked by Lint
 * (`WorkOutlivingTheScreen`): in a block given to `LastingWork.launch` or `async` (or a helper on `LastingWork.asScope`),
 * in a block given to a parameter marked so (a function that promises to run that block on lasting work), or inside
 * another function marked so. A screen's own scope, an effect or a composable stops it when the screen goes.
 *
 * Before, sends, saves, deletes and settings of every mode ran on the scope of the screen or the dialog that asked, and
 * a mode switch, a closed dialog or a screen left stopped them half way.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.BINARY)
annotation class OutlivesTheScreen

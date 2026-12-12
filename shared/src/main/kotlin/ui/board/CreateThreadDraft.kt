package com.valoser.futacha.shared.ui.board



internal data class CreateThreadDraft(
    val name: String = "",
    val email: String = "",
    val title: String = "",
    val comment: String = "",
    val password: String = ""
)

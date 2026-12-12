package com.valoser.futacha.shared.repo.aimoge

/** The あいもげ board list (`/boards`) over the shared port, off the main thread. Screens call this, not HTTP. */
suspend fun loadAimogeBoardsShared(): List<com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo> =
    kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.io) {
        val repository = com.valoser.futacha.shared.repo.aimoge.AimogeBoardRepository.sharedClient()
        try { repository.boards() } finally { repository.close() }
    }

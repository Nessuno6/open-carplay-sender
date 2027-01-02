package dev.carplaysender.app

import kotlinx.coroutines.Job

/**
 * Ends [readers] that may be stuck reading a pipe, which takes no notice of being cancelled. So the other end has
 * to go first, with [closePipes]. That is done once more afterwards, for one that was just opening.
 */
internal suspend fun stopReading(readers: List<Job>, closePipes: () -> Unit) {
    readers.forEach { it.cancel() }
    closePipes()
    readers.forEach { it.join() }
    closePipes()
}
